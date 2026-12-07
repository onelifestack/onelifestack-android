package com.onelifestack.wellbeing.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.unit.dp

/** The main app's screens, without the account ones. Buttons are at least 48 dp tall; every screen scrolls. */
@Composable
fun AppScreens(model: AppController, screen: Screen) {
    // Screens the app may start on leave it on Back (Nav.Back.Exit); everything else is handled by Nav.
    BackHandler(enabled = Nav.back(screen) != Nav.Back.Exit) { model.back() }
    val reset by model.historyReset.collectAsStateWithLifecycle()
    val unlinked by model.unlinked.collectAsStateWithLifecycle()
    Column {
        if (reset) OneTimeNotice(HISTORY_RESET, model::dismissHistoryReset)
        if (unlinked) OneTimeNotice(com.onelifestack.wellbeing.sync.EverydayRunner.UNLINKED, model::dismissUnlinked)
        Box(Modifier.weight(1f)) { WithTabBar(screen, model) { ScreenBody(model, screen) } }
    }
}

/**
 * Told once above every screen, until OK: after a lost Keystore key (the database could not be read, so it started
 * anew), or after this phone was unlinked from the account elsewhere (its everyday data erased).
 */
@Composable
private fun OneTimeNotice(text: String, onOk: () -> Unit) = Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
        TextButton(onClick = onOk, modifier = Modifier.heightIn(min = 48.dp)) { Text("OK") }
    }
}

internal const val HISTORY_RESET =
    "Your history on this phone was reset. This phone's secure key store lost the key that protected it, so the screen time and reminders kept here couldn't be read any more and were deleted."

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
internal fun Page(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    content = content,
)

/** The progress indicator, named for TalkBack. */
@Composable
internal fun Busy() = CircularProgressIndicator(Modifier.semantics { contentDescription = "Working, please wait" })

@Composable internal fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall)

@Composable internal fun Body(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge)

@Composable
internal fun Error(text: String) = Text(
    text,
    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodyLarge,
)

@Composable
internal fun Primary(text: String, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled) { Text(text) }

@Composable
internal fun Secondary(text: String, onClick: () -> Unit) =
    OutlinedButton(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(text) }
