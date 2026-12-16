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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.onelifestack.wellbeing.insights.Insights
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

/**
 * Onboarding (the main app's rules): a plain reason before each permission, every step skippable. The design's layout:
 * three progress bars, an icon tile, "Step n of 3", the headline and body, then the big button and the small ones at
 * the bottom.
 */
@Composable
internal fun OnboardScreen(model: AppController, s: Screen.Onboard) {
    val n = when (s.step) {
        Onboarding.Step.USAGE -> 1
        Onboarding.Step.NOTIFICATIONS -> 2
        Onboarding.Step.STARTERS, Onboarding.Step.DONE -> 3
    }
    // what was picked before (Back from the next step), else the defaults
    var picked by rememberSaveable(s.picked) { mutableStateOf((s.picked ?: Starters.ALL.filter { it.on }.map { it.id }.toSet()).toList()) }
    if (s.step == Onboarding.Step.DONE) {
        Page { Busy() }
        return
    }
    Column(Modifier.fillMaxSize().imePadding().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 16.dp)) {
        if (!Device.tv) StepBars(n) // a TV has the one step
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (s.step) {
                Onboarding.Step.USAGE -> {
                    IconTile(OlsIcons.Hourglass, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, size = 64.dp, corner = 20.dp)
                    StepHead(n, "See your screen time")
                    Lead("My Digital Well Being counts how long you spend in each app on this ${Device.word}, so you can see your day.")
                    Lead("Android calls this Usage Access. It is asked for this app on its own: turning it on for another app doesn't turn it on here. What it counts is kept encrypted on this ${Device.word}.")
                    Lead(
                        if (Device.tv) "On the next screen (some TVs call it App usage data), find My Digital Well Being and turn it on. Then press Back."
                        else "On the next screen, find My Digital Well Being and turn on usage access. Then come back here.",
                    )
                    RestrictedSettingsHelp()
                    s.note?.let { Error(it) }
                }
                Onboarding.Step.NOTIFICATIONS -> {
                    IconTile(Icons.Rounded.Notifications, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, size = 64.dp, corner = 20.dp)
                    StepHead(n, "Reminders")
                    Lead("My Digital Well Being can remind you to drink water, take a break or rest your eyes. To show reminders it needs to send notifications.")
                    Lead("A reminder shows only the text you give it. It never shows your screen time.")
                }
                else -> {
                    StepHead(n, "Pick some reminders")
                    Lead("You can change them or switch them off later in Reminders. They follow this ${Device.word}'s time zone.")
                    Panel(Tone.OUTLINED, padding = 8.dp) {
                        Starters.ALL.forEach { r ->
                            val on = r.id in picked
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                    .toggleable(value = on, role = Role.Switch) { picked = if (it) picked + r.id else picked - r.id }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Tile(MaterialTheme.colorScheme.tertiaryContainer) { Text(r.icon, style = MaterialTheme.typography.titleMedium) }
                                Column(Modifier.weight(1f)) {
                                    Text(r.title, style = MaterialTheme.typography.bodyLarge)
                                    Support(describe(r))
                                }
                                Switch(checked = on, onCheckedChange = null)
                            }
                        }
                    }
                }
            }
            Support(s.foot)
        }
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (s.step) {
                Onboarding.Step.USAGE -> BigButton("Turn on Usage Access", onClick = model::openUsageAccess)
                Onboarding.Step.NOTIFICATIONS -> {
                    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.notificationsAnswered() }
                    BigButton("Allow notifications") {
                        // the step exists from Android 13 only (Onboarding.after); below, nothing to ask
                        if (android.os.Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else model.notificationsAnswered()
                    }
                }
                else -> BigButton("Start") { model.startersChosen(picked.toSet()) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                // every step after the first: back one step, with what was picked there
                val back = s.canGoBack && !s.busy
                if (back) BackButton(model) else Skip(model)
                if (s.step == Onboarding.Step.USAGE) TextButton(onClick = { model.usageCheck() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("I turned it on") }
                else if (back) Skip(model)
            }
        }
    }
}

