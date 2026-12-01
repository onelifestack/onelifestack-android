package com.onelifestack.android.ui

import com.onelifestack.android.account.ACCOUNT_CHANGED
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.CheckResult
import com.onelifestack.android.account.WORDS_PENDING
import com.onelifestack.android.account.FlowError
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.account.SecretsLost
import com.onelifestack.android.account.Session
import com.onelifestack.android.account.StoredAccount
import com.onelifestack.android.account.WordList
import com.onelifestack.android.account.WordQuiz
import com.onelifestack.android.net.ApiError
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.pairing.ClaimerDriver
import com.onelifestack.android.pairing.NewDeviceDriver
import com.onelifestack.android.pairing.PairQr
import com.onelifestack.android.pairing.PairingFailed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom

/**
 * What every screen does, as pure Kotlin over [ServerApi] and [Secrets], so the JVM tests drive it with the fake
 * server and virtual time. [AppModel] only builds it with the Android pieces (Keystore, OkHttp, the clock).
 */
class AppController(
    private val api: ServerApi,
    private val secrets: Secrets,
    private val name: String,
    wordList: () -> WordList,
    private val elapsedMs: () -> Long,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    private val flows: AccountFlows = AccountFlows(api, secrets, name),
) {
    private val words by lazy(wordList)

    private val _screen = MutableStateFlow<Screen>(Screen.Loading)
    val screen: StateFlow<Screen> = _screen

    /** Read once off the main thread, so Back never touches the Keystore on the main thread. */
    @Volatile private var email = ""

    /** What Home must say for this account (a key mismatch), kept so it survives leaving Home and coming back. */
    @Volatile private var homeNote: String? = null

    private fun home() = Screen.Home(email, homeNote)

    private var job: Job? = null
    @Volatile private var newDevice: NewDeviceDriver? = null
    private var claimer: ClaimerDriver? = null

    /** Reads the stored sign-in; a failure that isn't a lost key wipes nothing and offers "Try again". */
    fun retryStart() {
        _screen.value = Screen.Loading
        io({ _screen.value = Screen.StartFailed }) { _screen.value = start() }
    }

    private suspend fun start(): Screen = when (val s = Session.start(secrets)) {
        Session.Start.Welcome -> Screen.Welcome()
        Session.Start.Lost -> Screen.Lost
        is Session.Start.SignInAgain -> Screen.SignIn(again = true, email = s.email.orEmpty().also { email = it })
        is Session.Start.SignedIn -> {
            email = s.account.email.orEmpty()
            val pending = flows.pendingAccount()
            if (pending != null) {
                Screen.ShowWords(pending, words.toWords(pending.root))
            } else {
                resumeInBackground(s.account)
                home()
            }
        }
    }

    /**
     * Finishes what an interrupted run left (registration, the account check). Quiet, except an unlinked phone (back
     * to Welcome) and a check this phone's key doesn't open, which Home then says plainly.
     */
    private fun resumeInBackground(a: StoredAccount) {
        val token = a.token ?: return
        io({ log("resume: $it", null) }) {
            if (flows.resume(token, a.userId) == CheckResult.MISMATCH) keyMismatch()
        }
    }

    /** The account check doesn't open under this phone's root: Home says so from now on (see [homeNote]). */
    private fun keyMismatch() {
        log("the account check doesn't open under this phone's key", null)
        homeNote = KEY_MISMATCH
        (_screen.value as? Screen.Home)?.let { _screen.value = it.copy(note = KEY_MISMATCH) }
    }

    // ---- navigation ----

    fun back() {
        val b = Nav.back(_screen.value, email) as? Nav.Back.To ?: return
        cancelJobs()
        b.abandon?.let { s -> io { flows.abandon(s) } }
        _screen.value = (b.screen as? Screen.Home)?.copy(note = homeNote) ?: b.screen
    }

    /** An empty account whose person has no words: make fresh ones instead. */
    fun newWords(s: Screen.EnterWords) {
        if (s.busy) return
        // busy: one tap makes one root (Back waits), so the words shown are the root stored
        _screen.value = Screen.EnterWords(s.signIn, s.empty, busy = true)
        io({ _screen.value = Screen.EnterWords(s.signIn, s.empty, error = it) }) {
            val fresh = flows.freshForEmptyAccount(s.signIn) ?: throw FlowError("not_empty", "This account already has devices.")
            _screen.value = Screen.ShowWords(fresh, words.toWords(fresh.root))
        }
    }

    fun goCreate() { _screen.value = Screen.Create() }
    fun goSignIn() { _screen.value = Screen.SignIn(again = false) }
    fun goDevices() { _screen.value = Screen.Devices(); loadDevices() }
    fun goTypeCode() { cancelJobs(); _screen.value = Screen.TypeCode() }
    fun goScan() { _screen.value = Screen.Scan() }

    /** From "Sign in again": drop this phone's copy of the old account (its data stays on the account's other devices). */
    fun forgetAccount() {
        io({ _screen.value = Screen.Welcome(it) }) {
            secrets.clear()
            email = ""
            homeNote = null
            _screen.value = Screen.Welcome()
        }
    }

    // ---- create account ----

    fun create(email: String, password: String, displayName: String, invite: String) {
        _screen.value = Screen.Create(busy = true)
        io({ _screen.value = Screen.Create(error = it) }) {
            val acc = flows.createAccount(email, password, displayName, invite.ifBlank { null })
            this.email = acc.user.email
            _screen.value = Screen.ShowWords(acc, words.toWords(acc.root))
        }
    }

    fun wordsWritten(s: Screen.ShowWords) {
        _screen.value = Screen.Quiz(s.acc, s.words, WordQuiz.pick(SecureRandom()))
    }

    fun showWordsAgain(s: Screen.Quiz) {
        _screen.value = Screen.ShowWords(s.acc, s.words)
    }

    fun checkQuiz(s: Screen.Quiz, answers: List<String>) {
        if (!s.quiz.check(s.words, answers)) {
            _screen.value = Screen.Quiz(s.acc, s.words, s.quiz, error = "That doesn't match. Look at your written words and try again.")
            return
        }
        _screen.value = Screen.Quiz(s.acc, s.words, s.quiz, busy = true)
        io({ _screen.value = Screen.Quiz(s.acc, s.words, s.quiz, error = it) }) {
            flows.finish(s.acc)
            homeNote = null // a new account: its check was just written by this root
            _screen.value = home()
        }
    }

    // ---- sign in with email ----

    fun signIn(again: Boolean, email: String, password: String) {
        _screen.value = Screen.SignIn(again, email, busy = true)
        io({ _screen.value = Screen.SignIn(again, email, error = it) }) {
            if (again) {
                flows.signInAgain(email, password)
                // a new account's words still unchecked: back to them, never Home (the quiz claims the account)
                val pending = flows.pendingAccount()
                _screen.value = if (pending != null) Screen.ShowWords(pending, words.toWords(pending.root)) else home()
                return@io
            }
            val s = flows.signIn(email, password)
            this.email = s.reply.user.email
            _screen.value = Screen.EnterWords(s, empty = flows.isEmpty(s))
        }
    }

    fun enterWords(s: Screen.EnterWords, typed: String) {
        _screen.value = Screen.EnterWords(s.signIn, s.empty, busy = true)
        io({ _screen.value = Screen.EnterWords(s.signIn, s.empty, error = it) }) {
            flows.acceptWords(s.signIn, typed, words)
            homeNote = null // the words opened the check
            _screen.value = home()
        }
    }

    // ---- this phone joins by showing a code ----

    /**
     * Shows a code for another device to scan. An account already on this phone is resumed instead (a pairing would
     * have to wipe it). Once the root and token arrive, [Screen.Finishing] stores them; Back, leaving the app and
     * [cancelJobs] can't stop that step half way.
     */
    fun showCode() {
        if (_screen.value == Screen.Finishing) return
        cancelJobs()
        _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting)
        job = io({ _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting, error = it) }) {
            if (flows.hasStoredRoot()) {
                _screen.value = start()
                return@io
            }
            val d = NewDeviceDriver(api, name, elapsedMs) { st -> _screen.value = Screen.ShowCode(st) }
            newDevice = d
            val joined = d.run() ?: return@io // expired: the screen says so
            // from here to the screen after it, nothing may cancel: the root and the once-only token are in hand
            withContext(NonCancellable) { finishJoin(joined) }
        }
    }

    private suspend fun finishJoin(joined: NewDeviceDriver.Joined) {
        newDevice = null
        email = joined.accountEmail
        homeNote = null
        _screen.value = Screen.Finishing
        val failed: Exception? = try {
            if (flows.joinedByPairing(joined.root, joined.token, joined.accountEmail) == CheckResult.MISMATCH) keyMismatch()
            null
        } catch (e: Exception) {
            e
        }
        when {
            failed == null -> _screen.value = home()
            // wiped (unlinked, set up elsewhere) or the store broke: the usual handling
            failed is SecretsLost || failed is FlowError && (failed.code == "unlinked" || failed.code == ACCOUNT_CHANGED) -> throw failed
            // the root and token are kept (the token is minted once): never a cancellable error over them. Resume,
            // as the next start would: Home, finishing registration and the check in the background (a 401
            // there asks for the password).
            runCatching { flows.hasStoredRoot() }.getOrDefault(false) -> {
                log("join finishes later", failed)
                _screen.value = start()
            }
            else -> throw failed // nothing was kept: show the error with "Start again"
        }
    }

    fun useWordsInstead() {
        cancelJobs()
        _screen.value = Screen.SignIn(again = false)
    }

    fun confirmJoin() { newDevice?.confirm() }

    // ---- Devices: approve another device ----

    fun loadDevices() {
        io({ _screen.value = Screen.Devices(error = it) }) {
            val token = secrets.getString(Secrets.TOKEN) ?: throw ApiError(401, "unauthorized", "You're signed out.")
            val list = api.listDevices(token)
            (_screen.value as? Screen.Devices)?.let { _screen.value = it.copy(list = list) }
        }
    }

    fun claimTyped(typed: String) {
        val code = PairQr.normalise(typed)
        if (code == null) {
            _screen.value = Screen.TypeCode(error = "A code is 8 letters and numbers, like ABCD-2345.")
            return
        }
        _screen.value = Screen.TypeCode(busy = true)
        claim(code, null, null) { _screen.value = Screen.TypeCode(error = it) }
    }

    /** From the scanner. False keeps it scanning (not one of our codes). */
    fun scanned(text: String): Boolean {
        if (_screen.value !is Screen.Scan) return true
        val qr = PairQr.parse(text)
        if (qr == null) {
            _screen.value = Screen.Scan(error = "That isn't a OneLifeStack code. Scan the code shown on the new device.")
            return false
        }
        _screen.value = Screen.TypeCode(busy = true)
        claim(qr.code, qr.newPub, qr.id) { _screen.value = Screen.Scan(error = it) }
        return true
    }

    private fun claim(code: String, newPub: ByteArray?, id: String?, onError: (String) -> Unit) {
        cancelJobs()
        job = io(onError) {
            // unchecked words can't be shared ([AccountFlows.rootToShare]): say so before the other device waits
            if (flows.wordsPending()) throw FlowError(WORDS_PENDING, "Finish checking your recovery words before adding another device.")
            val token = secrets.getString(Secrets.TOKEN) ?: throw ApiError(401, "unauthorized", "You're signed out.")
            val c = ClaimerDriver(api, token, newPub, id)
            claimer = c
            val cmp = c.start(code)
            _screen.value = Screen.Approve(cmp.digits, cmp.deviceName)
        }
    }

    fun approve(s: Screen.Approve) {
        val c = claimer ?: return
        _screen.value = s.copy(busy = true)
        job = io({ _screen.value = s.copy(error = it) }) { // Back cancels it, like the claim
            c.approve(flows.rootToShare()) // refused while the words are pending
            claimer = null
            _screen.value = Screen.Devices(note = "${s.deviceName.ifBlank { "The new device" }} was added. It finishes on its own screen.")
            loadDevices()
        }
    }

    fun lostSeen() { _screen.value = Screen.Welcome() }

    /** A code was showing when the app left the foreground; [onStart] shows a fresh one. */
    @Volatile private var pairingStopped = false

    /**
     * The app left the foreground: a code that is showing (claimed or not) stops rotating and polling. A rotation
     * ([changingConfigurations]) keeps it. Not stopped: comparing the digits (no calls), collecting the root (seconds,
     * and the one-time token must not be lost mid-answer; the session cap ends it) and Finishing.
     */
    fun onStop(changingConfigurations: Boolean) {
        if (changingConfigurations) return
        val s = _screen.value as? Screen.ShowCode ?: return
        val showing = s.error == null &&
            (s.state is NewDeviceDriver.State.Starting || s.state is NewDeviceDriver.State.ShowCode)
        if (!showing) return
        cancelJobs()
        pairingStopped = true
        // the dead code is not shown on return (Recents may still hold a thumbnail taken before onStop; harmless,
        // since nothing answers for it any more)
        _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting)
    }

    fun onStart() {
        if (!pairingStopped) return
        pairingStopped = false
        if (_screen.value is Screen.ShowCode) showCode()
    }

    fun clear() = cancelJobs()

    private fun cancelJobs() {
        job?.cancel()
        job = null
        newDevice = null
        claimer?.cancel()
        claimer = null
    }

    /** Runs [block] off the main thread; failures become a message for [onError], or move to another screen. */
    private fun io(onError: (String) -> Unit = {}, block: suspend () -> Unit): Job = scope.launch(dispatcher) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecretsLost) {
            runCatching { secrets.clear() }
            _screen.value = Screen.Lost
        } catch (e: FlowError) {
            if (e.code == "unlinked" || e.code == ACCOUNT_CHANGED) {
                homeNote = null // the account left this phone
                _screen.value = Screen.Welcome(e.message)
            } else {
                onError(e.message ?: e.code)
            }
        } catch (e: ApiError) {
            val s = _screen.value
            if (e.status == 401 && hasToken()) signedOut() else onError(Nav.message(e, s is Screen.TypeCode || s is Screen.Scan))
        } catch (e: PairingFailed) {
            if (e.reason == "unauthorized" && hasToken()) signedOut() else onError(e.plain)
        } catch (e: Exception) { // never crash the app over one step; say so and let the person retry
            log("step failed", e)
            onError("Something went wrong. Try again.")
        }
    }

    private companion object {
        // This app has no "remove device" yet, so the copy names no screen for it.
        const val KEY_MISMATCH = "This phone's key doesn't match your account, so your other devices can't read " +
            "what it saves. Remove this phone from your account, then add it again with \"Sign in with another device\"."
    }

    private fun hasToken() = runCatching { secrets.getString(Secrets.TOKEN) != null }.getOrDefault(false)

    /** The server ended this sign-in: keep the root and device, ask for the password again. */
    private fun signedOut() {
        cancelJobs()
        // a failed commit leaves a dead token behind; the next call answers 401 again, which is harmless
        runCatching { secrets.remove(Secrets.TOKEN) }.onFailure { log("token not removed", it) }
        _screen.value = Screen.SignIn(again = true, email = email, error = "You were signed out. Sign in again.")
    }
}
