package com.onelifestack.wellbeing.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
    WithTabBar(screen, model) { ScreenBody(model, screen) }
}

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
