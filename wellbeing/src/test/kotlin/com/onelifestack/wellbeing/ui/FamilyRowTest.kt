package com.onelifestack.wellbeing.ui

import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.usage.Today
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
        override suspend fun familyAvailable(): Boolean { asked++; return family }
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
}
