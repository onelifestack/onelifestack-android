package com.onelifestack.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Device run finding: the reminder form's day buttons and its "Which devices may show it" checks said no checked
 * state to TalkBack. Each is now one toggleable node with the checkbox role, so "checked"/"not checked" is read out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderFormSemanticsTest {
    @get:Rule val compose = createComposeRule()

    private fun role(r: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, r)
    private fun state(s: ToggleableState) = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, s)

    @Test fun aDayButtonSaysCheckedOrNot() {
        var on by mutableStateOf(true)
        compose.setContent { DayToggle("Monday", on) { on = it } }
        val day = compose.onNodeWithContentDescription("Monday")
        day.assert(role(Role.Checkbox)).assert(state(ToggleableState.On))
        day.performClick()
        compose.waitForIdle()
        day.assert(state(ToggleableState.Off))
    }

    @Test fun aDeviceCheckRowSaysCheckedOrNot() {
        var on by mutableStateOf(false)
        compose.setContent { CheckRow("Pixel 7", on) { on = it } }
        val row = compose.onNodeWithText("Pixel 7")
        row.assert(role(Role.Checkbox)).assert(state(ToggleableState.Off))
        row.performClick()
        compose.waitForIdle()
        row.assert(state(ToggleableState.On))
    }
}
