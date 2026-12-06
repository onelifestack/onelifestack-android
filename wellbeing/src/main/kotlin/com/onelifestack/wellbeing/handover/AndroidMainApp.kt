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
class AndroidMainApp(context: Context, private val pkg: String = Handover.MAIN_PACKAGE) : MainApp {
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

    override fun lookup(): MainApp.Lookup {
        if (!installed()) return MainApp.Lookup.Absent
        if (!hasProvider()) return MainApp.Lookup.Unknown
        return try {
            val json = call(Handover.STATE)?.getString(Handover.JSON) ?: return MainApp.Lookup.Unknown
            MainApp.Lookup.Answered(Handover.parseState(json))
        } catch (e: SecurityException) {
            // refused: a package of that name signed with another key is not OneLifeStack's main app
            if (sameKey()) MainApp.Lookup.Unknown else MainApp.Lookup.Absent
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
        check(call(Handover.IMPORTED)?.getBoolean(Handover.OK) == true) { "the main app didn't take the handover" }
    }
}
