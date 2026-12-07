package com.onelifestack.wellbeing.handover

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import com.onelifestack.core.handover.Handover

/**
 * The main app's handover provider through `ContentResolver.call` (cross-process: never on the main thread). The main
 * app must be visible (`<queries>` in the manifest) and the provider only answers this app because both are signed
 * with the OneLifeStack key; a package of that name signed otherwise is not ours ([MainApp.Lookup.Absent]).
 */
class AndroidMainApp(
    context: Context,
    private val pkg: String = Handover.MAIN_PACKAGE,
    /** This app's own sync, sent with every ask and the import ([Handover.WELLBEING_SYNC]); null: not said. */
    private val syncOn: () -> Boolean? = { null },
) : MainApp {
    private val app = context.applicationContext
    private val uri = Uri.parse("content://${Handover.AUTHORITY}")

    private fun installed(): Boolean = try {
        app.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun sameKey(): Boolean = app.packageManager.checkSignatures(pkg, app.packageName) == PackageManager.SIGNATURE_MATCH

    /** The provider of [Handover.AUTHORITY], only when the main app is the one that has it. */
    private fun hasProvider(): Boolean = app.packageManager.resolveContentProvider(Handover.AUTHORITY, 0)?.packageName == pkg

    private fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle? = app.contentResolver.call(uri, method, arg, extras)

    /** The extras saying this app's sync, read now (a failure to read it says nothing). */
    private fun syncExtras(): Bundle? = runCatching { syncOn() }.getOrNull()?.let { on -> Bundle().apply { putBoolean(Handover.WELLBEING_SYNC, on) } }

    override fun lookup(): MainApp.Lookup {
        if (!installed()) return MainApp.Lookup.Absent
        // a package of that name signed with another key is not OneLifeStack's main app: never asked, whatever it answers
        if (!sameKey()) return MainApp.Lookup.Absent
        if (!hasProvider()) return MainApp.Lookup.Unknown
        return try {
            val json = call(Handover.STATE, extras = syncExtras())?.getString(Handover.JSON) ?: return MainApp.Lookup.Unknown
            MainApp.Lookup.Answered(Handover.parseState(json))
        } catch (e: Exception) {
            MainApp.Lookup.Unknown
        }
    }

    override fun page(kind: Handover.Kind, after: String?): Handover.Page {
        val extras = Bundle().apply { after?.let { putString(Handover.AFTER, it) } }
        val json = call(Handover.PAGE, kind.wire, extras)?.getString(Handover.JSON) ?: error("no page of ${kind.wire}")
        return Handover.parsePage(kind, json)
    }

    override fun imported() {
        check(call(Handover.IMPORTED, extras = syncExtras())?.getBoolean(Handover.OK) == true) { "the main app didn't take the handover" }
    }

    /** An older main app (from before [Handover.SYNC]) answers nothing: it hears it with the next [Handover.STATE]. */
    override fun syncChanged(on: Boolean) {
        if (!installed() || !sameKey() || !hasProvider()) return
        call(Handover.SYNC, extras = Bundle().apply { putBoolean(Handover.WELLBEING_SYNC, on) })
    }
}
