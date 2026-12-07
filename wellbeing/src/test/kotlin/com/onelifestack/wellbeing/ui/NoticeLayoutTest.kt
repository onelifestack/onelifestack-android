package com.onelifestack.wellbeing.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * PR #31 review 2: the one-time notices (history reset, unlinked) never squash the screen. On a 360x640 dp phone at
 * font scale 2.0, with both showing, every OK is on screen and the tab bar is still there; the notices' text scrolls
 * within their capped height.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoticeLayoutTest {
    @get:Rule val compose = createComposeRule()

    private class Pending : AppController.Notice {
        override fun pending() = true
        override fun seen() = Unit
    }

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
    }

    private fun controller(reset: Boolean): AppController {
        val ob = Onboarding(MemorySecrets(), 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(null)
        return AppController(
            scope = CoroutineScope(Dispatchers.Unconfined),
            dispatcher = Dispatchers.Unconfined,
            onboarding = ob,
            screenTime = Phone(),
            resetNotice = if (reset) Pending() else null,
            unlinkedNotice = Pending(),
        ).also { it.start() }
    }

    private fun show(model: AppController) = compose.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
            AppScreens(model, Screen.Home())
        }
    }

    /** The notices take at most about 40% of the screen's height, so the screen under them is still usable. */
    private fun assertCapped() {
        val h = compose.onNodeWithTag(NOTICES_TAG).getBoundsInRoot().height
        assertTrue("notices $h tall on a 640 dp screen", h <= (640 * 0.4f + 1).dp)
        compose.onNodeWithText("Today on this phone").assertIsDisplayed()
    }

    @Test fun theUnlinkedNoticeAtLargeFontKeepsOkAndTheTabBarOnScreen() {
        val model = controller(reset = false)
        assertTrue(model.unlinked.value)
        show(model)
        compose.onNodeWithText("OK").assertIsDisplayed()
        compose.onNodeWithText(Tab.HOME.label).assertIsDisplayed()
        compose.onNodeWithText(Tab.SETTINGS.label).assertIsDisplayed()
        assertCapped()
    }

    @Test fun bothNoticesAtLargeFontStillFitWithTheirOksAndTheTabBar() {
        val model = controller(reset = true)
        show(model)
        val oks = compose.onAllNodesWithText("OK")
        assertEquals(2, oks.fetchSemanticsNodes().size)
        oks[0].assertIsDisplayed()
        oks[1].assertIsDisplayed()
        compose.onNodeWithText(Tab.HOME.label).assertIsDisplayed()
        assertCapped()
    }
}
