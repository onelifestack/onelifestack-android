package com.onelifestack.wellbeing.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #40 item 14: the 7T's screen dump after "Delete everything" had no "Keep it": it was there, but under "Delete it all",
 * past the bottom of the screen. The two answers now sit side by side, so the way out shows wherever the confirm does.
 * Item 17: the ask says it deletes every device's data on the account, not only this phone's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp")
class DeleteAskTest {
    @get:Rule val compose = createComposeRule()

    @Test fun keepItSitsBesideDeleteItAll() {
        var kept = 0
        var confirmed = 0
        compose.setContent { DeleteAsk(Everyday.DELETE_ASK, onConfirm = { confirmed++ }, onKeep = { kept++ }) }
        val keep = compose.onNodeWithText(Everyday.DELETE_KEEP).assertIsDisplayed()
        val delete = compose.onNodeWithText(Everyday.DELETE_CONFIRM).assertIsDisplayed()
        assertEquals("one row", delete.getBoundsInRoot().top, keep.getBoundsInRoot().top)
        keep.performClick()
        assertEquals(1, kept)
        assertEquals(0, confirmed)
    }

    @Test fun theAskSaysItDeletesEveryDevicesData() {
        assertTrue(Everyday.DELETE_ASK.contains("every device"))
    }
}
