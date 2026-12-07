package com.onelifestack.android.handover

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Bundle
import android.os.Process
import com.onelifestack.core.handover.Handover
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder

/** The main app's handover provider: only an app signed with the same key is answered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HandoverProviderTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val pm get() = shadowOf(app.packageManager)

    private class FakeSource : HandoverProvider.Source {
        var reads = 0
        var imported = 0
        val wellbeingSync = ArrayList<Boolean?>()
        override fun state(wellbeingSyncOn: Boolean?): Handover.State {
            reads++
            wellbeingSync += wellbeingSyncOn
            return Handover.State(remindersOn = true, reminderIds = setOf("starter-water"), hasData = true, handedOver = imported > 0)
        }
        override fun page(kind: Handover.Kind, after: String?): String {
            reads++
            return Handover.pageJson(listOf(Handover.Hour("com.a", 1_764_583_200_000, 60)), null)
        }
        override fun imported(wellbeingSyncOn: Boolean?) {
            imported++
            wellbeingSync += wellbeingSyncOn
        }
    }

    private val source = FakeSource()
    private lateinit var provider: HandoverProvider

    @Before fun setUp() {
        HandoverProvider.sourceForTest = source
        provider = Robolectric.setupContentProvider(HandoverProvider::class.java, Handover.AUTHORITY)
    }

    @After fun tearDown() {
        HandoverProvider.sourceForTest = null
        ShadowBinder.reset()
    }

    private val ourKey = Signature("cafef00d")

    /** Another package on its own uid, signed with [key]; this app is signed with [ourKey]. */
    private fun other(pkg: String, key: Signature, uidOffset: Int): Int {
        @Suppress("DEPRECATION")
        pm.getInternalMutablePackageInfo(app.packageName).signatures = arrayOf(ourKey)
        val uid = Process.myUid() + uidOffset
        pm.setPackagesForUid(uid, pkg)
        pm.installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = ApplicationInfo().apply { packageName = pkg; this.uid = uid }
            @Suppress("DEPRECATION")
            signatures = arrayOf(key)
        })
        return uid
    }

    private fun stranger(): Int = other("com.stranger", Signature("0badc0de"), 7)

    @Test fun anotherAppSignedWithTheSameKeyIsAnswered() {
        ShadowBinder.setCallingUid(other(Handover.WELLBEING_PACKAGE, ourKey, 11))
        val s = Handover.parseState(call(Handover.STATE)!!.getString(Handover.JSON)!!)
        assertEquals(setOf("starter-water"), s.reminderIds)
        assertTrue(call(Handover.IMPORTED)!!.getBoolean(Handover.OK))
        assertEquals(1, source.imported)
    }

    private fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle? = provider.call(method, arg, extras)

    @Test fun aCallFromAnAppWithAnotherSignatureIsRefused() {
        ShadowBinder.setCallingUid(stranger())
        val calls = listOf<() -> Unit>(
            { call(Handover.STATE) },
            { call(Handover.PAGE, Handover.Kind.HOURS.wire) },
            { call(Handover.IMPORTED) },
        )
        for (c in calls) {
            try {
                c()
                fail("a caller signed with another key was answered")
            } catch (e: SecurityException) {
                // refused by the provider itself, even if the manifest's permission were missing
            }
        }
        assertEquals("nothing read", 0, source.reads)
        assertEquals("nothing handed over", 0, source.imported)
    }

    @Test fun anUnknownUidIsRefused() {
        ShadowBinder.setCallingUid(Process.myUid() + 99) // no package for it
        try {
            call(Handover.STATE)
            fail("answered a uid with no package")
        } catch (e: SecurityException) {
        }
    }

    @Test fun theSameKeyIsAnsweredStatePagesAndTheImport() {
        ShadowBinder.setCallingUid(Process.myUid())
        val s = Handover.parseState(call(Handover.STATE)!!.getString(Handover.JSON)!!)
        assertTrue(s.remindersOn)
        assertEquals(setOf("starter-water"), s.reminderIds)
        val p = Handover.parsePage(Handover.Kind.HOURS, call(Handover.PAGE, Handover.Kind.HOURS.wire)!!.getString(Handover.JSON)!!)
        assertEquals(listOf<Handover.Row>(Handover.Hour("com.a", 1_764_583_200_000, 60)), p.rows)
        assertTrue(call(Handover.IMPORTED)!!.getBoolean(Handover.OK))
        assertEquals(1, source.imported)
    }

    @Test fun aFailureReadingTheStoreAnswersNothingInsteadOfCrossingTheBinder() {
        HandoverProvider.sourceForTest = object : HandoverProvider.Source {
            override fun state(wellbeingSyncOn: Boolean?): Handover.State = throw IllegalStateException("database locked")
            override fun page(kind: Handover.Kind, after: String?): String = throw RuntimeException("keystore")
            override fun imported(wellbeingSyncOn: Boolean?) = throw IllegalStateException("disk full")
        }
        ShadowBinder.setCallingUid(Process.myUid())
        assertNull(call(Handover.STATE))
        assertNull(call(Handover.PAGE, Handover.Kind.HOURS.wire))
        assertNull("not told: the wellbeing app tries again", call(Handover.IMPORTED))
    }

    /** Review #2: the wellbeing app's own sync rides along with its asks; an older one that doesn't say gives null. */
    @Test fun theWellbeingAppsSyncReachesTheSource() {
        ShadowBinder.setCallingUid(Process.myUid())
        call(Handover.STATE, extras = Bundle().apply { putBoolean(Handover.WELLBEING_SYNC, false) })
        call(Handover.STATE)
        call(Handover.IMPORTED, extras = Bundle().apply { putBoolean(Handover.WELLBEING_SYNC, true) })
        assertEquals(listOf(false, null, true), source.wellbeingSync)
    }

    @Test fun anUnknownMethodOrKindAnswersNothing() {
        ShadowBinder.setCallingUid(Process.myUid())
        assertNull(call("drop_everything"))
        assertNull(call(Handover.PAGE, "passwords"))
        assertFalse(source.imported > 0)
    }

    @Test fun theProviderOffersNoRowsThroughQueryOrWrites() {
        ShadowBinder.setCallingUid(Process.myUid())
        val uri = android.net.Uri.parse("content://${Handover.AUTHORITY}/hours")
        assertNull(provider.query(uri, null, null, null, null))
        try {
            provider.delete(uri, null, null)
            fail("a write was taken")
        } catch (e: UnsupportedOperationException) {
        }
    }
}
