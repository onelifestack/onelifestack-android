package com.onelifestack.android.handover

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.reminders.Due
import com.onelifestack.android.reminders.ReminderRunner
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.MemoryLocalStore
import com.onelifestack.core.handover.Handover
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The wellbeing app uninstalled and installed again, with this app's mark still set: the new install hasn't imported
 * (nor been onboarded), so this app's reminders keep running until it says [Handover.IMPORTED] again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WellbeingReinstallTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private var clock = 1_000L
    private val mark = HandedOver.of(app, now = { clock })

    private fun installWellbeing(at: Long) = shadowOf(app.packageManager).installPackage(
        PackageInfo().apply {
            packageName = Handover.WELLBEING_PACKAGE
            firstInstallTime = at
            applicationInfo = ApplicationInfo().apply { packageName = Handover.WELLBEING_PACKAGE }
        },
    )

    private fun at(hh: Int, mm: Int) = LocalDateTime.of(2026, 12, 1, hh, mm).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val db = MemoryLocalStore()
    private val shown = ArrayList<Due>()
    private val runner = ReminderRunner(
        store = { db }, self = { "phone-1" }, now = { at(10, 0) }, screenInUse = { false }, syncOn = { false },
        notify = { shown += it }, arm = {}, handedOver = mark::active,
    )

    init {
        val water = Starters.ALL.first { it.id == "starter-water" }
        db.tx { Own.reminder(db, "phone-1", water.id, SyncedReminders.fieldsOf(water), at(8, 0)) }
    }

    /** IMPORTED through the provider, as the wellbeing app says it. */
    private fun imported() {
        HandoverProvider.sourceForTest = HandoverAnswers(
            handedOver = mark::active, self = { "phone-1" }, onboarded = { true }, store = { error("not read") }, mark = mark::mark,
        )
        val provider = Robolectric.setupContentProvider(HandoverProvider::class.java, Handover.AUTHORITY)
        provider.call(Handover.IMPORTED, null, null)
    }

    @After fun tearDown() {
        HandoverProvider.sourceForTest = null
    }

    @Test fun aReinstalledWellbeingAppLeavesTheRemindersHereUntilItImportsAgain() = runTest {
        installWellbeing(at = 1_000)
        clock = 2_000
        imported()
        assertTrue(mark.active())
        assertTrue("handed over: nothing shows here", runner.tick().isEmpty())

        // uninstalled and installed again (Robolectric keeps a deleted package hidden, so the new install replaces it)
        installWellbeing(at = 3_000) // a new install, not onboarded yet
        clock = 4_000
        assertEquals("installed again", 3_000L, HandedOver.installedAt(app, Handover.WELLBEING_PACKAGE))
        assertTrue("the old mark is still there", mark.marked())
        assertFalse(mark.active())
        assertEquals("the slot shows here again", 1, runner.tick().size)

        clock = 5_000
        imported() // the new install imported and said so
        assertTrue(mark.active())
        shown.clear()
        assertTrue(runner.tick().isEmpty())
        assertTrue(shown.isEmpty())
    }

    @Test fun anUpdateOfTheWellbeingAppKeepsTheHandover() {
        installWellbeing(at = 1_000)
        clock = 2_000
        imported()
        installWellbeing(at = 1_000) // an update keeps its first install time
        assertTrue(mark.active())
    }
}