@Composable
private fun StepBars(n: Int) = Row(
    Modifier.fillMaxWidth().semantics { contentDescription = "Step $n of 3" },
    horizontalArrangement = Arrangement.spacedBy(6.dp),
) {
    for (i in 1..3) {
        Box(
            Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp))
                .background(if (i <= n) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    }
}

@Composable
private fun StepHead(n: Int, headline: String) {
    if (!Device.tv) Text("Step $n of 3", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(headline, style = MaterialTheme.typography.headlineMedium)
}

@Composable
private fun Lead(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** The big filled pill at the bottom of a step (56 dp). */
@Composable
private fun BigButton(text: String, onClick: () -> Unit) =
    Button(onClick, Modifier.fillMaxWidth().remoteRing().heightIn(min = 56.dp)) { Text(text, style = MaterialTheme.typography.titleMedium) }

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

/**
 * The handover card (p2b Task 4, review #2). Before the yes: bring OneLifeStack's screen time and reminders over; when
 * OneLifeStack syncs this phone and this app doesn't, it says so and offers sync here, switched on, with what sync
 * keeps on the server. After it, with sync off: the gap said plainly, and a way to turn sync on.
 */
@Composable
private fun HandoverCard(model: AppController, s: Screen.Home, offer: HandoverOffer) = Panel(if (offer == HandoverOffer.SyncGap) Tone.TERTIARY else Tone.PRIMARY) {
    when (offer) {
        is HandoverOffer.Ask -> {
            CardTitle("Bring your screen time over from OneLifeStack")
            Body("Your screen time history and reminders move here. OneLifeStack then stops counting time and showing reminders on this ${Device.word}.")
            if (offer.askSync) {
                Body(AppController.HANDOVER_SYNC_NOTICE)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        // a consent switch: its state is read out (toggleable), not only "double tap to activate"
                        .toggleable(value = s.handoverSync, role = Role.Switch, onValueChange = model::handoverSyncSwitch),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Sync with your account", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = s.handoverSync, onCheckedChange = null)
                }
                Body(if (s.handoverSync) Everyday.PRIVACY else AppController.SYNC_GAP)
            }
            s.handoverNote?.let { Error(it) }
            if (s.handoverBusy) Busy() else Primary("Bring them over", onClick = model::handoverYes)
        }
        is HandoverOffer.Pending -> {
            CardTitle("Bringing your screen time over")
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
            CardTitle("Your screen time isn't reaching your account")
            AppController.syncOfferText(offer, s.handoverSignedOut).forEach { Body(it) }
            s.handoverNote?.let { Error(it) }
            SyncOffer(model, s)
        }
    }
}

@Composable
private fun CardTitle(text: String) = Text(text, style = MaterialTheme.typography.titleLarge)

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

/**
 * Home (the design's Home and HomeNew boards): the date and greeting, then the day's card, the next reminder and the
 * most used apps; or, with Usage Access off, "See where your day goes" with its three steps.
 */
@Composable
internal fun HomeScreen(model: AppController, s: Screen.Home) = Page {
    val sum = s.summary
    // the summary's date and greeting head the page; without it (not read) this phone's own day is the heading
    if (sum != null) Header(sum) else Title("Today on this ${Device.word}")
    s.handover?.let { HandoverCard(model, s, it) }
    sum?.stale?.forEach { Panel(Tone.TERTIARY) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
    TwoPane({
        if (s.usageOff) NewUserCard(model)
        else if (sum != null) {
            DayCard(model, sum, s.usageOff, s.today)
        }
        if (!Device.tv) sum?.let { NextCard(model, it) }
    }, {
        val t = s.today
        // one device: this phone's list is the "Most used today" list; with more, that list is every device's and this
        // phone's own comes under it
        val multi = sum != null && sum.split.size > 1
        if (sum != null && multi && !sum.noUsage && sum.top.isNotEmpty()) {
            Panel(Tone.LOW) {
                Text("Most used today", style = MaterialTheme.typography.titleSmall)
                val max = sum.top.maxOf { it.minutes }.coerceAtLeast(1.0)
                sum.top.forEach { r ->
                    androidx.compose.runtime.key(r.appId) {
                        UsageRow(r.name, Insights.fmtMinutes(r.minutes), (r.minutes / max).toFloat(), lead = { AppTile(r.appId, r.name) })
                    }
                }
            }
        }
        if (s.usageOff) {
            // the access went off after some time was counted: what there is, said as such
            if (t != null && t.apps.isNotEmpty()) PhoneToday(t, "Today on this ${Device.word}", showTotal = true, usageOff = true)
        } else when {
            // nothing counted with access off: missing, no number
            t == null -> if (!s.readFailed) Busy()
            else -> {
                val own = multi || sum == null
                PhoneToday(t, if (own) "Today on this ${Device.word}" else "Most used today", showTotal = own, usageOff = false)
            }
        }
    })
    // nothing is lost: the next read (opening the app, or the 15-minute job) catches up from where the last stopped
    if (s.readFailed) Error("Screen time couldn't be read just now. It tries again when you next open the app.")
    Support("This ${Device.word}'s time is counted when you open the app and about every 15 minutes." +
        if (Device.tv) "" else " Some ${Device.word}s (OxygenOS, HyperOS and others) may delay that update to save battery; it catches up from the last few days the ${Device.word} keeps when the app next runs.")
}

@Composable
private fun Header(s: HomeSummary) {
    Text(s.dateLine, Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(s.greeting, Modifier.padding(start = 4.dp, bottom = 4.dp), style = MaterialTheme.typography.headlineMedium)
}

/** "See where your day goes": Usage Access is off (never turned on, or turned off). */
@Composable
private fun NewUserCard(model: AppController) {
    Panel(Tone.PRIMARY) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("See where your day goes", style = MaterialTheme.typography.headlineSmall)
                Text("Screen time is off: Usage Access isn't on for My Digital Well Being, so time on this ${Device.word} isn't being counted. Missing time is shown as missing, not as zero.", style = MaterialTheme.typography.bodyMedium)
            }
            Ring(Modifier.size(84.dp))
        }
        Button(model::openUsageAccess, Modifier.remoteRing().heightIn(min = 48.dp)) { Text("Turn on Usage Access") }
    }
    RestrictedSettingsHelp()
    Panel(Tone.OUTLINED, padding = 8.dp) {
        Text(if (Device.tv) "Two steps" else "Three steps", Modifier.padding(start = 8.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall)
        StepRow(1, "Install the app", "Done", done = true)
        StepRow(2, "Turn on Usage Access", "So it can count app time", onClick = model::openUsageAccess)
        if (!Device.tv) StepRow(3, "Pick a reminder", "Water, breaks, walks, eyes", onClick = { model.goTab(Tab.REMINDERS) })
    }
    Panel(Tone.LOW) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(
                "Everything stays encrypted on this ${Device.word}." +
                    if (model.signInAvailable || Device.tv) "" else " Signing in to see it on your other screens comes with the Google Play version.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun StepRow(n: Int, title: String, support: String, done: Boolean = false, onClick: (() -> Unit)? = null) = ListRow(
    title, support = support, onClick = onClick,
    lead = {
        Tile(if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest) {
            if (done) Icon(Icons.Rounded.Check, contentDescription = "Done", tint = MaterialTheme.colorScheme.onPrimary)
            else Text("$n", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },
    trailing = if (onClick != null) {
        { Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    } else null,
)

/** The ring beside the headline: a decorative donut in the scheme's colours. */
@Composable
private fun Ring(modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val track = c.surfaceContainerHighest
    val a = c.primary
    val b = c.tertiary
    Canvas(modifier) {
        val w = 12.dp.toPx()
        val inset = w / 2
        val sz = Size(size.width - w, size.height - w)
        val tl = Offset(inset, inset)
        drawArc(track, 0f, 360f, false, tl, sz, style = Stroke(w))
        drawArc(a, -90f, 230f, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
        drawArc(b, 150f, 70f, false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
    }
}

/** The day's card: today's total, how it compares, the last 7 days. */
@Composable
private fun DayCard(model: AppController, s: HomeSummary, usageOff: Boolean, phone: com.onelifestack.wellbeing.usage.Today?) {
    val c = MaterialTheme.colorScheme
    Panel(Tone.PRIMARY) {
        Text("Screen time today", style = MaterialTheme.typography.titleSmall)
        // the synced hours lag this phone's own count: with nothing synced yet, this phone's count is the day's
        val phoneMin = phone?.totalSeconds?.let { it / 60.0 }?.takeIf { s.noUsage && it >= 1 }
        if (s.noUsage && phoneMin == null) {
            Text(HomeModel.noUsageText(usageOff), style = MaterialTheme.typography.bodyLarge)
        } else {
            Text(Insights.fmtMinutes(phoneMin ?: s.total), style = MaterialTheme.typography.displaySmall)
            s.vsUsual?.let { v ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val icon = when {
                        v.contains("less") -> OlsIcons.TrendDown
                        v.contains("more") -> OlsIcons.TrendUp
                        else -> null
                    }
                    icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    Text(v, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val order = s.colorOrder // each device's colour as on Screen time
            if (s.split.size > 1) s.split.forEach { d ->
                Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(deviceColor(order.indexOf(d.id)), CircleShape))
                    Text("  ${d.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Insights.fmtMinutes(d.minutes), style = MaterialTheme.typography.bodyLarge)
                }
            }
            val facts = listOfNotNull(s.pickups?.let { TimeText.pickups(it) }, if (s.longest >= 1) "longest stretch ${Insights.fmtMinutes(s.longest)}" else null)
            if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            if (s.last7.size > 1) {
                MiniColumns(s.last7, soft = c.primary.copy(alpha = 0.26f), strong = c.primary, modifier = Modifier.padding(top = 8.dp), description = "The last 7 days, today last")
            }
        }
        TextButton(
            onClick = { model.goTab(Tab.TIME) },
            modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = c.onPrimaryContainer),
        ) { Text("See the whole day", fontWeight = FontWeight.SemiBold) }
    }
}

/** The next reminder, with today's Done counts. */
@Composable
private fun NextCard(model: AppController, s: HomeSummary) = Panel(Tone.LOW) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        IconTile(Icons.Rounded.Notifications, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
        Text(s.next, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
    if (s.done.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            s.done.forEach { (label, n) -> Badge("×$n $label") }
        }
    }
    TextButton(onClick = { model.goTab(Tab.REMINDERS) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Your reminders", fontWeight = FontWeight.SemiBold) }
}

/** This phone's own count today: the total and the apps, app by app. */
@Composable
private fun PhoneToday(t: com.onelifestack.wellbeing.usage.Today, title: String, showTotal: Boolean, usageOff: Boolean) = Panel(Tone.LOW) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    if (showTotal) {
        Text(TimeText.duration(t.totalSeconds), style = MaterialTheme.typography.headlineSmall)
    }
    if (usageOff) Support("Counted until Usage Access went off; the time since is missing.")
    val facts = listOfNotNull(
        t.pickups?.let { TimeText.pickups(it.toLong()) },
        if (t.longestStretchMs > 0) "longest stretch ${TimeText.duration(t.longestStretchMs / 1000)}" else null,
    )
    if (facts.isNotEmpty() && showTotal) Support(facts.joinToString(" · "))
    if (t.apps.isEmpty()) Support(if (usageOff) "Nothing counted today yet." else "No app time today yet.")
    val max = t.apps.maxOfOrNull { it.seconds }?.coerceAtLeast(1L) ?: 1L
    // keyed by app: a re-sorted list must not leave a row with another app's icon
    t.apps.forEach { a ->
        androidx.compose.runtime.key(a.appId) {
            UsageRow(a.name, TimeText.duration(a.seconds), a.seconds.toFloat() / max, lead = { AppTile(a.appId, a.name) })
        }
    }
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
    Panel(Tone.LOW) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("If Android says this setting is restricted", style = MaterialTheme.typography.titleSmall)
                Text("Open Settings, then Apps, then My Digital Well Being. Tap the three dots at the top, choose \"Allow restricted settings\" and confirm. Then turn on Usage Access again.", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

private val STORES = setOf("com.android.vending", "com.google.android.feedback")

private fun installer(context: android.content.Context): String? = try {
    if (android.os.Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    else @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(context.packageName)
} catch (e: Exception) {
    null
}
