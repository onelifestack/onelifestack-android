package com.onelifestack.wellbeing.ui

import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings' Family row: offered only to a signed-in account the server says can use Family, never on a TV. */
@OptIn(ExperimentalCoroutinesApi::class)
class FamilyRowTest {
    private var account = AccountView(signedIn = true, holder = false)
    private var family = true
    private var asked = 0
    private val pending = ArrayDeque<CompletableDeferred<Boolean>>()

    private inner class Data : TabsData {
        override fun now() = 1_765_000_000_000L
        override fun phoneZone() = "UTC"
        override fun selfId() = "phone"
        override fun usage(from: Long, to: Long) = UsageRows()
        override fun snapshot() = ReminderRunner.Snapshot(emptyList(), emptyList(), AccountSettings())
        override fun upcoming() = emptyMap<String, Long>()
        override fun saveReminder(before: Reminder?, after: Reminder) = true
        override fun deleteReminder(id: String) = Unit
        override fun saveSettings(patch: Map<String, JsonValue>) = Unit
        override fun syncOn() = false
        override suspend fun account() = account
        override suspend fun familyAvailable(): Boolean { asked++; return pending.removeFirstOrNull()?.await() ?: family }
        override fun newId() = "new-1"
        override val version = "0.1.0"
    }

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
    }

    private suspend fun TestScope.settings(): AppController {
        val c = AppController(
            scope = this,
            dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(MemorySecrets(), 34, MemoryReminders()),
            screenTime = Phone(),
            tabsData = Data(),
        )
        c.start()
        advanceUntilIdle()
        repeat(3) { c.skipStep(); advanceUntilIdle() }
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
        return c
    }

    private val AppController.view get() = (screen.value as Screen.Settings).view!!

    @After fun phoneAgain() = Device.measure(360)

    @Test fun shownWhenTheServerSaysTheAccountCanUseFamily() = runTest {
        assertTrue(settings().view.family)
    }

    @Test fun hiddenWhenTheServerSaysNo() = runTest {
        family = false
        assertFalse(settings().view.family)
    }

    @Test fun hiddenWhenSignedOutAndNotEvenAsked() = runTest {
        account = AccountView(signedIn = false, holder = false)
        assertFalse(settings().view.family)
        assertEquals(0, asked)
    }

    @Test fun hiddenWhenTheAccountIsNotKnown() = runTest {
        account = AccountView(signedIn = null, holder = true)
        assertFalse(settings().view.family)
        assertEquals(0, asked)
    }

    @Test fun hiddenOnATvAndNotAsked() = runTest {
        Device.measure(360, tv = true)
        assertFalse(settings().view.family)
        assertEquals(0, asked)
    }

    @Test fun signingOutElsewhereHidesItOnResume() = runTest {
        val c = settings()
        assertTrue(c.view.family)
        account = AccountView(signedIn = false, holder = false)
        c.onResume()
        advanceUntilIdle()
        assertFalse(c.view.family)
    }

    @Test fun anotherAccountThatCantUseFamilyHidesItOnResume() = runTest {
        val c = settings()
        assertTrue(c.view.family)
        family = false
        c.onResume()
        advanceUntilIdle()
        assertFalse(c.view.family)
        assertEquals("the rest of Settings stays", true, c.view.signedIn)
    }

    @Test fun itAppearsOnResumeOnceTheServerAnswers() = runTest {
        family = false // offline at first
        val c = settings()
        assertFalse(c.view.family)
        family = true
        c.onResume()
        advanceUntilIdle()
        assertTrue(c.view.family)
    }

    @Test fun noBrowserIsSaidOnSettings() = runTest {
        val c = settings()
        c.tabs!!.familyNoBrowser()
        advanceUntilIdle()
        assertEquals(Family.NO_BROWSER, (c.screen.value as Screen.Settings).error)
    }

    @Test fun theLinkIsTheFamilyPageOnTheConfiguredAddress() {
        assertEquals("https://wellbeing.onelifestack.com/family", Family.link("https://wellbeing.onelifestack.com"))
        assertEquals("a trailing slash isn't doubled", "http://dev.test/family", Family.link("http://dev.test/"))
    }

    private fun gate() = CompletableDeferred<Boolean>().also { pending += it }

    @Test fun settingsShowAtOnceWhileTheFamilyAnswerNeverComes() = runTest {
        val never = gate() // never completed
        val c = settings()
        assertEquals("Settings is there", true, c.view.signedIn)
        assertFalse(c.view.family)
        never.cancel() // only so the test scope can end
    }

    @Test fun theAnswerFillsTheRowInOnceItArrives() = runTest {
        val g = gate()
        val c = settings()
        assertFalse(c.view.family)
        g.complete(true)
        advanceUntilIdle()
        assertTrue(c.view.family)
    }

    @Test fun signingOutWhileTheCallIsOutNeverShowsTheRow() = runTest {
        val g = gate()
        val c = settings()
        account = AccountView(signedIn = false, holder = false)
        c.onResume()
        advanceUntilIdle()
        g.complete(true)
        advanceUntilIdle()
        assertFalse(c.view.family)
    }

    @Test fun signingOutWithoutAnyReadStillDropsTheLateAnswer() = runTest {
        val g = gate()
        val c = settings()
        account = AccountView(signedIn = false, holder = false) // no resume yet: the answer comes first
        g.complete(true)
        advanceUntilIdle()
        assertFalse("the answer is for an account that is gone", c.view.family)
    }

    @Test fun switchingAccountWhileTheCallIsOutNeverShowsTheRow() = runTest {
        val g = gate()
        val c = settings()
        account = AccountView(signedIn = true, holder = true) // another account's sign-in
        g.complete(true)
        advanceUntilIdle()
        assertFalse(c.view.family)
    }

    @Test fun anOlderSettingsReadFinishingLastDoesNotRestoreItsView() = runTest {
        val old = gate()
        val c = settings() // read 1: signed in, waiting for Family
        account = AccountView(signedIn = false, holder = false)
        c.goTab(Tab.SETTINGS)
        c.tabs!!.goSettings() // read 2: signed out
        advanceUntilIdle()
        old.complete(true) // read 1 finishes after read 2
        advanceUntilIdle()
        assertEquals(false, c.view.signedIn)
        assertFalse(c.view.family)
    }

    @Test fun anOlderSettingsReadFinishingFirstChangesNothing() = runTest {
        val old = gate()
        val c = settings()
        old.complete(true) // read 1 finishes before read 2 even starts: its answer is current
        advanceUntilIdle()
        assertTrue(c.view.family)
        account = AccountView(signedIn = false, holder = false)
        c.tabs!!.goSettings()
        advanceUntilIdle()
        assertEquals(false, c.view.signedIn)
        assertFalse(c.view.family)
    }

    @Test fun overlappingResumeReadsKeepOnlyTheNewest() = runTest {
        family = false
        val c = settings()
        assertFalse(c.view.family)
        val first = gate()
        val second = gate()
        c.onResume()
        advanceUntilIdle()
        c.onResume()
        advanceUntilIdle()
        first.complete(true) // superseded: ignored
        advanceUntilIdle()
        assertFalse(c.view.family)
        second.complete(true)
        advanceUntilIdle()
        assertTrue(c.view.family)
    }
}
