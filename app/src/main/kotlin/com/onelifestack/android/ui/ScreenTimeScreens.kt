package com.onelifestack.android.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import com.onelifestack.android.usage.ScreenTimeService
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.Starters

/** Onboarding (spec 5.7), functional first: a plain reason before each permission, every step but the name skippable. */
@Composable
internal fun OnboardScreen(model: AppController, s: Screen.Onboard) = Page {
    val context = LocalContext.current
    when (s.step) {
        Onboarding.Step.NAME -> {
            var name by rememberSaveable(s.name) { mutableStateOf(s.name) }
            Title("Name this device")
            Body("Your other devices will show this phone by this name.")
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(Onboarding.MAX_NAME) },
                label = { Text("Device name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
            s.note?.let { Error(it) }
            if (s.busy) Busy() else Primary("Continue") { model.onboardName(name) }
        }
        Onboarding.Step.USAGE -> {
            Title("See your screen time")
            Body("OneLifeStack counts how long you spend in each app on this phone, so you can see your day.")
            Body("Android calls this Usage Access. What it counts is kept encrypted on this phone. With sync on, it goes to your other devices end-to-end encrypted: the server passes it on but can't read it.")
            Body("On the next screen, find OneLifeStack and turn on usage access. Then come back here.")
            s.note?.let { Error(it) }
            Primary("Open settings") { openUsageAccess(context) }
            Secondary("I turned it on", onClick = { model.usageCheck() })
            Skip(model)
        }
        Onboarding.Step.NOTIFICATIONS -> {
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.notificationsAnswered() }
            Title("Reminders")
            Body("OneLifeStack can remind you to drink water, take a break or rest your eyes. To show reminders it needs to send notifications.")
            Body("A reminder shows only the text you give it. It never shows your screen time.")
            Body("With sync on, a reminder shows on the device you're using; when you're on none, clock reminders come to this phone.")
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
        Onboarding.Step.SYNC -> {
            Title("Sync your devices")
            Body("With sync on, this phone shares its screen time and reminders with your other devices, end-to-end encrypted. It syncs when you open the app and about every 15 minutes, or later on some phones.")
            Body("With sync off, everything stays on this phone, and each device will remind you on its own.")
            Primary("Turn sync on") { model.syncChosen(true) }
            Secondary("Keep sync off", onClick = { model.syncChosen(false) })
            Secondary("Turn sync on and add your other devices", onClick = { model.syncChosen(on = true, addDevices = true) })
            Skip(model)
        }
        Onboarding.Step.DONE -> Busy()
    }
    // every step after the first: back one step, with what was entered there
    if (s.canGoBack && !s.busy && s.step != Onboarding.Step.DONE) BackButton(model)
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

/** Home once My Digital Well Being took over: where screen time and reminders are now, and a way there. */
@Composable
private fun MovedToWellbeing(context: android.content.Context, syncGap: Boolean) {
    Title("Screen time has moved to My Digital Well Being")
    Body("Your screen time and reminders are in My Digital Well Being now. OneLifeStack no longer counts time or shows reminders on this phone.")
    if (syncGap) Body(SYNC_GAP)
    Primary("Open My Digital Well Being") { openWellbeing(context) }
}

/** Review #2: said plainly while My Digital Well Being's sync is off. */
internal const val SYNC_GAP =
    "Sync is off in My Digital Well Being, so this phone's screen time no longer reaches your account. Turn sync on in My Digital Well Being to send it again."

/** Opens My Digital Well Being; if it can't be opened, its store page (Get it). */
internal fun openWellbeing(context: android.content.Context) {
    val pkg = com.onelifestack.core.handover.Handover.WELLBEING_PACKAGE
    val launch = context.packageManager.getLaunchIntentForPackage(pkg)
    try {
        context.startActivity(launch ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg")))
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
        } catch (e2: ActivityNotFoundException) {
            // no store and no browser: nothing to open
        }
    }
}

/** Home: today's minutes on this phone (a plain list for now; the charts come in phase 5). */
@Composable
internal fun HomeScreen(model: AppController, s: Screen.Home) = Page {
    val context = LocalContext.current
    s.note?.let { Error(it) }
    if (s.handedOver) {
        MovedToWellbeing(context, s.syncGap)
        Body("Signed in as ${s.email}.")
        return@Page
    }
    s.summary?.let { HomeSummaryView(model, it) }
    Title("Today on this phone")
    if (s.usageOff) {
        Error("Screen time is off: Usage Access isn't on for OneLifeStack, so time on this phone isn't being counted. Missing time is shown as missing, not as zero.")
        Primary("Turn on Usage Access") { openUsageAccess(context) }
    }
    val t = s.today
    // nothing is lost: the next read (opening the app, or the 15-minute job) catches up from where the last stopped
    if (s.readFailed) Error("Screen time couldn't be read just now. It tries again when you next open the app.")
    when {
        t == null -> when {
            s.readFailed -> Unit
            s.notCountedYet -> Body("Counting starts once this phone has finished joining your account.")
            !s.usageOff -> Busy()
            else -> Unit // nothing counted: missing, so no number at all
        }
        else -> {
            Text(TimeText.duration(t.totalSeconds), style = MaterialTheme.typography.displaySmall)
            if (s.usageOff) Body("Counted until Usage Access went off; the time since is missing.")
            val facts = listOfNotNull(
                t.pickups?.let { "$it pickups" },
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
    Body("Signed in as ${s.email}.")
}
