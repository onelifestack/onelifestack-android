package com.onelifestack.android.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onelifestack.android.BuildConfig
import com.onelifestack.android.account.ACCOUNT_CHANGED
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.FlowError
import com.onelifestack.android.account.SecretStore
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.account.SecretsLost
import com.onelifestack.android.account.Session
import com.onelifestack.android.account.StoredAccount
import com.onelifestack.android.account.WordList
import com.onelifestack.android.account.WordQuiz
import com.onelifestack.android.net.ApiError
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.net.Http
import com.onelifestack.android.net.OlsApi
import com.onelifestack.android.net.ServerClock
import com.onelifestack.android.pairing.ClaimerDriver
import com.onelifestack.android.pairing.NewDeviceDriver
import com.onelifestack.android.pairing.PairQr
import com.onelifestack.android.pairing.PairingFailed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class AppModel(app: Application) : AndroidViewModel(app) {
    private val secrets: Secrets = SecretStore(app)
    private val api = OlsApi(
        Http(
            BuildConfig.SERVER_URL,
            OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(),
            ServerClock(SystemClock::elapsedRealtime),
        ),
    )
    private val name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80)
    private val flows = AccountFlows(api, secrets, name)
    private val words by lazy { WordList.english(app.assets.open(WordList.ASSET).bufferedReader().use { it.readText() }) }

    private val _screen = MutableStateFlow<Screen>(Screen.Loading)
    val screen: StateFlow<Screen> = _screen

    /** Read once off the main thread, so Back never touches the Keystore on the main thread. */
    @Volatile private var email = ""

    private var job: Job? = null
    private var newDevice: NewDeviceDriver? = null
    private var claimer: ClaimerDriver? = null

    init {
        retryStart()
    }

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
                Screen.Home(email)
            }
        }
    }

    /** Finishes what an interrupted run left (registration, the account check); quiet unless it says unlinked. */
    private fun resumeInBackground(a: StoredAccount) {
        val token = a.token ?: return
        io({ Log.i(TAG, "resume: $it") }) { flows.resume(token, a.userId) }
    }

    // ---- navigation ----

    fun back() {
        val b = Nav.back(_screen.value, email) as? Nav.Back.To ?: return
        cancelJobs()
        b.abandon?.let { s -> io { flows.abandon(s) } }
        _screen.value = b.screen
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
            _screen.value = Screen.Home(email)
        }
    }

    // ---- sign in with email ----

    fun signIn(again: Boolean, email: String, password: String) {
        _screen.value = Screen.SignIn(again, email, busy = true)
        io({ _screen.value = Screen.SignIn(again, email, error = it) }) {
            if (again) {
                flows.signInAgain(email, password)
                _screen.value = Screen.Home(this.email)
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
            _screen.value = Screen.Home(email)
        }
    }

    // ---- this phone joins by showing a code ----

    fun showCode() {
        cancelJobs()
        val d = NewDeviceDriver(api, name, SystemClock::elapsedRealtime) { st -> _screen.value = Screen.ShowCode(st) }
        newDevice = d
        _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting)
        job = io({ _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting, error = it) }) {
            val joined = d.run()
            email = joined.accountEmail
            try {
                flows.joinedByPairing(joined.root, joined.token, joined.accountEmail)
            } catch (e: ApiError) {
                // the root and token are already stored (the token is minted once): finish on the next start
                if (e.status != 0 && e.status < 500) throw e
                Log.i(TAG, "join finishes later: ${e.code}")
            }
            _screen.value = Screen.Home(email)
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
            val root = StoredAccount.load(secrets)?.root ?: throw FlowError("no_account", "This phone has no account to share.")
            c.approve(root)
            claimer = null
            _screen.value = Screen.Devices(note = "${s.deviceName.ifBlank { "The new device" }} was added. It finishes on its own screen.")
            loadDevices()
        }
    }

    fun lostSeen() { _screen.value = Screen.Welcome() }

    override fun onCleared() = cancelJobs()

    private fun cancelJobs() {
        job?.cancel()
        job = null
        newDevice = null
        claimer?.cancel()
        claimer = null
    }

    /** Runs [block] off the main thread; failures become a message for [onError], or move to another screen. */
    private fun io(onError: (String) -> Unit = {}, block: suspend () -> Unit): Job = viewModelScope.launch(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecretsLost) {
            runCatching { secrets.clear() }
            _screen.value = Screen.Lost
        } catch (e: FlowError) {
            if (e.code == "unlinked" || e.code == ACCOUNT_CHANGED) _screen.value = Screen.Welcome(e.message) else onError(e.message ?: e.code)
        } catch (e: ApiError) {
            val s = _screen.value
            if (e.status == 401 && hasToken()) signedOut() else onError(Nav.message(e, s is Screen.TypeCode || s is Screen.Scan))
        } catch (e: PairingFailed) {
            if (e.reason == "unauthorized" && hasToken()) signedOut() else onError(e.plain)
        } catch (e: Exception) { // never crash the app over one step; say so and let the person retry
            Log.w(TAG, "step failed", e)
            onError("Something went wrong. Try again.")
        }
    }

    private fun hasToken() = runCatching { secrets.getString(Secrets.TOKEN) != null }.getOrDefault(false)

    /** The server ended this sign-in: keep the root and device, ask for the password again. */
    private fun signedOut() {
        cancelJobs()
        secrets.remove(Secrets.TOKEN)
        _screen.value = Screen.SignIn(again = true, email = email, error = "You were signed out. Sign in again.")
    }

    private companion object {
        const val TAG = "OneLifeStack"
    }
}
