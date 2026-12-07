package com.onelifestack.android.handover

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.onelifestack.core.handover.Handover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Has My Digital Well Being taken over screen time and reminders on this phone? It tells this app once it has imported
 * ([HandoverProvider], [Handover.IMPORTED]); from then on, while it is installed, this app shows neither, reads no
 * usage and arms no reminder. Kept in a plain SharedPreferences file of its own (one boolean, nothing private), not in
 * the account's secrets, which a sign-out clears. Uninstalling the wellbeing app brings both back here.
 */
class HandedOver(private val prefs: SharedPreferences, private val wellbeingInstalled: () -> Boolean) {
    /** The wellbeing app said it imported (ever). */
    fun marked(): Boolean = prefs.getBoolean(KEY, false)

    /** Handed over now: marked, and the wellbeing app is still installed. Reads a file: off the main thread. */
    fun active(): Boolean = marked() && wellbeingInstalled()

    /**
     * The wellbeing app said its own sync is off (the last it said, with its import or a reminder check). With this
     * app's sync on and the handover done, this phone's screen time no longer reaches the account (review #2).
     */
    fun wellbeingSyncOff(): Boolean = !prefs.getBoolean(WELLBEING_SYNC, true)

    /**
     * This phone's screen time no longer reaches the account: the wellbeing app said its sync is off while this app is
     * signed in with sync on ([signedInWithSync], read only when it matters).
     */
    fun syncGap(signedInWithSync: () -> Boolean): Boolean = wellbeingSyncOff() && signedInWithSync()

    /** Kept only when it changed (asked on every wellbeing reminder check). */
    fun wellbeingSync(on: Boolean) {
        if (prefs.getBoolean(WELLBEING_SYNC, true) != on || !prefs.contains(WELLBEING_SYNC)) prefs.edit().putBoolean(WELLBEING_SYNC, on).apply()
    }

    /** Written before the provider answers, so the wellbeing app only goes ahead once it is on disk. */
    fun mark() {
        prefs.edit().putBoolean(KEY, true).commit()
    }

    /**
     * [active] now, then again whenever this file changes (the provider's [mark] lands while a screen is up: review #4).
     * Reads a file: collect it off the main thread.
     */
    fun changes(): Flow<Boolean> = callbackFlow {
        // the listener is called on the main thread: it only signals; the read (a package lookup) runs below, off it
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(listener) // held here: the prefs keep listeners weakly
        send(Unit)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().map { active() }.flowOn(Dispatchers.IO).distinctUntilChanged()

    companion object {
        const val FILE = "handover"
        const val KEY = "handed_over"
        const val WELLBEING_SYNC = "wellbeing_sync"

        fun of(context: Context): HandedOver {
            val app = context.applicationContext
            return HandedOver(app.getSharedPreferences(FILE, Context.MODE_PRIVATE)) { installed(app, Handover.WELLBEING_PACKAGE) }
        }

        /** Needs the package in the manifest's `<queries>` (Android 11+ package visibility). */
        fun installed(context: Context, pkg: String): Boolean = try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }
}
