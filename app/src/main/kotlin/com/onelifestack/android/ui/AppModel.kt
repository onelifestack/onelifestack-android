package com.onelifestack.android.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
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

    private var job: Job? = null
    private var newDevice: NewDeviceDriver? = null
    private var claimer: ClaimerDriver? = null

    init {
        io { _screen.value = start() }
    }

    private fun start(): Screen = when (val s = Session.start(secrets)) {
        Session.Start.Welcome -> Screen.Welcome()
        Session.Start.Lost -> Screen.Lost
        is Session.Start.SignInAgain -> Screen.SignIn(again = true, email = s.email.orEmpty())
        is Session.Start.SignedIn -> Screen.Home(s.account.email.orEmpty())
    }

    // ---- navigation ----

    fun back() {
        cancelJobs()
        _screen.value = when (val s = _screen.value) {
            is Screen.Devices, is Screen.TypeCode, is Screen.Scan, is Screen.Approve -> home()
            is Screen.EnterWords -> {
                io { flows.abandon(s.signIn) }
                Screen.Welcome()
            }
            is Screen.Lost -> Screen.Welcome()
            is Screen.Home, is Screen.Loading -> return
            else -> Screen.Welcome()
        }
    }

    fun goCreate() { _screen.value = Screen.Create() }
    fun goSignIn() { _screen.value = Screen.SignIn(again = false) }
    fun goDevices() { _screen.value = Screen.Devices(); loadDevices() }
    fun goTypeCode() { _screen.value = Screen.TypeCode() }
    fun goScan() { _screen.value = Screen.Scan() }

    private fun home() = Screen.Home(secrets.getString(Secrets.EMAIL).orEmpty())

    // ---- create account ----

    fun create(email: String, password: String, displayName: String, invite: String) {
        _screen.value = Screen.Create(busy = true)
        io({ _screen.value = Screen.Create(error = it) }) {
            val acc = flows.createAccount(email, password, displayName, invite.ifBlank { null })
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
            _screen.value = home()
        }
    }

    // ---- sign in with email ----

    fun signIn(again: Boolean, email: String, password: String) {
        _screen.value = Screen.SignIn(again, email, busy = true)
        io({ _screen.value = Screen.SignIn(again, email, error = it) }) {
            if (again) {
                flows.signInAgain(email, password)
                _screen.value = home()
            } else {
                _screen.value = Screen.EnterWords(flows.signIn(email, password))
            }
        }
    }

    fun enterWords(s: Screen.EnterWords, typed: String) {
        _screen.value = Screen.EnterWords(s.signIn, busy = true)
        io({ _screen.value = Screen.EnterWords(s.signIn, error = it) }) {
            flows.acceptWords(s.signIn, typed, words)
            _screen.value = home()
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
            flows.joinedByPairing(joined.root, joined.token, joined.accountEmail)
            _screen.value = home()
        }
    }

    fun confirmJoin() { newDevice?.confirm() }

    // ---- Devices: approve another device ----

    fun loadDevices() {
        val token = secrets.getString(Secrets.TOKEN) ?: return
        io({ _screen.value = Screen.Devices(error = it) }) { _screen.value = Screen.Devices(api.listDevices(token)) }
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

    fun scanned(text: String) {
        if (_screen.value !is Screen.Scan) return
        val qr = PairQr.parse(text)
        if (qr == null) {
            _screen.value = Screen.Scan(error = "That isn't a OneLifeStack code. Scan the code shown on the new device.")
            return
        }
        _screen.value = Screen.TypeCode(busy = true)
        claim(qr.code, qr.newPub, qr.id) { _screen.value = Screen.Scan(error = it) }
    }

    private fun claim(code: String, newPub: ByteArray?, id: String?, onError: (String) -> Unit) {
        val token = secrets.getString(Secrets.TOKEN) ?: return
        cancelJobs()
        val c = ClaimerDriver(api, token, newPub, id)
        claimer = c
        job = io(onError) {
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
            _screen.value = Screen.Devices(note = "${s.deviceName} was added. It finishes on its own screen.")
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
            secrets.clear()
            _screen.value = Screen.Lost
        } catch (e: FlowError) {
            if (e.code == "unlinked") _screen.value = Screen.Welcome(e.message) else onError(e.message ?: e.code)
        } catch (e: ApiError) {
            if (e.status == 401 && secrets.getString(Secrets.TOKEN) != null) {
                secrets.remove(Secrets.TOKEN) // the sign-in ended: keep the root and device, sign in again
                _screen.value = Screen.SignIn(again = true, email = secrets.getString(Secrets.EMAIL).orEmpty(), error = "You were signed out. Sign in again.")
            } else {
                onError(message(e))
            }
        } catch (e: PairingFailed) {
            onError("Pairing stopped (${e.reason}). Start again with a new code.")
        }
    }

    private fun message(e: ApiError): String = when {
        BuildConfig.SERVER_URL.isEmpty() -> "This build has no server set."
        e.status == 0 -> e.message ?: "Can't reach OneLifeStack."
        e.status == 429 -> "Too many tries. Wait ${e.retryAfterSeconds?.let { "$it seconds" } ?: "a little"} and try again."
        e.code == "expired" -> "That code has expired. Ask for a new one."
        e.code == "already_claimed" -> "That code was already used. Ask for a new one."
        e.status == 404 && (_screen.value is Screen.TypeCode || _screen.value is Screen.Scan) -> "No device is showing that code."
        e.code == "no_device" -> "Finish setting up this phone before adding another device."
        e.code == "invite_required" -> "This server needs an invite to sign up."
        e.fieldErrors.isNotEmpty() -> e.fieldErrors.values.joinToString("\n")
        else -> e.message ?: "Something went wrong. Try again."
    }
}
