package com.onelifestack.wellbeing.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * PR #45 re-review N1: the main app holds the sign-in but doesn't answer (`signedIn == null`). On a 360 dp phone at
 * font scale 2.0, Settings → Sync & data still offers "Open OneLifeStack" and the on-phone delete (the rule: delete is
 * always offered and answers), says the account can't be shown, and offers neither this app's own Sign in nor the switch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsUnknownAccountTest {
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
        override fun syncOn() = true
        override suspend fun account() = AccountView(signedIn = null, holder = true)
        override fun newId() = "new-1"
        override val version = "0.1.0"
    }

    private fun controller(): AppController {
        val ob = Onboarding(MemorySecrets(), 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(null)
        return AppController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatcher = Dispatchers.Unconfined,
            onboarding = ob,
            screenTime = Phone(),
            tabsData = Data(),
            deleteLocal = { },
            deleteEverything = { error("the server's delete needs the main app") },
        ).also {
            it.start()
            it.goTab(Tab.SETTINGS)
        }
    }

    @Test fun openTheMainAppAndTheOnPhoneDeleteAreThereAtFontScaleTwo() {
        val model = controller()
        val s = model.screen.value as Screen.Settings
        assertNull("not known", s.view!!.signedIn)
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
                val screen by model.screen.collectAsState()
                (screen as? Screen.Settings)?.let { SettingsScreen(model, it) }
            }
        }
        compose.onNodeWithText(Everyday.ACCOUNT_UNKNOWN).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open OneLifeStack").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(Everyday.DELETE_LOCAL).performScrollTo().assertIsDisplayed()
        assertEquals("no own Sign in", 0, compose.onAllNodesWithText("Sign in").fetchSemanticsNodes().size)
        assertEquals("no signed-out copy", 0, compose.onAllNodesWithText(Everyday.SIGNED_OUT).fetchSemanticsNodes().size)
        assertEquals("no switch", 0, compose.onAllNodesWithText("Sync").fetchSemanticsNodes().size)

        // the delete answers: its ask, for this phone's copy
        compose.onNodeWithText(Everyday.DELETE_LOCAL).performClick()
        assertTrue((model.screen.value as Screen.Settings).deleteAsk)
    }
}
