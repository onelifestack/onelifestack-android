package com.onelifestack.wellbeing.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Device pass finding 6: at font scale 2.0 on a 360 dp phone the bottom tab labels were cut ("Scree…"). Each label is
 * shown whole (at most two lines, shrunk if it must be: no ellipsis, nothing cut), and each tab stays at least 48 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabBarFontScaleTest {
    @get:Rule val compose = createComposeRule()

    private fun layout(label: String): TextLayoutResult {
        val node = compose.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
        val out = ArrayList<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
        return out.single()
    }

    @Test fun everyTabLabelIsShownWholeAtFontScaleTwo() {
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
                TabBar(Tab.HOME) {}
            }
        }
        for (t in Tab.entries) {
            compose.onNodeWithText(t.label, useUnmergedTree = true).assertIsDisplayed()
            val r = layout(t.label)
            assertFalse("${t.label} overflows", r.hasVisualOverflow)
            for (line in 0 until r.lineCount) assertFalse("${t.label} line $line ellipsized", r.isLineEllipsized(line))
            assertTrue("${t.label} on at most two lines", r.lineCount <= 2)
            assertEquals("${t.label} whole", t.label.length, r.getLineEnd(r.lineCount - 1))
        }
        val tabs = compose.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).fetchSemanticsNodes()
        assertEquals(Tab.entries.size, tabs.size)
        for (n in tabs) {
            with(compose.density) {
                assertTrue("tab at least 48 dp wide", n.boundsInRoot.width.toDp() >= 47.5.dp)
                assertTrue("tab at least 48 dp tall", n.boundsInRoot.height.toDp() >= 47.5.dp)
            }
        }
    }
}
