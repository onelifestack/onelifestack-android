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
        override fun state(): Handover.State {
            reads++
            return Handover.State(remindersOn = true, reminderIds = setOf("starter-water"), hasData = true, handedOver = imported > 0)
        }
        override fun page(kind: Handover.Kind, after: String?): String {
            reads++
            return Handover.pageJson(listOf(Handover.Hour("com.a", 1_764_583_200_000, 60)), null)
        }
        override fun imported() {
            imported++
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

    private fun stranger(): Int {
        val uid = Process.myUid() + 7
        pm.setPackagesForUid(uid, "com.stranger")
        pm.installPackage(PackageInfo().apply {
            packageName = "com.stranger"
            applicationInfo = ApplicationInfo().apply { packageName = "com.stranger"; this.uid = uid }
            @Suppress("DEPRECATION")
            signatures = arrayOf(Signature("0badc0de"))
        })
        return uid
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
