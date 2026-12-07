package com.onelifestack.wellbeing.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.sync.EverydayRunner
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
 * font scale 2.0 the notice's OK is on screen, at least 48 dp, with some of its text, and the tab bar and the screen's
 * title are still there; the notice takes at most 40% of the height and its text scrolls. One notice at a time; in
 * landscape (360 dp tall) OK and a line of text still show.
 *
 * Debug unit tests only (src/testDebug): the Compose test host activity comes from ui-test-manifest, a debug-only
 * dependency.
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

    /** One notice's OK, a line of its text, the tab bar; the notice no taller than [maxDp]. */
    private fun assertUsable(text: String, maxDp: Float) {
        compose.onNodeWithText("OK").assertIsDisplayed()
        assertTrue("OK at least 48 dp", compose.onNodeWithText("OK").getBoundsInRoot().height >= 47.5.dp)
        val t = compose.onNodeWithText(text)
        t.assertIsDisplayed()
        assertTrue("a line of the notice shows", t.getBoundsInRoot().height >= 23.5.dp)
        compose.onNodeWithText(Tab.HOME.label).assertIsDisplayed()
        compose.onNodeWithText(Tab.SETTINGS.label).assertIsDisplayed()
        val h = compose.onNodeWithTag(NOTICES_TAG).getBoundsInRoot().height
        assertTrue("notice $h tall", h <= (maxDp + 1).dp)
    }

    @Test fun theUnlinkedNoticeAtLargeFontKeepsOkAndTheTabBarOnScreen() {
        val model = controller(reset = false)
        assertTrue(model.unlinked.value)
        show(model)
        assertUsable(EverydayRunner.UNLINKED, 640 * 0.4f)
        compose.onNodeWithText("Today on this phone").assertIsDisplayed()
    }

    @Test fun bothPendingShowOneAtATimeTheOtherAfterOk() {
        val model = controller(reset = true)
        show(model)
        assertEquals("one notice at a time", 1, compose.onAllNodesWithText("OK").fetchSemanticsNodes().size)
        assertUsable(EverydayRunner.UNLINKED, 640 * 0.4f)
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        assertUsable(HISTORY_RESET, 640 * 0.4f)
    }

    @Config(qualifiers = "w640dp-h360dp")
    @Test fun inLandscapeOkAndALineOfTextStillShow() {
        val model = controller(reset = true)
        show(model)
        assertUsable(EverydayRunner.UNLINKED, 360 * 0.4f)
    }
}
