package com.onelifestack.account

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemClock
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellableContinuation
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
import java.security.MessageDigest
import kotlin.coroutines.resume

/**
 * Any OneLifeStack app's way to the account (spec 4.1, 8): the phone's sign-in from the main app when it is
 * installed, new enough and signed with the same key ([Source.Holder]); otherwise this app's own browser sign-in over
 * [own] and [SignIn] ([Source.OwnSignIn]). Binding needs `<uses-permission android:name="com.onelifestack.permission.ACCOUNT"/>`
 * in the app using this, and the same signing key as the main app.
 *
 * **Only a main app that isn't there is "own sign-in".**
 * - Signed with another key (issue #44): [Source.OwnSignIn], remembered for the life of the process. On API 28+ the
 *   keys are compared with [PackageManager.hasSigningCertificate] both ways, so a rotated key (its lineage) still
 *   matches; before that, or when this app's own certificate can't be read, with [PackageManager.checkSignatures].
 *   The certificate decision ([keyCheck]) is unit-tested; the platform call under it is untested until a device run
 *   (Robolectric doesn't shadow `hasSigningCertificate`).
 * - Not installed, or too old (no service for [ACTION]): [Source.OwnSignIn], checked again after [ABSENT_RECHECK_MS],
 *   so a main app installed while this process lives is found. For [UPDATE_GRACE_MS] after a bound main app was let
 *   go, though, one that seems gone is taken as being updated: a miss as below (the state last heard stays); after
 *   that, as uninstalled.
 * - There but not answering (a slow cold start, an OEM auto-start block, a refused or null binding, a dead binder):
 *   still [Source.Holder]. Nothing is remembered; the next bind waits [RETRY_FIRST_MS], doubling with each miss in a
 *   row up to [RETRY_MAX_MS] (a success starts over). Until it answers, every call that needs it throws
 *   `IOException(`[UNREACHABLE]`)`, as offline: this app's own sign-in is never used in its place, so it can't sign in
 *   to another account or sync with a stale token. Opening the main app (its launch intent) starts its process, which
 *   also lifts an auto-start block. A main app that is installed but never answers (broken) keeps the borrowing apps
 *   "offline" until it is updated or removed: by design, never a second sign-in.
 *
 * **Threads.** Every cross-process call (the binding, the package checks, the holder's own calls) runs on
 * [Dispatchers.IO] inside this class: any caller's dispatcher is fine, the main thread included.
 *
 * **The binding** stays while this client is bound, so [state] hears of a sign-out at once ([IAccount.listen]). It is
 * made with [Context.BIND_WAIVE_PRIORITY] and [Context.BIND_NOT_FOREGROUND]: a long-lived caller (a foreground service)
 * doesn't lend its priority to the main app, whose process stays as killable as without the binding. If the system
 * kills it, the binding ends ([ServiceConnection.onServiceDisconnected]), is let go, and the next call binds again and
 * reads the state afresh; a change made while it was down is not pushed. So a screen that watches [state] calls
 * [state()][state] when it comes to the front (onStart/onResume), which also binds again. A client that needs only a
 * one-shot read (a screen, a job) calls [close] when done, so the main app's process isn't kept.
 */
