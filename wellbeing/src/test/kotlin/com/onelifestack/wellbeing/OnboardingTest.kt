package com.onelifestack.wellbeing

import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.ui.AppController.Launch
import com.onelifestack.wellbeing.ui.Everyday
import com.onelifestack.wellbeing.ui.Screen
import com.onelifestack.wellbeing.ui.Tab
import com.onelifestack.wellbeing.ui.TabsData
import com.onelifestack.wellbeing.ui.UsageRows
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * My Digital Well Being's first open and its privacy rules, through the app controller with fakes:
 * - Usage Access is explained before the system settings page opens, and only this app's own grant counts;
 * - the sync switch shows the privacy copy first, and nothing turns sync on without a turn-on wired (SyncSettingsTest
 *   has the real one);
 * - the copy is verbatim, onboarding shows its foot, and the old "private" and encryption lines are nowhere.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingTest {
    private class Phone : AppController.ScreenTime {
        var access = false
        var refreshes = 0
        override fun hasAccess() = access
        override suspend fun refresh(): Today? { refreshes++; return null }
    }

    private class Data : TabsData {
        var sync = false
        override fun now() = 0L
        override fun phoneZone() = "UTC"
        override fun selfId() = "uuid-1"
        override fun usage(from: Long, to: Long) = UsageRows()
        override fun snapshot() = ReminderRunner.Snapshot(emptyList(), emptyList(), AccountSettings())
        override fun upcoming() = emptyMap<String, Long>()
        override fun saveReminder(before: Reminder?, after: Reminder) = true
        override fun deleteReminder(id: String) = Unit
        override fun saveSettings(patch: Map<String, JsonValue>) = Unit
        override fun syncOn() = sync
        override fun newId() = "new-1"
        override val version = "0.1.0"
    }

    private val secrets = MemorySecrets()
    private val phone = Phone()
    private val launched = ArrayList<Launch>()
    private var syncTurnedOn = 0

    private fun TestScope.controller(withSync: Boolean = false): AppController {
        val c = AppController(
            scope = this, // foreground work: advanceUntilIdle runs it (backgroundScope's it would not)
            dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(secrets, 34, MemoryReminders()),
            screenTime = phone,
            tabsData = Data(),
            turnOnSync = if (withSync) ({ syncTurnedOn++ }) else null,
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.launches.collect { launched += it } }
        return c
    }

    private fun AppController.now() = screen.value

    // ---- a lost Keystore key: told once ----

    private class Flag(var on: Boolean) : AppController.Notice {
        var seen = 0
        override fun pending() = on
        override fun seen() { on = false; seen++ }
    }

    @Test fun aResetHistoryIsToldOnceUntilDismissed() = runTest {
        val flag = Flag(on = true)
        val c = AppController(this, StandardTestDispatcher(testScheduler), Onboarding(secrets, 34, MemoryReminders()), phone, Data(), resetNotice = flag)
        assertFalse(c.historyReset.value)
        c.start()
        advanceUntilIdle()
        assertTrue(c.historyReset.value)
        c.dismissHistoryReset()
        advanceUntilIdle()
        assertFalse(c.historyReset.value)
        assertEquals(1, flag.seen)
        c.start() // the next open: not again
        advanceUntilIdle()
        assertFalse(c.historyReset.value)
    }

    @Test fun noResetNoNotice() = runTest {
        val c = AppController(this, StandardTestDispatcher(testScheduler), Onboarding(secrets, 34, MemoryReminders()), phone, Data(), resetNotice = Flag(on = false))
        c.start()
        advanceUntilIdle()
        assertFalse(c.historyReset.value)
    }

    // ---- Usage Access: the reason first, then the settings page ----

    @Test fun aFreshInstallExplainsUsageAccessBeforeAnySettingsPageOpens() = runTest {
        val c = controller()
        c.openUsageAccess() // still loading: nothing has been explained
        assertEquals(emptyList<Launch>(), launched)
        c.start()
        advanceUntilIdle()
        assertEquals(Screen.Onboard(Onboarding.Step.USAGE, canGoBack = false), c.now())
        assertEquals(emptyList<Launch>(), launched) // the explanation shows; nothing opened by itself
        c.openUsageAccess() // "Open settings" on that screen
        assertEquals(listOf(Launch.USAGE_ACCESS_SETTINGS), launched)
    }

    @Test fun noOtherStepOpensTheSettingsPage() = runTest {
        val c = controller()
        c.start()
        advanceUntilIdle()
        c.skipStep()
        advanceUntilIdle()
        assertEquals(Onboarding.Step.NOTIFICATIONS, (c.now() as Screen.Onboard).step)
        c.openUsageAccess()
        assertEquals(emptyList<Launch>(), launched)
    }

    @Test fun onlyThisAppsOwnGrantMovesOnAndOffSaysSo() = runTest {
        val c = controller()
        c.start()
        advanceUntilIdle()
        c.usageCheck() // the person says it's on, but this app's grant isn't
        advanceUntilIdle()
        val s = c.now() as Screen.Onboard
        assertEquals(Onboarding.Step.USAGE, s.step)
        assertTrue(s.note!!.contains("My Digital Well Being"))
        phone.access = true
        c.onStart() // back from settings
        advanceUntilIdle()
        assertEquals(Onboarding.Step.NOTIFICATIONS, (c.now() as Screen.Onboard).step)
    }

    @Test fun homeWithAccessOffSaysSoAndOffersItAgain() = runTest {
        val c = controller()
        c.start()
        advanceUntilIdle()
        repeat(3) { c.skipStep(); advanceUntilIdle() }
        val home = c.now() as Screen.Home
        assertTrue("access off shows as off, not as zero", home.usageOff)
        assertTrue(Onboarding.finished(secrets))
        c.openUsageAccess()
        assertEquals(listOf(Launch.USAGE_ACCESS_SETTINGS), launched)
        phone.access = true
        c.onStart()
        advanceUntilIdle()
        assertFalse((c.now() as Screen.Home).usageOff)
    }

    @Test fun everyOnboardingStepShowsTheFoot() = runTest {
        val c = controller()
        c.start()
        advanceUntilIdle()
        assertEquals(Everyday.FOOT, (c.now() as Screen.Onboard).foot)
    }

    // ---- Settings → Sync & data: the privacy copy before sync ----

    private suspend fun TestScope.settings(c: AppController) {
        c.start()
        advanceUntilIdle()
        repeat(3) { c.skipStep(); advanceUntilIdle() }
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
    }

    @Test fun withSyncOffTheSectionSaysSo() = runTest {
        val c = controller()
        settings(c)
        val s = c.now() as Screen.Settings
        assertFalse(s.syncAsk)
        assertEquals(Everyday.OFF, s.syncText)
    }

    @Test fun theSwitchShowsThePrivacyCopyFirstAndConfirmingNeedsIt() = runTest {
        val c = controller(withSync = true)
        settings(c)
        c.syncConfirm() // no privacy copy shown yet: nothing happens
        advanceUntilIdle()
        assertEquals(0, syncTurnedOn)
        c.syncSwitch(true)
        val asked = c.now() as Screen.Settings
        assertTrue(asked.syncAsk)
        assertEquals(Everyday.PRIVACY, asked.syncText)
        assertEquals(0, syncTurnedOn) // the switch alone turns nothing on
        c.syncCancel()
        assertEquals(Everyday.OFF, (c.now() as Screen.Settings).syncText)
        assertEquals(0, syncTurnedOn)
        c.syncSwitch(true)
        c.syncConfirm()
        advanceUntilIdle()
        assertEquals(1, syncTurnedOn)
    }

    @Test fun inThisVersionConfirmingLeavesSyncOff() = runTest {
        val c = controller()
        settings(c)
        c.syncSwitch(true)
        c.syncConfirm()
        advanceUntilIdle()
        val s = c.now() as Screen.Settings
        assertFalse(s.syncAsk)
        assertEquals(Everyday.OFF, s.syncText)
        assertTrue(s.note!!.contains("stays off"))
    }

    // ---- the copy ----

    @Test fun theCopyIsVerbatim() {
        assertEquals(
            "With sync on, your screen time and reminders are kept on our server, so your other devices can show them: which apps you used, when and for how long, on which device, and your reminders. We keep it for 13 months, then delete it. You can delete all of it at any time in Settings, under Sync & data.",
            Everyday.PRIVACY,
        )
        assertEquals("Sync is off: your screen time and reminders stay on this device, and nothing is sent to our server.", Everyday.OFF)
        assertEquals("Sync is off until you turn it on. With it on, we keep your screen time and reminders for 13 months.", Everyday.FOOT)
    }

    @Test fun theOldLinesAreNowhereInTheApp() {
        val files = File("src/main").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.toList()
        assertTrue(files.size > 10)
        val bad = listOf("Private by default", "private by default", "end-to-end", "End-to-end", "Signed in as")
        val found = files.flatMap { f -> bad.filter { f.readText().contains(it) }.map { "${f.name}: $it" } }
        assertEquals(emptyList<String>(), found)
    }
}
