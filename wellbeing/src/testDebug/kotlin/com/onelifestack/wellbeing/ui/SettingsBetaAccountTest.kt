package com.onelifestack.wellbeing.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Material 3 Settings: in a beta with no accounts host and nobody signed in, "Account & sync" shows the design's
 * disabled "Sync with your account" row with the beta's own words (SIGN_IN_NOT_IN_BUILD), not a Sign in button that
 * fails. The Appearance choice (Light / Dark / Same as phone) is there and kept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsBetaAccountTest {
    @get:Rule val compose = createComposeRule()

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
    }

    private class Data : TabsData {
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
        override suspend fun account() = AccountView(signedIn = false, holder = false)
        override fun newId() = "new-1"
        override val version = "0.1.0"
    }

    private fun controller(signInAvailable: Boolean): AppController {
        val ob = Onboarding(MemorySecrets(), 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(null)
        return AppController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatcher = Dispatchers.Unconfined,
            onboarding = ob,
            screenTime = Phone(),
            tabsData = Data(),
            signInAvailable = signInAvailable,
        ).also {
            it.start()
            it.goTab(Tab.SETTINGS)
        }
    }

    private fun show(model: AppController) = compose.setContent {
        val screen by model.screen.collectAsState()
        (screen as? Screen.Settings)?.let { SettingsScreen(model, it) }
    }

    @Test fun aBetaWithNoAccountsHostSaysSoInsteadOfOfferingSignIn() {
        val model = controller(signInAvailable = false)
        show(model)
        compose.onNodeWithText("Sync with your account").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(AppController.SIGN_IN_NOT_IN_BUILD).performScrollTo().assertIsDisplayed()
        assertEquals("no Sign in button", 0, compose.onAllNodesWithText("Sign in").fetchSemanticsNodes().size)
    }

    @Test fun aBuildWithAccountsStillOffersSignIn() {
        val model = controller(signInAvailable = true)
        show(model)
        compose.onNodeWithText("Sign in").performScrollTo().assertIsDisplayed()
    }

    @Test fun appearanceIsChosenAndKept() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.getSharedPreferences("ols_theme", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        ThemeChoice.load(ctx)
        val model = controller(signInAvailable = false)
        show(model)
        compose.onNodeWithText("Dark").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(ThemeMode.DARK, ThemeChoice.mode.value)
        compose.onNodeWithText("Same as phone").performClick()
        compose.waitForIdle()
        assertEquals(ThemeMode.SYSTEM, ThemeChoice.mode.value)
        assertFalse(ThemeChoice.load(ctx)) // only an explicit Dark is "dark"
        ThemeChoice.set(ctx, false)
    }
}