class AccountClient(
    context: Context,
    private val own: TokenHolder,
    private val holderPackage: String = HOLDER_PACKAGE,
    private val connectTimeoutMs: Long = 3_000,
    /** Monotonic milliseconds, for the retry backoff and the re-check of an absent main app. */
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    sealed interface Source {
        data object Holder : Source
        data object OwnSignIn : Source
    }

    private val app = context.applicationContext

    /** One bind at a time; the backoff ([misses], [retryAt]) is only touched under it. */
    private val lock = Mutex()

    /** Guards [connection], [remote], [source] and each [Binding]'s flags, so a release and a bind never interleave. */
    private val bindings = Any()

    @Volatile private var remote: IAccount? = null

    /** [Source.Holder] while bound; [Source.OwnSignIn] until [ownUntil]; null: ask (bind) again. */
    @Volatile private var source: Source? = null
    @Volatile private var ownUntil = 0L

    /** The binding held now (bound, or being bound). */
    private var connection: Binding? = null

    private var misses = 0

    /**
     * When a bound main app was last let go (its process died, a dead binder, close()); null: never. For
     * [UPDATE_GRACE_MS] after it, a main app that seems gone is most likely being updated (see [bind]).
     */
    @Volatile private var lostAt: Long? = null
    private var retryAt = Long.MIN_VALUE

    private val _state = MutableStateFlow(own.state.value)

    /** The phone's sign-in as last heard (the holder tells of a sign-out while bound; see the class on rebinding). */
    val state: StateFlow<AccountState> = _state

    private val listener = object : IAccountListener.Stub() {
        override fun changed(state: String?) {
            _state.value = AccountState.fromJson(state)
        }
    }

    /**
     * Where the account is: [Source.Holder] when the main app is there (bound now, or binding again on a later call
     * after a miss), [Source.OwnSignIn] when it isn't. Binds when not bound.
     */
    suspend fun connect(): Source = lock.withLock {
        known() ?: withContext(Dispatchers.IO) { bind() }
    }

    private fun known(): Source? = when (val s = source) {
        Source.OwnSignIn -> s.takeIf { now() < ownUntil }
        else -> s
    }

    private sealed interface Outcome {
        class Connected(val binder: IBinder) : Outcome
        data object Missed : Outcome // no answer, null or refused binding, died while binding
        data object Closed : Outcome // let go by this app (close(), a cancelled caller): not the main app's miss
    }

    internal enum class Check { ABSENT, OTHER_KEY, OURS }

    /** On [Dispatchers.IO], under [lock]. */
    private suspend fun bind(): Source {
        val intent = Intent(ACTION).setPackage(holderPackage)
        when (check(intent)) {
            // absent or older than this release: sign in here (spec 8), looked at again soon
            // ...unless a bound one was let go less than UPDATE_GRACE_MS ago: then it is most likely being updated
            // (removed and put back), so a miss: offline, and the state last heard stays (no own SignedOut published)
            Check.ABSENT -> return if (updating()) missed(null) else ownSource(until = now() + ABSENT_RECHECK_MS)
            // issue #44: a com.onelifestack.app signed with another key is never trusted with state or tokens
            Check.OTHER_KEY -> return ownSource(until = Long.MAX_VALUE)
            Check.OURS -> Unit
        }
        if (now() < retryAt) return Source.Holder // missed a moment ago: not bound, the calls say "can't reach"
        val c = Binding()
        synchronized(bindings) { connection = c }
        val outcome = try {
            withTimeoutOrNull(connectTimeoutMs) {
                suspendCancellableCoroutine<Outcome> { cont ->
                    synchronized(bindings) { c.cont = cont }
                    cont.invokeOnCancellation { release(c) } // a timeout or a cancelled caller leaves no binding
                    val ok = try {
                        app.bindService(intent, c, BIND_FLAGS)
                    } catch (e: SecurityException) {
                        false // the permission refused (no uses-permission)
                    }
                    c.bindReturned()
                    if (!ok) c.answer(Outcome.Missed)
                }
            } ?: Outcome.Missed // no answer in time (already let go)
        } catch (e: CancellationException) {
            release(c)
            throw e
        }
        val binder = when (outcome) {
            is Outcome.Connected -> outcome.binder
            Outcome.Missed -> return missed(c)
            Outcome.Closed -> return Source.Holder // let go meanwhile: the next call binds again, at once
        }
        val r = IAccount.Stub.asInterface(binder)
        return try {
            r.listen(listener)
            val s = AccountState.fromJson(r.state())
            val held = synchronized(bindings) {
                (connection === c && !c.released).also { if (it) { remote = r; source = Source.Holder } }
            }
            if (!held) return Source.Holder // let go meanwhile (closed, or the main app died): bound again on the next call
            _state.value = s
            misses = 0
            retryAt = Long.MIN_VALUE
            Source.Holder
        } catch (e: CancellationException) {
            release(c)
            throw e
        } catch (e: Exception) { // listen/state failed (RemoteException, the holder's own refusal or failure): a miss
            missed(c)
        }
    }

    private fun updating(): Boolean = lostAt?.let { now() - it < UPDATE_GRACE_MS } ?: false

    /** The main app is there but didn't answer: nothing remembered, the next bind waits a little longer. */
    private fun missed(c: Binding?): Source {
        c?.let { release(it, Outcome.Missed) }
        misses++
        retryAt = now() + (RETRY_FIRST_MS shl (misses - 1).coerceAtMost(30)).coerceAtMost(RETRY_MAX_MS)
        return Source.Holder
    }

    /** Whether the main app is installed (with the service) and signed with this app's key. On [Dispatchers.IO]. */
    private fun check(intent: Intent): Check {
        val pm = app.packageManager
        if (pm.resolveService(intent, 0) == null) return Check.ABSENT
        if (Build.VERSION.SDK_INT >= 28) sameKeyByCertificates(pm)?.let { return it }
        return when (pm.checkSignatures(holderPackage, app.packageName)) {
            PackageManager.SIGNATURE_MATCH -> Check.OURS
            PackageManager.SIGNATURE_NO_MATCH -> Check.OTHER_KEY
            else -> Check.ABSENT // gone or being replaced meanwhile, or unsigned: looked at again soon
        }
    }

    /**
     * API 28+: the main app holds this app's current signing certificate in its lineage, or this app holds the main
     * app's (either may have rotated its key). Null when the certificates can't be read (then checkSignatures).
     */
    @RequiresApi(28)
    private fun sameKeyByCertificates(pm: PackageManager): Check? = try {
        keyCheck(
            mine = signers(pm, app.packageName)?.map(::sha256),
            theirs = signers(pm, holderPackage)?.map(::sha256),
            holderHas = { pm.hasSigningCertificate(holderPackage, it, PackageManager.CERT_INPUT_SHA256) },
            iHave = { pm.hasSigningCertificate(app.packageName, it, PackageManager.CERT_INPUT_SHA256) },
        )
    } catch (e: PackageManager.NameNotFoundException) {
        Check.ABSENT
    } catch (e: RuntimeException) {
        null
    }

    @RequiresApi(28)
    private fun signers(pm: PackageManager, pkg: String): Array<Signature>? =
        pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() }

    private fun sha256(s: Signature): ByteArray = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())

    /** One binding: once released it answers nothing more, and it is unbound once, after bindService returned. */
    private inner class Binding : ServiceConnection {
        var cont: CancellableContinuation<Outcome>? = null // guarded by bindings
        var released = false // guarded by bindings
        private var called = false // bindService returned; guarded by bindings
        private var unbound = false // guarded by bindings

        /** Resumes the pending bind once (a cancelled one ignores it). */
        fun answer(o: Outcome) {
            val k = synchronized(bindings) { cont.also { cont = null } } ?: return
            k.resume(o)
        }

        /** bindService returned: a release that came meanwhile (close(), a timeout) unbinds now. */
        fun bindReturned() {
            val unbindNow = synchronized(bindings) {
                called = true
                (released && !unbound).also { if (it) unbound = true }
            }
            if (unbindNow) runCatching { app.unbindService(this) }
        }

        /** Marks it released; true when it should be unbound now (bindService has returned). */
        fun markReleased(): Boolean {
            released = true
            return (called && !unbound).also { if (it) unbound = true }
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) =
            answer(if (service != null) Outcome.Connected(service) else Outcome.Missed)

        override fun onNullBinding(name: ComponentName?) = answer(Outcome.Missed)

        // the main app's process died: this binding is let go, and the next call binds again (and reads afresh)
        override fun onServiceDisconnected(name: ComponentName?) {
            release(this, Outcome.Missed)
        }

        override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)
    }

    /**
     * Lets [c] go: no longer the current binding, unbound (now, or once bindService returns), and a bind still waiting
     * on it is answered with [pending] ([Outcome.Closed] is no miss and sets no backoff).
     */
    private fun release(c: Binding, pending: Outcome = Outcome.Closed) {
        val unbindNow: Boolean
        val k: CancellableContinuation<Outcome>?
        synchronized(bindings) {
            if (c.released) return
            unbindNow = c.markReleased()
            if (connection === c) {
                connection = null
                if (remote != null) lostAt = now()
                remote = null
                if (source == Source.Holder) source = null
            }
            k = c.cont
            c.cont = null
        }
        if (unbindNow) runCatching { app.unbindService(c) }
        k?.resume(pending)
    }

    /**
     * A call to the holder failed: across the process boundary (a dead binder), or the main app answered with a
     * failure of its own (a RuntimeException: its own refusal, a lost key). Either way: let go, and "can't reach". The
     * state last heard stays; a failure is never published as a sign-out.
     */
    private fun lost(r: IAccount): Nothing {
        val c = synchronized(bindings) { connection.takeIf { remote === r } }
        c?.let { release(it, Outcome.Missed) }
        throw IOException(UNREACHABLE)
    }

    /** This app signs in itself until [until]: its own sign-in, read off the main thread ([TokenHolder.load]). */
    private suspend fun ownSource(until: Long): Source {
        _state.value = own.load()
        ownUntil = until
        source = Source.OwnSignIn
        return Source.OwnSignIn
    }

    /**
     * The holder's binder; null when this app signs in itself. An `IOException` when the main app is there but
     * didn't answer (see the class).
     */
    private suspend fun holder(): IAccount? {
        repeat(2) { // once more if the binding was let go between the bind and the read
            if (connect() == Source.OwnSignIn) return null
            remote?.let { return it }
        }
        throw IOException(UNREACHABLE)
    }

    /** The holder's state; a dead binder or a failed answer is "can't reach", never signed out. On [Dispatchers.IO]. */
    private fun read(r: IAccount): AccountState = try {
        AccountState.fromJson(r.state())
    } catch (e: RemoteException) {
        lost(r)
    } catch (e: RuntimeException) {
        lost(r)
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
                // the holder's own answers: unlinked, or it can't refresh now (the binding is fine)
                when (e.message) {
                    AccountService.UNLINKED -> throw DeviceUnlinked()
                    AccountService.NETWORK -> throw IOException(AccountService.NETWORK)
                    else -> lost(r) // its own failure (a lost key, ...)
                }
            } catch (e: RemoteException) {
                lost(r)
            } catch (e: RuntimeException) {
                lost(r)
            }
            if (t == null) _state.value = read(r)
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
     * (no such call) hears the same answer on its next call or refresh. A main app that can't be reached now: an
     * `IOException` (it, too, hears it on its next call).
     */
    suspend fun signOutUnlinked(token: String? = null) {
        if (connect() == Source.OwnSignIn) {
            own.signOutUnlinked().also { _state.value = own.state.value }
            return
        }
        token ?: return
        val r = holder() ?: return signOutUnlinked(token)
        withContext(Dispatchers.IO) {
            try {
                r.unlinked(token)
            } catch (e: RemoteException) {
                lost(r)
            } catch (e: RuntimeException) {
                lost(r) // its own failure: "can't reach" (it hears the same answer on its next call)
            }
            _state.value = read(r)
        }
    }

    /** The phone's sign-in now. An `IOException` when the main app is there but didn't answer (see the class). */
    suspend fun state(): AccountState {
        val r = holder() ?: return own.load().also { _state.value = it }
        return withContext(Dispatchers.IO) { read(r) }.also { _state.value = it }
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
        withContext(Dispatchers.IO) {
            try {
                r.signOut()
            } catch (e: RemoteException) {
                lost(r)
            } catch (e: RuntimeException) {
                lost(r) // not signed out: never said so
            }
        }
        _state.value = AccountState.SignedOut
    }

    /**
     * Lets go of the main app (unbinds), so its process isn't kept for this app: call it when a screen leaves, or
     * after a one-shot read. A bind under way ends at once (no wait, no backoff); the next call binds again. Never
     * blocks; safe from any thread, and more than once. It doesn't leave the client unbound while calls are still in
     * flight: such a call (or any later one) binds again, so call it once this app's own calls are done.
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

        /**
         * How long after a bound main app was let go one that seems gone counts as being updated (a miss, offline),
         * not as uninstalled (own sign-in): a Play update's remove-and-put-back fits well inside it.
         */
        const val UPDATE_GRACE_MS = 10 * 60_000L

        /** How long "no main app installed" stands before it is looked at again (it may be installed meanwhile). */
        const val ABSENT_RECHECK_MS = 30_000L

        /**
         * The key check of API 28+ over SHA-256 certificate digests: the main app holds all of this app's current
         * signers in its lineage ([holderHas]), or this app holds all of the main app's ([iHave]); either may have
         * rotated its key. Null [mine]: can't tell (checkSignatures then); null [theirs]: not installed. Unit-tested
         * here; the platform's `hasSigningCertificate` itself is not (Robolectric doesn't shadow it), so it is
         * untested until a device run.
         */
        internal fun keyCheck(
            mine: List<ByteArray>?,
            theirs: List<ByteArray>?,
            holderHas: (ByteArray) -> Boolean,
            iHave: (ByteArray) -> Boolean,
        ): Check? = when {
            mine.isNullOrEmpty() -> null
            theirs.isNullOrEmpty() -> Check.ABSENT
            mine.all(holderHas) -> Check.OURS
            theirs.all(iHave) -> Check.OURS
            else -> Check.OTHER_KEY
        }

        /** Created on demand, without lending this app's priority to the main app's process (see the class). */
        const val BIND_FLAGS = Context.BIND_AUTO_CREATE or Context.BIND_WAIVE_PRIORITY or Context.BIND_NOT_FOREGROUND
    }
}
