package com.onelifestack.wellbeing.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Device pass finding 3: Settings' Sync row (and the other switch and check rows) says its state to TalkBack: the row
 * is one toggleable node with its role, so "on"/"off" is read out, not only "double tap to activate".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwitchRowSemanticsTest {
    @get:Rule val compose = createComposeRule()

    private fun role(r: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, r)
    private fun state(s: ToggleableState) = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, s)

    @Test fun theSwitchRowSaysOnAndOff() {
        var on by mutableStateOf(false)
        compose.setContent { SwitchRow("Sync", on) { on = it } }
        val row = compose.onNodeWithText("Sync", useUnmergedTree = false)
        row.assert(role(Role.Switch)).assert(state(ToggleableState.Off))
        row.performClick()
        compose.waitForIdle()
        row.assert(state(ToggleableState.On))
    }

    @Test fun theCheckRowSaysCheckedToo() {
        var on by mutableStateOf(true)
        compose.setContent { CheckRow("Pickups", on) { on = it } }
        val row = compose.onNodeWithText("Pickups")
        row.assert(role(Role.Checkbox)).assert(state(ToggleableState.On))
        row.performClick()
        compose.waitForIdle()
        row.assert(state(ToggleableState.Off))
    }
}
