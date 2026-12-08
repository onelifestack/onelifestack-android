package com.onelifestack.account

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.coroutines.resume

/**
 * Any OneLifeStack app's way to the account (spec 4.1, 8): the phone's sign-in from the main app when it is
 * installed, new enough and signed with the same key ([Source.Holder]); otherwise this app's own browser sign-in over
 * [own] and [SignIn] ([Source.OwnSignIn]). Binding needs `<uses-permission android:name="com.onelifestack.permission.ACCOUNT"/>`
 * in the app using this, and the same signing key as the main app.
 *
 * **Only a main app that isn't there is "own sign-in".** Not installed, too old (no service for [ACTION]) or signed
 * with another key: [Source.OwnSignIn], remembered for the life of the process. A main app that is there but didn't
 * answer (a slow cold start, an OEM auto-start block, a refused or null binding) is still [Source.Holder]: nothing is
 * remembered, the next call binds again after a short backoff ([RETRY_FIRST_MS], doubling to [RETRY_MAX_MS]), and
 * until then every call that needs it throws an `IOException`, as offline (this app's own sign-in is never used in its
 * place, so it can't sign in to another account or sync with a stale token). Opening the main app (its launch intent)
 * starts its process, which also lifts an auto-start block.
 *
 * **Threads.** Every cross-process call (the binding, the package checks, the holder's own calls) runs on
 * [Dispatchers.IO] inside this class: any caller's dispatcher is fine, the main thread included.
 *
 * **The binding.** It stays while this client is bound, so [state] hears of a sign-out at once ([IAccount.listen]).
 * It is made with [Context.BIND_WAIVE_PRIORITY] and [Context.BIND_NOT_FOREGROUND]: a long-lived caller (a foreground
 * service) doesn't lend its priority to the main app, whose process stays as killable as without the binding. If the
 * system kills it, the binding ends ([ServiceConnection.onServiceDisconnected]), is let go, and the next call binds
 * again and reads the state afresh. A client that needs only a one-shot read (a screen, a job) calls [close] when
 * done, so the main app's process isn't kept.
 */
