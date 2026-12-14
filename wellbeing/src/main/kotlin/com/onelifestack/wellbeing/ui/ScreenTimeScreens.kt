package com.onelifestack.wellbeing.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.onelifestack.wellbeing.handover.HandoverOffer
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Onboarding (the main app's rules): a plain reason before each permission, every step skippable. */
@Composable
internal fun OnboardScreen(model: AppController, s: Screen.Onboard) = Page {
    when (s.step) {
        Onboarding.Step.USAGE -> {
            Title("See your screen time")
            Body("My Digital Well Being counts how long you spend in each app on this phone, so you can see your day.")
            Body("Android calls this Usage Access. It is asked for this app on its own: turning it on for another app doesn't turn it on here. What it counts is kept encrypted on this phone.")
            Body("On the next screen, find My Digital Well Being and turn on usage access. Then come back here.")
            RestrictedSettingsHelp()
            s.note?.let { Error(it) }
            Primary("Open settings", onClick = model::openUsageAccess)
            Secondary("I turned it on", onClick = { model.usageCheck() })
            Skip(model)
        }
        Onboarding.Step.NOTIFICATIONS -> {
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.notificationsAnswered() }
            Title("Reminders")
            Body("My Digital Well Being can remind you to drink water, take a break or rest your eyes. To show reminders it needs to send notifications.")
            Body("A reminder shows only the text you give it. It never shows your screen time.")
            Primary("Allow notifications") {
                // the step exists from Android 13 only (Onboarding.after); below, nothing to ask
                if (android.os.Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else model.notificationsAnswered()
            }
            Skip(model)
        }
        Onboarding.Step.STARTERS -> {
            // what was picked before (Back from the next step), else the defaults
            var picked by rememberSaveable(s.picked) { mutableStateOf((s.picked ?: Starters.ALL.filter { it.on }.map { it.id }.toSet()).toList()) }
            Title("Pick some reminders")
            Body("You can change them or switch them off later in Reminders. They follow this phone's time zone.")
            Starters.ALL.forEach { r ->
                val on = r.id in picked
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(value = on, role = Role.Checkbox) { picked = if (it) picked + r.id else picked - r.id },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text("${r.icon} ${r.title}", style = MaterialTheme.typography.titleMedium)
                        Text(describe(r), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Primary("Save these") { model.startersChosen(picked.toSet()) }
            Skip(model)
        }
        Onboarding.Step.DONE -> Busy()
    }
    // every step after the first: back one step, with what was picked there
    if (s.canGoBack && !s.busy && s.step != Onboarding.Step.DONE) BackButton(model)
    Text(s.foot, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Skip(model: AppController) =
    TextButton(onClick = model::skipStep, modifier = Modifier.heightIn(min = 48.dp)) { Text("Skip for now") }

/** "Every 60 min, 09:00–19:00" / "After 50 min of screen use" / "At 15:00 on weekdays". */
internal fun describe(r: Reminder): String {
    val window = if (r.from == r.until) "" else ", ${r.from}–${r.until}"
    val days = when {
        r.days.all { it } -> ""
        r.days == List(7) { it < 5 } -> " on weekdays"
        else -> " on some days"
    }
    return when (val t = r.trigger) {
        is Reminder.Trigger.Clock ->
            (if (t.every != null) "Every ${t.every} min" else "At ${t.at.joinToString(", ")}") + window + days
        is Reminder.Trigger.Screen -> "After ${t.after} min of screen use" + window + days
    } + if (r.on) "" else " (off to start with)"
}

/** Usage Access in system settings: this app's own page where the phone has one, else the list. */
internal fun openUsageAccess(context: Context) {
    val pkg = Uri.fromParts("package", context.packageName, null)
    try {
        context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, pkg))
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        } catch (e2: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}

/** Home: the day's summary, then today's minutes on this phone, app by app. */
/**
 * The handover card (p2b Task 4, review #2). Before the yes: bring OneLifeStack's screen time and reminders over; when
 * OneLifeStack syncs this phone and this app doesn't, it says so and offers sync here, switched on, with what sync
 * keeps on the server. After it, with sync off: the gap said plainly, and a way to turn sync on.
 */
@Composable
private fun HandoverCard(model: AppController, s: Screen.Home, offer: HandoverOffer) {
    when (offer) {
        is HandoverOffer.Ask -> {
            Title("Bring your screen time over from OneLifeStack")
            Body("Your screen time history and reminders move here. OneLifeStack then stops counting time and showing reminders on this phone.")
            if (offer.askSync) {
                Body(AppController.HANDOVER_SYNC_NOTICE)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        // a consent switch: its state is read out (toggleable), not only "double tap to activate"
                        .toggleable(value = s.handoverSync, role = Role.Switch, onValueChange = model::handoverSyncSwitch),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Sync with your account", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    androidx.compose.material3.Switch(checked = s.handoverSync, onCheckedChange = null)
                }
                Body(if (s.handoverSync) Everyday.PRIVACY else AppController.SYNC_GAP)
            }
            s.handoverNote?.let { Error(it) }
            if (s.handoverBusy) Busy() else Primary("Bring them over", onClick = model::handoverYes)
        }
        is HandoverOffer.Pending -> {
            Title("Bringing your screen time over")
            Body(if (offer.waitingForAccess) AppController.HANDOVER_WAITING else AppController.HANDOVER_UNDER_WAY)
            if (offer.syncOffAhead) {
                AppController.syncOfferText(offer, s.handoverSignedOut).forEach { Body(it) }
                s.handoverNote?.let { Error(it) }
                SyncOffer(model, s)
            } else {
                s.handoverNote?.let { Error(it) }
            }
        }
        HandoverOffer.SyncGap -> {
            Title("Your screen time isn't reaching your account")
            AppController.syncOfferText(offer, s.handoverSignedOut).forEach { Body(it) }
            s.handoverNote?.let { Error(it) }
            SyncOffer(model, s)
        }
    }
}

/** The card's way to sync: "Turn sync on", or, signed out (after an unlink), Sign in first (device pass finding 5). */
@Composable
private fun SyncOffer(model: AppController, s: Screen.Home) = when {
    s.handoverBusy -> Busy()
    s.handoverSignedOut -> {
        Body(AppController.HANDOVER_SIGN_IN)
        Primary("Sign in", onClick = model::handoverSignIn)
    }
    else -> Primary("Turn sync on", onClick = model::handoverTurnOnSync)
}

@Composable
internal fun HomeScreen(model: AppController, s: Screen.Home) = Page {
    val context = LocalContext.current
    s.handover?.let { HandoverCard(model, s, it) }
    s.summary?.let { HomeSummaryView(model, it, s.usageOff) }
    Title("Today on this phone")
    if (s.usageOff) {
        Error("Screen time is off: Usage Access isn't on for My Digital Well Being, so time on this phone isn't being counted. Missing time is shown as missing, not as zero.")
        Primary("Turn on Usage Access", onClick = model::openUsageAccess)
        RestrictedSettingsHelp()
    }
    val t = s.today
    // nothing is lost: the next read (opening the app, or the 15-minute job) catches up from where the last stopped
    if (s.readFailed) Error("Screen time couldn't be read just now. It tries again when you next open the app.")
    when {
        t == null -> if (!s.readFailed && !s.usageOff) Busy() // nothing counted with access off: missing, no number
        else -> {
            Text(TimeText.duration(t.totalSeconds), style = MaterialTheme.typography.displaySmall)
            if (s.usageOff) Body("Counted until Usage Access went off; the time since is missing.")
            val facts = listOfNotNull(
                t.pickups?.let { TimeText.pickups(it.toLong()) },
                if (t.longestStretchMs > 0) "longest stretch ${TimeText.duration(t.longestStretchMs / 1000)}" else null,
            )
            if (facts.isNotEmpty()) Body(facts.joinToString(" · "))
            if (t.apps.isEmpty()) Body(if (s.usageOff) "Nothing counted today yet." else "No app time today yet.")
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // keyed by app: a re-sorted list must not leave a row with another app's icon
                t.apps.forEach { a -> androidx.compose.runtime.key(a.appId) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val px = with(LocalDensity.current) { 32.dp.roundToPx() }
                        // PackageManager and drawing the icon are slow: off the main thread
                        val icon by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, a.appId) {
                            value = withContext(Dispatchers.IO) { ScreenTimeService.get(context).appInfo.icon(a.appId, px)?.asImageBitmap() }
                        }
                        icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(32.dp)) }
                        Column(Modifier.weight(1f)) {
                            Text(a.name, style = MaterialTheme.typography.titleMedium)
                            Text(a.category, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(TimeText.duration(a.seconds), style = MaterialTheme.typography.bodyLarge)
                    }
                } }
            }
        }
    }
    Body("This phone's time is counted when you open the app and about every 15 minutes. Some phones (OxygenOS, HyperOS and others) may delay that update to save battery; it catches up from the last few days the phone keeps when the app next runs.")
}

/**
 * Installed from a downloaded APK (not a store), Android 13+ blocks Usage Access as a "restricted setting" until the
 * person allows it in App info. Shown only for such installs, so a Play install never sees it.
 */
@Composable
internal fun RestrictedSettingsHelp() {
    val context = LocalContext.current
    val sideloaded = remember { android.os.Build.VERSION.SDK_INT >= 33 && installer(context) !in STORES }
    if (!sideloaded) return
    Body("If Android says this setting is restricted: open Settings, then Apps, then My Digital Well Being. Tap the three dots at the top, choose \"Allow restricted settings\" and confirm. Then turn on Usage Access again.")
}

private val STORES = setOf("com.android.vending", "com.google.android.feedback")

private fun installer(context: android.content.Context): String? = try {
    if (android.os.Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    else @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(context.packageName)
} catch (e: Exception) {
    null
}
