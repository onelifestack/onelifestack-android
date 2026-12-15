package com.onelifestack.wellbeing.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** The main app's screens, without the account ones. Buttons are at least 48 dp tall; every screen scrolls. */
@Composable
fun AppScreens(model: AppController, screen: Screen) {
    // Screens the app may start on leave it on Back (Nav.Back.Exit); everything else is handled by Nav.
    BackHandler(enabled = Nav.back(screen) != Nav.Back.Exit) { model.back() }
    val reset by model.historyReset.collectAsStateWithLifecycle()
    val unlinked by model.unlinked.collectAsStateWithLifecycle()
    BoxWithConstraints {
        // at most [NOTICES_MAX] of the screen, but never so little that OK and a line of text can't show (landscape)
        val cap = maxOf(maxHeight * NOTICES_MAX, NOTICE_MIN).coerceAtMost(maxHeight)
        Column {
            // one notice at a time (the unlinked one first; the other shows after its OK): its text scrolls within
            // the cap, its OK stays in view
            if (unlinked || reset) Column(Modifier.heightIn(max = cap).testTag(NOTICES_TAG)) {
                if (unlinked) OneTimeNotice(com.onelifestack.wellbeing.sync.EverydayRunner.UNLINKED, model::dismissUnlinked)
                else OneTimeNotice(HISTORY_RESET, model::dismissHistoryReset)
            }
            Box(Modifier.weight(1f)) { WithTabBar(screen, model) { ScreenBody(model, screen) } }
        }
    }
}

/** The share of the screen's height a one-time notice may take (PR #31 review 2: large font). */
private const val NOTICES_MAX = 0.4f

/** A notice's floor: its padding (24), spacing (8), the 48 dp OK and one line of text at font scale 2.0 (48). */
private val NOTICE_MIN = 128.dp
internal const val NOTICES_TAG = "notices"

/**
 * Told once above every screen, until OK: after a lost Keystore key (the database could not be read, so it started
 * anew), or after this phone was unlinked from the account elsewhere (its everyday data erased). The text scrolls
 * within the height it is given; OK is outside the scroll, always reachable.
 */
@Composable
private fun OneTimeNotice(text: String, onOk: () -> Unit) =
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = androidx.compose.foundation.shape.RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text,
                Modifier.weight(1f, fill = false).heightIn(min = 24.dp).verticalScroll(rememberScrollState()),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            TextButton(onClick = onOk, modifier = Modifier.heightIn(min = 48.dp)) { Text("OK") }
        }
    }

internal val HISTORY_RESET get() =
    "Your history on this ${Device.word} was reset. This ${Device.word}'s secure key store lost the key that protected it, so the screen time and reminders kept here couldn't be read any more and were deleted."

@Composable
private fun ScreenBody(model: AppController, screen: Screen) {
    when (screen) {
        Screen.Loading -> Page { Busy() }
        is Screen.Home -> HomeScreen(model, screen)
        is Screen.Onboard -> OnboardScreen(model, screen)
        is Screen.Time -> TimeScreen(model, screen)
        is Screen.AppDetail -> AppDetailScreen(model, screen)
        is Screen.Reminders -> RemindersScreen(model, screen)
        is Screen.EditReminder -> EditReminderScreen(model, screen)
        is Screen.Settings -> SettingsScreen(model, screen)
    }
}

@Composable
internal fun BackButton(model: AppController) =
    TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) { Text("Back") }

// ---- pieces ----

@Composable
internal fun Page(content: @Composable ColumnScope.() -> Unit) = rememberScrollState().let { scroll -> Column(
    Modifier.fillMaxSize().imePadding().remoteScroll(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
) }

/** The progress indicator, named for TalkBack. */
@Composable
internal fun Busy() = CircularProgressIndicator(Modifier.semantics { contentDescription = "Working, please wait" })

@Composable internal fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall)

@Composable internal fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

/** Secondary text: body-medium in on-surface-variant (a card's supporting line). */
@Composable internal fun Support(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun Error(text: String) = Text(
    text,
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodyLarge,
)

@Composable
internal fun Primary(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().remoteRing().heightIn(min = 48.dp), enabled = enabled) { Text(text) }

@Composable
internal fun Secondary(text: String, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(text) }
