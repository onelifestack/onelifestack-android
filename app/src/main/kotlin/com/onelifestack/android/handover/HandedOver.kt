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
 * the account's secrets, which a sign-out clears. Uninstalling the wellbeing app brings both back here; so does
 * installing it again, until the new install has imported ([active]).
 */
class HandedOver(
    private val prefs: SharedPreferences,
    /** When the wellbeing app installed now was first installed (`firstInstallTime`, ms); null: not installed. */
    private val wellbeingInstalledAt: () -> Long?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The wellbeing app said it imported (ever). */
    fun marked(): Boolean = prefs.getBoolean(KEY, false)

    /**
     * Handed over now: marked, and the wellbeing app that said so is still installed. One installed after the mark
     * (uninstalled and installed again) hasn't imported nor been onboarded yet, so the mark is ignored and this app keeps
     * its reminders and screen time until that install says [Handover.IMPORTED] again ([mark] stamps a new time). An
     * update keeps `firstInstallTime`, so it keeps the handover. A mark with no time (an earlier build of this branch)
     * counts as older than any install: reminders run here until the next import (fail open, ruling 2). Reads a file
     * and a package: off the main thread.
     */
    fun active(): Boolean {
        if (!marked()) return false
        val installedAt = wellbeingInstalledAt() ?: return false
        return installedAt <= prefs.getLong(AT, Long.MIN_VALUE)
    }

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
        prefs.edit().putBoolean(KEY, true).putLong(AT, now()).commit()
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

        /** When [KEY] was last set (wall clock, ms), compared with the wellbeing app's `firstInstallTime`. */
        const val AT = "handed_over_at"
        const val WELLBEING_SYNC = "wellbeing_sync"

        fun of(context: Context, now: () -> Long = System::currentTimeMillis): HandedOver {
            val app = context.applicationContext
            return HandedOver(app.getSharedPreferences(FILE, Context.MODE_PRIVATE), { installedAt(app, Handover.WELLBEING_PACKAGE) }, now)
        }

        /** [pkg]'s `firstInstallTime`; null when not installed (needs the package in `<queries>`). */
        fun installedAt(context: Context, pkg: String): Long? = try {
            context.packageManager.getPackageInfo(pkg, 0).firstInstallTime
        } catch (e: PackageManager.NameNotFoundException) {
            null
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
