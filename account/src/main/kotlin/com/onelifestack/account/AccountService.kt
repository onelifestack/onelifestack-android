package com.onelifestack.account

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.os.RemoteCallbackList
import kotlinx.coroutines.runBlocking
import java.io.IOException

/**
 * Sign in once per phone (spec 4.1): the app holding the account (com.onelifestack.app) lends it to the other
 * OneLifeStack apps through this bound service. The holder app exports a subclass with
 * `android:permission="com.onelifestack.permission.ACCOUNT"` (a `signature` permission), and every call also checks
 * the caller's signing key itself, so an app signed with another key is refused even if the permission were missing.
 *
 * Calls arrive on binder threads and may block (a refresh): never call them from a client's main thread.
 */
abstract class AccountService : Service() {
    /** The process's one [TokenHolder] (the holder app's). */
    abstract fun holder(): TokenHolder

    private val listeners = RemoteCallbackList<IAccountListener>()

    private val tell: (AccountState) -> Unit = { s ->
        val json = AccountState.toJson(s)
        synchronized(listeners) {
            val n = listeners.beginBroadcast()
            try {
                for (i in 0 until n) runCatching { listeners.getBroadcastItem(i).changed(json) }
            } finally {
                listeners.finishBroadcast()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        holder().onChange(tell)
    }

    override fun onDestroy() {
        holder().removeOnChange(tell)
        listeners.kill()
        super.onDestroy()
    }

    /** Same signing key as this app (the shared OneLifeStack key); this app's own calls always pass. */
    open fun callerAllowed(uid: Int): Boolean {
        if (uid == Process.myUid()) return true
        val callers = packageManager.getPackagesForUid(uid) ?: return false
        return callers.isNotEmpty() && callers.all { packageManager.checkSignatures(it, packageName) == PackageManager.SIGNATURE_MATCH }
    }

    private fun check() {
        val uid = Binder.getCallingUid()
        if (!callerAllowed(uid)) throw SecurityException("Not a OneLifeStack app")
    }

    private val binder = object : IAccount.Stub() {
        override fun state(): String {
            check()
            return AccountState.toJson(holder().reload())
        }

        override fun accessToken(): String? {
            check()
            return try {
                runBlocking { holder().checkedAccessToken() }
            } catch (e: DeviceUnlinked) {
                // the phone's sign-in ended because this device was unlinked elsewhere: the borrowing apps erase too
                throw IllegalStateException(UNLINKED)
            } catch (e: IOException) {
                // only these cross a binder: the client turns it back into an IOException
                throw IllegalStateException(NETWORK)
            } catch (e: RuntimeException) {
                throw e
            } catch (e: Exception) {
                // a checked one (a lost Keystore key) would escape the binder thread and take this app down
                throw IllegalStateException(UNAVAILABLE)
            }
        }

        override fun signOut() {
            check()
            try {
                runBlocking { holder().signOut() }
            } catch (e: RuntimeException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException(UNAVAILABLE)
            }
        }

        override fun unlinked(token: String?) {
            check()
            if (token == null) return
            try {
                runBlocking { holder().signOutUnlinked(token) }
            } catch (e: RuntimeException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException(UNAVAILABLE)
            }
        }

        override fun listen(listener: IAccountListener?) {
            check()
            listener?.let { listeners.register(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    companion object {
        const val NETWORK = "network"

        /** The holder couldn't read its own sign-in (e.g. a lost Keystore key). */
        const val UNAVAILABLE = "unavailable"

        /** The sign-in ended because this device was unlinked elsewhere ([DeviceUnlinked]); an older client reads it as offline. */
        const val UNLINKED = "unlinked"
    }
}
