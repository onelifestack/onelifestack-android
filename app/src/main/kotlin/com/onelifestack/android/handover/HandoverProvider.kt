package com.onelifestack.android.handover

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import com.onelifestack.android.usage.ScreenTimeService
import com.onelifestack.core.handover.Handover

/**
 * The handover to My Digital Well Being (p2b Task 4): this phone's screen-time history and the reminders, read-only,
 * through `ContentResolver.call` ([Handover.STATE], [Handover.PAGE], [Handover.IMPORTED], [Handover.SYNC]). Exported with the signature
 * permission `com.onelifestack.permission.ACCOUNT`; and since Android doesn't apply a provider's permissions to
 * `call()`, every call checks the caller's signing key itself: only apps signed with the shared OneLifeStack key are
 * answered. No query, no writes. Calls arrive on binder threads (the database may be opened there, never on main).
 */
class HandoverProvider : ContentProvider() {
    /** What the provider answers from (the app's: [ScreenTimeService.handover]). */
    interface Source {
        /** [wellbeingSyncOn]: the caller's own sync, when it said ([Handover.WELLBEING_SYNC]). */
        fun state(wellbeingSyncOn: Boolean? = null): Handover.State
        fun page(kind: Handover.Kind, after: String?): String
        fun imported(wellbeingSyncOn: Boolean? = null)

        /** The wellbeing app's sync was just turned [on] or off ([Handover.SYNC]). */
        fun wellbeingSyncChanged(on: Boolean) {}
    }

    // nothing is read at start: the database opens on the first call, off the main thread
    override fun onCreate(): Boolean = true

    private fun source(): Source = sourceForTest ?: ScreenTimeService.get(requireNotNull(context)).handover

    /** Same signing key as this app; this app's own calls always pass. */
    private fun callerAllowed(uid: Int): Boolean {
        if (uid == Process.myUid()) return true
        val ctx = context ?: return false
        val pm = ctx.packageManager
        val callers = pm.getPackagesForUid(uid) ?: return false
        return callers.isNotEmpty() && callers.all { pm.checkSignatures(it, ctx.packageName) == PackageManager.SIGNATURE_MATCH }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!callerAllowed(Binder.getCallingUid())) throw SecurityException("Not a OneLifeStack app")
        // a store that can't be read answers nothing (the wellbeing app asks again later); nothing crosses the binder
        return try {
            answer(method, arg, extras)
        } catch (e: Exception) {
            android.util.Log.w("OneLifeStack", "handover: $method not answered", e)
            null
        }
    }

    private fun answer(method: String, arg: String?, extras: Bundle?): Bundle? {
        val wellbeingSync = extras?.takeIf { it.containsKey(Handover.WELLBEING_SYNC) }?.getBoolean(Handover.WELLBEING_SYNC)
        return when (method) {
            Handover.STATE -> Bundle().apply { putString(Handover.JSON, Handover.stateJson(source().state(wellbeingSync))) }
            Handover.PAGE -> {
                val kind = Handover.Kind.of(arg) ?: return null
                Bundle().apply { putString(Handover.JSON, source().page(kind, extras?.getString(Handover.AFTER))) }
            }
            Handover.SYNC -> {
                source().wellbeingSyncChanged(wellbeingSync ?: return null)
                Bundle().apply { putBoolean(Handover.OK, true) }
            }
            Handover.IMPORTED -> {
                source().imported(wellbeingSync)
                Bundle().apply { putBoolean(Handover.OK, true) }
            }
            else -> null
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")

    companion object {
        /** JVM tests only: the source in place of the app's. */
        @Volatile internal var sourceForTest: Source? = null
    }
}
