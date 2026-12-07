package com.onelifestack.wellbeing.handover

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.content.pm.Signature
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.onelifestack.core.handover.Handover
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneOffset

/** The real client of the main app's handover provider, over Robolectric's package manager and resolver. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidMainAppTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val pm get() = shadowOf(app.packageManager)

    /** The main app's provider as a stand-in: answers, or refuses like the real one does a stranger. */
    class StandInProvider : ContentProvider() {
        override fun onCreate() = true
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (refuse) throw SecurityException("Not a OneLifeStack app")
            return when (method) {
                Handover.STATE -> Bundle().apply {
                    putString(Handover.JSON, Handover.stateJson(Handover.State(remindersOn = !told, reminderIds = if (told) emptySet() else setOf("starter-water"), hasData = true, handedOver = told)))
                }
                Handover.PAGE -> Bundle().apply {
                    val rows = if (arg == Handover.Kind.HOURS.wire) listOf(Handover.Hour("com.a", 1_764_583_200_000, 60)) else emptyList()
                    putString(Handover.JSON, Handover.pageJson(rows, null))
                }
                Handover.IMPORTED -> Bundle().apply { told = true; putBoolean(Handover.OK, true) }
                else -> null
            }
        }
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

        companion object {
            var refuse = false
            var told = false
        }
    }

    init {
        @Suppress("DEPRECATION")
        pm.getInternalMutablePackageInfo(app.packageName).signatures = arrayOf(Signature(OUR_KEY))
    }

    /** This app is signed with [OUR_KEY]; the main app with [signature]. */
    private fun installMain(signature: String? = OUR_KEY) = pm.installPackage(
        PackageInfo().apply {
            packageName = Handover.MAIN_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = Handover.MAIN_PACKAGE }
            @Suppress("DEPRECATION")
            signatures = signature?.let { arrayOf(Signature(it)) }
        },
    )

    private fun withProvider() {
        val info = ProviderInfo().apply {
            authority = Handover.AUTHORITY
            packageName = Handover.MAIN_PACKAGE
            name = StandInProvider::class.java.name
            applicationInfo = ApplicationInfo().apply { packageName = Handover.MAIN_PACKAGE }
        }
        pm.addOrUpdateProvider(info)
        Robolectric.buildContentProvider(StandInProvider::class.java).create(info)
    }

    private fun import(db: MemoryLocalStore) =
        ImportFromMainApp({ db }, AndroidMainApp(app), { "local-uuid" }, { 1_764_583_200_000 + 60_000 }, { ZoneOffset.UTC }).run()

    @Test fun noMainAppInstalledTheImportIsANoOp() {
        StandInProvider.refuse = false
        StandInProvider.told = false
        assertEquals(MainApp.Lookup.Absent, AndroidMainApp(app).lookup())
        val db = MemoryLocalStore()
        assertEquals(ImportFromMainApp.Result.NoMainApp, import(db))
        assertTrue(db.hours.isEmpty() && db.kvs.isEmpty() && db.outboxRows.isEmpty())
    }

    @Test fun aMainAppFromBeforeTheHandoverCantBeAsked() {
        installMain()
        assertEquals(MainApp.Lookup.Unknown, AndroidMainApp(app).lookup())
        assertEquals(ImportFromMainApp.Result.NotYet, import(MemoryLocalStore()))
    }

    @Test fun aMainAppThatAnswersIsImportedAndTold() {
        StandInProvider.refuse = false
        StandInProvider.told = false
        installMain()
        withProvider()
        val before = AndroidMainApp(app).lookup() as MainApp.Lookup.Answered
        assertTrue(before.state.remindersOn)
        val db = MemoryLocalStore()
        val r = import(db)
        assertEquals(ImportFromMainApp.Result.Imported(1, told = true), r)
        assertEquals(60, db.hour("local-uuid", "com.a", 1_764_583_200_000)!!.seconds)
        val after = AndroidMainApp(app).lookup() as MainApp.Lookup.Answered
        assertTrue("its reminders are off once told", !after.state.remindersOn)
    }

    @Test fun aPackageOfThatNameSignedWithAnotherKeyIsNotOurs() {
        StandInProvider.refuse = true
        installMain(signature = "0badc0de")
        withProvider()
        assertEquals(MainApp.Lookup.Absent, AndroidMainApp(app).lookup())
        StandInProvider.refuse = false
    }

    @Test fun aPackageOfThatNameSignedWithAnotherKeyIsNotAskedEvenIfItAnswers() {
        StandInProvider.refuse = false
        StandInProvider.told = false
        installMain(signature = "0badc0de")
        withProvider()
        assertEquals(MainApp.Lookup.Absent, AndroidMainApp(app).lookup())
        val db = MemoryLocalStore()
        assertEquals(ImportFromMainApp.Result.NoMainApp, import(db))
        assertTrue("nothing imported from it", db.hours.isEmpty())
        assertTrue("and it isn't told", !StandInProvider.told)
    }

    private companion object {
        const val OUR_KEY = "cafef00d"
    }
}
