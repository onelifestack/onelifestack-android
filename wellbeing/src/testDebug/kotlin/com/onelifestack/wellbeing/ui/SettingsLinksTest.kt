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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings' links Google Play asks for: the privacy policy for everyone, deleting the account for a signed-in person. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLinksTest {
    @get:Rule val compose = createComposeRule()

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

    private fun rows(t: String) = compose.onAllNodesWithText(t).fetchSemanticsNodes().size
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private fun tap(t: String) = compose.onNodeWithText(t).performScrollTo().assertIsDisplayed().performClick()

    @Test fun thePrivacyPolicyOpensSignedInOrNot() {
        account = AccountView(signedIn = false, holder = false)
        open()
        tap(Links.PRIVACY_TITLE)
        val i = app.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertEquals("https://onelifestack.com/privacy", i.dataString)
    }

    @Test fun deletingTheAccountOpensTheAccountsPage() {
        open()
        tap(Links.DELETE_ACCOUNT_TITLE)
        assertEquals(Links.account(BuildConfig.ACCOUNTS_URL), app.nextStartedActivity.dataString)
    }

    @Test fun thereIsNoAccountToDeleteSignedOut() {
        account = AccountView(signedIn = false, holder = false)
        open()
        assertEquals(0, rows(Links.DELETE_ACCOUNT_TITLE))
    }

    @Test fun withNoBrowserTheAddressIsSaid() {
        app.checkActivities(true) // nothing handles the link: startActivity throws
        open()
        tap(Links.PRIVACY_TITLE)
        compose.waitForIdle()
        compose.onNodeWithText(Links.noBrowser(Links.PRIVACY)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theAccountPageAddress() {
        assertEquals("https://accounts.example/account", Links.account("https://accounts.example/"))
    }
}
