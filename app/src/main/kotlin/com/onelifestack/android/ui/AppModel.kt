package com.onelifestack.android.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onelifestack.android.BuildConfig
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

/** Every screen of phase 2, as data. */
sealed interface Screen {
    data object Loading : Screen
    data object Lost : Screen
    data class Welcome(val note: String? = null) : Screen
    data class Create(val busy: Boolean = false, val error: String? = null) : Screen
    class ShowWords(val acc: AccountFlows.NewAccount, val words: List<String>) : Screen
    class Quiz(val acc: AccountFlows.NewAccount, val words: List<String>, val quiz: WordQuiz, val busy: Boolean = false, val error: String? = null) : Screen
    data class SignIn(val again: Boolean, val email: String = "", val busy: Boolean = false, val error: String? = null) : Screen
    class EnterWords(val signIn: AccountFlows.PasswordSignIn, val busy: Boolean = false, val error: String? = null) : Screen
    data class ShowCode(val state: NewDeviceDriver.State, val error: String? = null) : Screen
    data class Home(val email: String) : Screen
    data class Devices(val list: List<DeviceView>? = null, val error: String? = null, val note: String? = null) : Screen
    data class TypeCode(val busy: Boolean = false, val error: String? = null) : Screen
    data class Scan(val error: String? = null) : Screen
    data class Approve(val digits: String, val deviceName: String, val busy: Boolean = false, val error: String? = null) : Screen

    /** A step is talking to the server; Back waits for it rather than leave it half done. */
    val working: Boolean
        get() = when (this) {
            is Create -> busy
            is Quiz -> busy
            is SignIn -> busy
            is EnterWords -> busy
            is TypeCode -> busy
            is Approve -> busy
            else -> false
        }

    /** Screens that show or take recovery words: kept out of screenshots and Recents. */
    val secret: Boolean get() = this is ShowWords || this is Quiz || this is EnterWords
}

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
        io({ _screen.value = Screen.Welcome(it) }) { _screen.value = start() }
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
        val user = a.userId ?: return
        io({ Log.i(TAG, "resume: $it") }) { flows.resume(token, user) }
    }

    // ---- navigation ----

    fun back() {
        val s = _screen.value
        if (s.working) return
        cancelJobs()
        _screen.value = when (s) {
            is Screen.Devices, is Screen.TypeCode, is Screen.Scan, is Screen.Approve -> Screen.Home(email)
            is Screen.EnterWords -> {
                io { flows.abandon(s.signIn) }
                Screen.Welcome()
            }
            is Screen.Quiz -> Screen.ShowWords(s.acc, s.words)
            // the account exists with these words only: stay until three of them are checked
            is Screen.ShowWords -> return
            // the phone still holds this account: leaving needs the explicit "use another account"
            is Screen.SignIn -> if (s.again) return else Screen.Welcome()
            is Screen.Home, is Screen.Loading, is Screen.Welcome -> return
            else -> Screen.Welcome()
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
            // an account with no devices and no check has no words yet: make them now
            val fresh = flows.freshForEmptyAccount(s)
            _screen.value = if (fresh != null) Screen.ShowWords(fresh, words.toWords(fresh.root)) else Screen.EnterWords(s)
        }
    }

    fun enterWords(s: Screen.EnterWords, typed: String) {
        _screen.value = Screen.EnterWords(s.signIn, busy = true)
        io({ _screen.value = Screen.EnterWords(s.signIn, error = it) }) {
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
            flows.joinedByPairing(joined.root, joined.token, joined.accountEmail)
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
        io({ _screen.value = s.copy(error = it) }) {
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
            if (e.code == "unlinked") _screen.value = Screen.Welcome(e.message) else onError(e.message ?: e.code)
        } catch (e: ApiError) {
            if (e.status == 401 && hasToken()) signedOut() else onError(message(e))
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

    private fun message(e: ApiError): String = when {
        e.code == "no_server" -> "This build has no server set."
        e.status == 0 -> e.message ?: "Can't reach OneLifeStack."
        e.status == 429 -> "Too many tries. Wait ${e.retryAfterSeconds?.let { "$it seconds" } ?: "a little"} and try again."
        e.code == "bad_credentials" -> "That email and password don't match."
        e.code == "account_locked" -> "Too many wrong passwords. Wait 15 minutes and try again."
        e.code == "expired" -> "That code has expired. Ask for a new one."
        e.code == "already_claimed" -> "That code was already used. Ask for a new one."
        e.status == 404 && (_screen.value is Screen.TypeCode || _screen.value is Screen.Scan) -> "No device is showing that code."
        e.code == "no_device" -> "Finish setting up this phone before adding another device."
        e.code == "invite_required" -> "This server needs an invite to sign up."
        e.code == "registration_closed" -> "This server isn't taking new accounts."
        e.fieldErrors.isNotEmpty() -> e.fieldErrors.values.joinToString("\n")
        else -> e.message ?: "Something went wrong. Try again."
    }

    private companion object {
        const val TAG = "OneLifeStack"
    }
}
