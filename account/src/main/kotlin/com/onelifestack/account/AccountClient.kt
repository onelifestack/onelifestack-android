package com.onelifestack.account

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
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
 * installed and new enough ([Source.Holder]); otherwise this app's own browser sign-in over [own] and [SignIn]
 * ([Source.OwnSignIn]). Binding needs `<uses-permission android:name="com.onelifestack.permission.ACCOUNT"/>` in the
 * app using this, and the same signing key as the main app.
 */
class AccountClient(
    context: Context,
    private val own: TokenHolder,
    private val holderPackage: String = HOLDER_PACKAGE,
    private val connectTimeoutMs: Long = 3_000,
) {
    sealed interface Source {
        data object Holder : Source
        data object OwnSignIn : Source
    }

    private val app = context.applicationContext
    private val lock = Mutex()
    @Volatile private var remote: IAccount? = null
    @Volatile private var source: Source? = null
    private var connection: ServiceConnection? = null

    private val _state = MutableStateFlow(own.state.value)

    /** The phone's sign-in as last heard (the holder tells of a sign-out while bound). */
    val state: StateFlow<AccountState> = _state

    private val listener = object : IAccountListener.Stub() {
        override fun changed(state: String?) {
            _state.value = AccountState.fromJson(state)
        }
    }

    /** Binds to the holder if there is one; otherwise this app signs in itself. Remembered until the holder goes. */
    suspend fun connect(): Source = lock.withLock { source ?: bind().also { source = it } }

    private suspend fun bind(): Source {
        val intent = Intent(ACTION).setPackage(holderPackage)
        // absent, or older than this release (no service for the action): sign in here (spec 8)
        if (app.packageManager.resolveService(intent, 0) == null) return ownSource()
        val binder = withTimeoutOrNull(connectTimeoutMs) {
            suspendCancellableCoroutine<IBinder?> { cont ->
                val c = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        if (cont.isActive) cont.resume(service)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        remote = null
                        source = null // the next call binds again
                    }

                    override fun onBindingDied(name: ComponentName?) = onServiceDisconnected(name)

                    override fun onNullBinding(name: ComponentName?) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
                connection = c
                val ok = try {
                    app.bindService(intent, c, Context.BIND_AUTO_CREATE)
                } catch (e: SecurityException) {
                    false // signed with another key: the permission refuses
                }
                if (!ok && cont.isActive) cont.resume(null)
            }
        }
        if (binder == null) {
            unbind()
            return ownSource()
        }
        val r = IAccount.Stub.asInterface(binder)
        return try {
            r.listen(listener)
            _state.value = AccountState.fromJson(r.state())
            remote = r
            Source.Holder
        } catch (e: Exception) { // RemoteException, or SecurityException from the holder's own check
            unbind()
            ownSource()
        }
    }

    /** This app signs in itself: its own sign-in, read off the main thread ([TokenHolder.load]). */
    private suspend fun ownSource(): Source {
        _state.value = own.load()
        return Source.OwnSignIn
    }

    /**
     * A current access token, or null when signed out. An `IOException` when it can't be refreshed now;
     * [DeviceUnlinked] when the sign-in ended because this device was unlinked elsewhere (the app erases its data).
     */
    suspend fun accessToken(): String? = handedOut(tokenNow())

    /** The last token handed out by [accessToken] or [renew]: the one an API answer is about ([signOutUnlinked]). */
    @Volatile var lastToken: String? = null
        private set

    private fun handedOut(token: String?): String? = token?.also { lastToken = it }

    private suspend fun tokenNow(): String? {
        if (connect() == Source.OwnSignIn) return own.checkedAccessToken().also { _state.value = own.state.value }
        val r = remote ?: return reconnected { tokenNow() }
        return withContext(Dispatchers.IO) {
            try {
                r.accessToken()
            } catch (e: IllegalStateException) {
                if (e.message == AccountService.UNLINKED) throw DeviceUnlinked()
                throw IOException(e.message ?: AccountService.NETWORK)
            } catch (e: RemoteException) {
                null
            }
        }.also { if (it == null) _state.value = AccountState.fromJson(runCatching { r.state() }.getOrNull()) }
    }

    /**
     * The API answered 401 to [failed]: this app's own sign-in refreshes once ([TokenHolder.renew]); the holder's is
     * asked again (it refreshes on its side). Null: the 401 stands. [DeviceUnlinked] and `IOException` as [accessToken].
     */
    suspend fun renew(failed: String): String? =
        if (connect() == Source.OwnSignIn) handedOut(own.checkedRenew(failed).also { _state.value = own.state.value })
        else accessToken()?.takeIf { it != failed }

    /**
     * The API answered 401 `device_unlinked`: this app's own sign-in is over ([TokenHolder.signOutUnlinked]). Borrowing
     * the holder's, the main app is told about [lastToken] ([IAccount.unlinked]) and ends that session too, so both
     * apps say signed out at once; it ignores a token it no longer holds. An older main app (no such call) or one that
     * can't be reached hears the same answer on its next call or refresh.
     */
    suspend fun signOutUnlinked() {
        if (connect() == Source.OwnSignIn) {
            own.signOutUnlinked().also { _state.value = own.state.value }
            return
        }
        val token = lastToken ?: return
        val r = remote ?: return
        withContext(Dispatchers.IO) {
            runCatching { r.unlinked(token) }
            _state.value = AccountState.fromJson(runCatching { r.state() }.getOrNull())
        }
    }

    suspend fun state(): AccountState {
        if (connect() == Source.OwnSignIn) return own.load().also { _state.value = it }
        val r = remote ?: return reconnected { state() }
        return withContext(Dispatchers.IO) { AccountState.fromJson(runCatching { r.state() }.getOrNull()) }.also { _state.value = it }
    }

    /** Signs out of the phone's account: every OneLifeStack app on it (or only this app's own sign-in). */
    suspend fun signOut() {
        if (connect() == Source.OwnSignIn) {
            own.signOut()
            _state.value = AccountState.SignedOut
            return
        }
        val r = remote ?: return reconnected { signOut() }
        withContext(Dispatchers.IO) { r.signOut() }
        _state.value = AccountState.SignedOut
    }

    private suspend fun <T> reconnected(again: suspend () -> T): T {
        lock.withLock { source = null }
        return again()
    }

    fun unbind() {
        connection?.let { runCatching { app.unbindService(it) } }
        connection = null
        remote = null
    }

    companion object {
        const val ACTION = "com.onelifestack.account.IAccount"
        const val HOLDER_PACKAGE = "com.onelifestack.app"
        const val PERMISSION = "com.onelifestack.permission.ACCOUNT"
    }
}
