package com.onelifestack.wellbeing.ui

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.BuildConfig
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The Settings Family row as drawn: its title, what a tap opens, and that a phone with no browser doesn't crash. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsFamilyRowTest {
    @get:Rule val compose = createComposeRule()

    private var family = true
    private var account = AccountView(signedIn = true, holder = false)

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
    }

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
        override suspend fun familyAvailable() = family
        override fun newId() = "new-1"
        override val version = "0.1.0"
    }

    @After fun phoneAgain() = Device.measure(360)

    private fun open() {
        val ob = Onboarding(MemorySecrets(), 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(null)
        val model = AppController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatcher = Dispatchers.Unconfined,
            onboarding = ob,
            screenTime = Phone(),
            tabsData = Data(),
            signInAvailable = true,
        ).also {
            it.start()
            it.goTab(Tab.SETTINGS)
        }
        compose.setContent {
            val screen by model.screen.collectAsState()
            (screen as? Screen.Settings)?.let { SettingsScreen(model, it) }
        }
    }

    private fun familyRows() = compose.onAllNodesWithText("Family").fetchSemanticsNodes().size

    @Test fun theRowIsShownWhenFamilyIsAvailable() {
        open()
        compose.onNodeWithText("Family").performScrollTo().assertIsDisplayed()
    }

    @Test fun theRowIsShownOnATabletToo() {
        Device.measure(720)
        open()
        compose.onNodeWithText("Family").performScrollTo().assertIsDisplayed()
    }

    @Test fun theRowIsHiddenWhenFamilyIsNotAvailable() {
        family = false
        open()
        assertEquals(0, familyRows())
    }

    @Test fun theRowIsHiddenSignedOut() {
        account = AccountView(signedIn = false, holder = false)
        open()
        assertEquals(0, familyRows())
    }

    @Test fun theRowIsHiddenOnATv() {
        Device.measure(360, tv = true)
        open()
        assertEquals(0, familyRows())
    }

    @Test fun aTapOpensTheFamilyPageInTheBrowser() {
        open()
        compose.onNodeWithText("Family").performScrollTo().performClick()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val i = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals(Family.link(BuildConfig.SERVER_URL), i.dataString)
    }

    @Test fun aPhoneWithNoBrowserSaysSoInsteadOfCrashing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).checkActivities(true) // nothing handles the link: startActivity throws
        open()
        compose.onNodeWithText("Family").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(Family.NO_BROWSER).performScrollTo().assertIsDisplayed()
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