class AccountClient(
    context: Context,
    private val own: TokenHolder,
    private val holderPackage: String = HOLDER_PACKAGE,
    private val connectTimeoutMs: Long = 3_000,
    /** Monotonic milliseconds, for the retry backoff. */
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    sealed interface Source {
        data object Holder : Source
        data object OwnSignIn : Source
    }

    private val app = context.applicationContext
    private val lock = Mutex()
    @Volatile private var remote: IAccount? = null

    /** Remembered: [Source.OwnSignIn] (no usable main app; stable) or [Source.Holder] while bound. */
    @Volatile private var source: Source? = null

    /** The binding held now (bound, or being bound); guarded by [bindings]. */
    private var connection: ServiceConnection? = null
    private val bindings = Any()

    /** The backoff after a miss (no answer, null or refused binding): no new bind before [retryAt]. */
    private var misses = 0
    private var retryAt = Long.MIN_VALUE

    private val _state = MutableStateFlow(own.state.value)

    /** The phone's sign-in as last heard (the holder tells of a sign-out while bound). */
    val state: StateFlow<AccountState> = _state

    private val listener = object : IAccountListener.Stub() {
        override fun changed(state: String?) {
            _state.value = AccountState.fromJson(state)
        }
    }

    /**
     * Where the account is: [Source.Holder] when the main app is there (bound now, or binding again on the next call
     * after a miss), [Source.OwnSignIn] when it isn't (remembered). Binds when not bound.
     */
    suspend fun connect(): Source = lock.withLock {
        source ?: withContext(Dispatchers.IO) { bind() }
    }

    /** On [Dispatchers.IO], under [lock]. */
    private suspend fun bind(): Source {
        val intent = Intent(ACTION).setPackage(holderPackage)
        val pm = app.packageManager
        // absent, older than this release (no service for the action), or signed with another key (issue #44: a fake
        // com.onelifestack.app is never trusted with state or tokens): sign in here (spec 8), for good
        if (pm.resolveService(intent, 0) == null ||
            pm.checkSignatures(holderPackage, app.packageName) != PackageManager.SIGNATURE_MATCH
        ) {
            return ownSource().also { source = it }
        }
        if (now() < retryAt) return Source.Holder // missed a moment ago: not bound, the calls say "can't reach"
        val c = Binding()
        val binder = try {
            withTimeoutOrNull(connectTimeoutMs) {
                suspendCancellableCoroutine<IBinder?> { cont ->
                    c.cont = cont
                    synchronized(bindings) { connection = c }
                    cont.invokeOnCancellation { release(c) } // a timeout or a cancelled caller leaves no binding
                    val ok = try {
                        app.bindService(intent, c, BIND_FLAGS)
                    } catch (e: SecurityException) {
                        false // the permission refused (another key, or no uses-permission)
                    }
                    if (!ok) c.answer(null)
                }
            }
        } catch (e: CancellationException) {
            release(c)
            throw e
        }
        if (binder == null) return missed(c)
        val r = IAccount.Stub.asInterface(binder)
        return try {
            r.listen(listener)
            val s = AccountState.fromJson(r.state())
            if (!c.current()) return missed(c) // gone (disconnected, closed) meanwhile
            _state.value = s
            remote = r
            misses = 0
            retryAt = Long.MIN_VALUE
            Source.Holder.also { source = it }
        } catch (e: CancellationException) {
            release(c)
            throw e
        } catch (e: Exception) { // RemoteException, or SecurityException from the holder's own check
            missed(c)
        }
    }

    /** The main app is there but didn't answer: nothing remembered, the next bind waits a little longer. */
    private fun missed(c: Binding): Source {
        release(c)
        misses++
        retryAt = now() + (RETRY_FIRST_MS shl (misses - 1).coerceAtMost(30)).coerceAtMost(RETRY_MAX_MS)
        return Source.Holder
    }

    /** One binding: its callbacks count only while it is the current one. */
    private inner class Binding : ServiceConnection {
        @Volatile var cont: kotlinx.coroutines.CancellableContinuation<IBinder?>? = null

        fun current() = synchronized(bindings) { connection === this }

        fun answer(binder: IBinder?) {
            val k = cont ?: return
            if (k.isActive) k.resume(binder)
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (current()) answer(service) else answer(null)
        }

        override fun onNullBinding(name: ComponentName?) = answer(null)

        override fun onServiceDisconnected(name: ComponentName?) {
            // the main app's process died: this binding is let go, and the next call binds again (and reads afresh)
            if (release(this)) answer(null)
        }

        override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
    }

    /** Unbinds [c] if it is still the current binding; true when it was. */
    private fun release(c: ServiceConnection): Boolean {
        synchronized(bindings) {
            if (connection !== c) return false
            connection = null
            remote = null
            if (source == Source.Holder) source = null
        }
        runCatching { app.unbindService(c) }
        return true
    }

    /** This app signs in itself: its own sign-in, read off the main thread ([TokenHolder.load]). */
    private suspend fun ownSource(): Source {
        _state.value = own.load()
        return Source.OwnSignIn
    }

    /**
     * The holder's binder; null when this app signs in itself. An `IOException` when the main app is there but
     * didn't answer (see the class).
     */
    private suspend fun holder(): IAccount? {
        repeat(2) { // once more if the binding ended between the bind and the read
            if (connect() == Source.OwnSignIn) return null
            remote?.let { return it }
        }
        throw IOException(UNREACHABLE)
    }

    /**
     * A current access token, or null when signed out. An `IOException` when it can't be refreshed now (or the main
     * app didn't answer); [DeviceUnlinked] when the sign-in ended because this device was unlinked elsewhere (the app
     * erases its data).
     */
    suspend fun accessToken(): String? {
        val r = holder() ?: return own.checkedAccessToken().also { _state.value = own.state.value }
        return withContext(Dispatchers.IO) {
            val t = try {
                r.accessToken()
            } catch (e: IllegalStateException) {
                if (e.message == AccountService.UNLINKED) throw DeviceUnlinked()
                throw IOException(e.message ?: AccountService.NETWORK)
            } catch (e: RemoteException) {
                null
            }
            if (t == null) _state.value = AccountState.fromJson(runCatching { r.state() }.getOrNull())
            t
        }
    }

    /**
     * The API answered 401 to [failed]: this app's own sign-in refreshes once ([TokenHolder.renew]); the holder's is
     * asked again (it refreshes on its side). Null: the 401 stands. [DeviceUnlinked] and `IOException` as [accessToken].
     */
    suspend fun renew(failed: String): String? =
        if (connect() == Source.OwnSignIn) own.checkedRenew(failed).also { _state.value = own.state.value }
        else accessToken()?.takeIf { it != failed }

    /**
     * The API answered 401 `device_unlinked` to a call that sent [token] (`ApiError.refusedBearer`; null when the call
     * never got one): this app's own sign-in is over ([TokenHolder.signOutUnlinked]). Borrowing the holder's, the main
     * app is told about [token] ([IAccount.unlinked]) and drops that session too (its tokens go and every bound app
     * hears signed out); it ignores a token it no longer holds, and with no [token] it isn't told. An older main app
     * (no such call) or one that can't be reached hears the same answer on its next call or refresh.
     */
    suspend fun signOutUnlinked(token: String? = null) {
        if (connect() == Source.OwnSignIn) {
            own.signOutUnlinked().also { _state.value = own.state.value }
            return
        }
        token ?: return
        val r = remote ?: return
        withContext(Dispatchers.IO) {
            runCatching { r.unlinked(token) }
            _state.value = AccountState.fromJson(runCatching { r.state() }.getOrNull())
        }
    }

    /** The phone's sign-in now. An `IOException` when the main app is there but didn't answer (see the class). */
    suspend fun state(): AccountState {
        val r = holder() ?: return own.load().also { _state.value = it }
        return withContext(Dispatchers.IO) { AccountState.fromJson(runCatching { r.state() }.getOrNull()) }.also { _state.value = it }
    }

    /**
     * Signs out of the phone's account: every OneLifeStack app on it (or only this app's own sign-in). An
     * `IOException` when the main app is there but didn't answer.
     */
    suspend fun signOut() {
        val r = holder()
        if (r == null) {
            own.signOut()
            _state.value = AccountState.SignedOut
            return
        }
        withContext(Dispatchers.IO) { r.signOut() }
        _state.value = AccountState.SignedOut
    }

    /**
     * Lets go of the main app (unbinds), so its process isn't kept for this app: call it when a screen leaves, or
     * after a one-shot read. The next call binds again. Safe from any thread, and more than once.
     */
    fun close() {
        val c = synchronized(bindings) { connection } ?: return
        release(c)
    }

    /** As [close]. */
    fun unbind() = close()

    companion object {
        const val ACTION = "com.onelifestack.account.IAccount"
        const val HOLDER_PACKAGE = "com.onelifestack.app"
        const val PERMISSION = "com.onelifestack.permission.ACCOUNT"

        /** The `IOException` message when the main app is there but didn't answer. */
        const val UNREACHABLE = "holder_unreachable"

        /** The first wait after a miss before binding again; it doubles with each miss in a row, up to [RETRY_MAX_MS]. */
        const val RETRY_FIRST_MS = 2_000L
        const val RETRY_MAX_MS = 60_000L

        /** Created on demand, without lending this app's priority to the main app's process (see the class). */
        const val BIND_FLAGS = Context.BIND_AUTO_CREATE or Context.BIND_WAIVE_PRIORITY or Context.BIND_NOT_FOREGROUND
    }
}
