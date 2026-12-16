package com.onelifestack.wellbeing.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * What a TV needs around the screens: room at the edges (some TVs cut them off), and what the remote is on showing
 * from across the room. Anywhere else, just [content].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnTv(content: @Composable () -> Unit) {
    if (!Device.tv) {
        content()
        return
    }
    val focus = RippleConfiguration(
        color = MaterialTheme.colorScheme.onSurface,
        rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.2f, hoveredAlpha = 0.08f, pressedAlpha = 0.4f),
    )
    CompositionLocalProvider(LocalRippleConfiguration provides focus) {
        Box(Modifier.padding(horizontal = 36.dp, vertical = 24.dp)) { content() }
    }
}

/** Into a group with the remote: to [to], not to whatever is nearest. */
internal fun Modifier.remoteEnters(to: FocusRequester): Modifier =
    if (!Device.tv) this else focusProperties { onEnter = { to.requestFocus() } }.focusGroup()

/** A question that replaced what the remote was on: the remote goes to its safe answer. */
@Composable
internal fun RemoteStartsAt(to: FocusRequester) {
    if (Device.tv) LaunchedEffect(Unit) { to.requestFocus() }
}

/** A filled button under the remote: a ring around it, since a tint alone reads as "off" on a strong colour. */
internal fun Modifier.remoteRing(): Modifier = if (!Device.tv) this else composed {
    var on by remember { mutableStateOf(false) }
    val ring = MaterialTheme.colorScheme.onSurface
    onFocusChanged { on = it.isFocused }
        .then(if (on) Modifier.border(3.dp, ring, CircleShape).padding(5.dp) else Modifier)
}

/**
 * The remote's Up and Down in a page: to the next thing that can be pressed, else the page scrolls, so text under the
 * last button can be read. Left and Right still leave the page (to the tabs).
 */
internal fun Modifier.remoteScroll(scroll: ScrollState): Modifier = if (!Device.tv) this else composed {
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 200.dp.toPx() }
    onKeyEvent { e ->
        val down = when (e.key) {
            Key.DirectionDown -> true
            Key.DirectionUp -> false
            else -> return@onKeyEvent false
        }
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        if (!focus.moveFocus(if (down) FocusDirection.Down else FocusDirection.Up)) scope.launch { scroll.animateScrollBy(if (down) step else -step) }
        true
    }.focusProperties {
        onExit = { if (requestedFocusDirection == FocusDirection.Down || requestedFocusDirection == FocusDirection.Up) cancelFocusChange() }
    }.focusGroup()
}
