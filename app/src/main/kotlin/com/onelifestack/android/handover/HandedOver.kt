package com.onelifestack.android.handover

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.onelifestack.core.handover.Handover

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

    /** Written before the provider answers, so the wellbeing app only goes ahead once it is on disk. */
    fun mark() {
        prefs.edit().putBoolean(KEY, true).commit()
    }

    companion object {
        const val FILE = "handover"
        const val KEY = "handed_over"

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
