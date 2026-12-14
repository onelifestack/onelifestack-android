package com.onelifestack.android.ui

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.onelifestack.android.BuildConfig
import com.onelifestack.core.contract.RecoveryFile
import com.onelifestack.android.insights.Bar
import com.onelifestack.android.insights.DeviceState
import com.onelifestack.android.insights.Insights
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.reminders.ReminderNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDate

// ---- shared pieces ----

/** The bottom bar of a signed-in phone. Text glyphs as icons: no icon library (no new dependency). */
@Composable
internal fun TabBar(current: Tab, onPick: (Tab) -> Unit, handedOver: Boolean = false) = NavigationBar {
    for (t in Tab.shown(handedOver)) {
        NavigationBarItem(
            selected = t == current,
            onClick = { onPick(t) },
            icon = { Text(glyph(t), style = MaterialTheme.typography.titleMedium) },
            label = { Text(t.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium) },
        )
    }
}

private fun glyph(t: Tab) = when (t) {
    Tab.HOME -> "⌂"
    Tab.TIME -> "◔"
    Tab.REMINDERS -> "♡"
    Tab.DEVICES -> "▭"
    Tab.SETTINGS -> "⚙"
}

/** A device's colour on the charts: the same one everywhere on a screen, by its place in the account's list. */
@Composable
private fun deviceColor(index: Int): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val light = listOf(Color(0xFF2E7D5B), Color(0xFF3B6FB6), Color(0xFFC2185B), Color(0xFFB26A00), Color(0xFF6A4FB3))
    val night = listOf(Color(0xFF7FD4A8), Color(0xFF8DB7F2), Color(0xFFF48FB1), Color(0xFFFFC66E), Color(0xFFB9A3F2))
    return (if (dark) night else light)[Math.floorMod(index, 5)]
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Card(
    Modifier.fillMaxWidth(),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun Note(text: String) = Text(
    text,
    Modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(8.dp))
        .padding(12.dp),
    color = MaterialTheme.colorScheme.onSecondaryContainer,
    style = MaterialTheme.typography.bodyMedium,
)

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Link(text: String, onClick: () -> Unit) =
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(text, fontWeight = FontWeight.SemiBold) }

@Composable
private fun Choice(text: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).semantics { stateDescription = "Selected" }) { Text(text) }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(text) }
    }
}

@Composable
private fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Switch(checked = on, onCheckedChange = null)
}

/** One day of the reminder form: a round button that is a checkbox for TalkBack (named after the whole day). */
@Composable
internal fun DayToggle(day: String, on: Boolean, onChange: (Boolean) -> Unit) = Box(
    Modifier.size(48.dp)
        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
        // toggleable: TalkBack reads "checked"/"not checked", not only "double tap to activate"
        .toggleable(value = on, role = Role.Checkbox, onValueChange = onChange)
        .semantics { contentDescription = day },
    contentAlignment = Alignment.Center,
) { Text(day.take(1), color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold) }

@Composable
internal fun CheckRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, role = Role.Checkbox, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(checked = on, onCheckedChange = null)
    Text(text, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
}

/**
 * Stacked bars, one colour per device; what a missing or paused device would likely have added is hatched (never
 * counted as zero). [order] gives each device its colour. Read out as text for TalkBack.
 */
@Composable
private fun BarChart(bars: List<Bar>, order: List<String>) {
    val max = bars.maxOfOrNull { b -> b.total + b.missing.sumOf { it.minutes } }?.takeIf { it > 0 } ?: 60.0
    val colors = order.indices.associate { order[it] to deviceColor(it) }
    val hatch = MaterialTheme.colorScheme.outline
    val said = bars.joinToString("; ") { b ->
        "${b.label}: ${Insights.fmtMinutes(b.total)}" + if (b.missing.isNotEmpty()) ", some missing" else ""
    }
    Column(Modifier.semantics { contentDescription = "Chart. $said" }) {
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            val slot = size.width / bars.size
            val w = slot * 0.6f
            bars.forEachIndexed { i, b ->
                val x = i * slot + (slot - w) / 2
                var y = size.height
                for (s in b.segments) {
                    val h = (s.minutes / max * size.height).toFloat()
                    drawRect(colors[s.deviceId] ?: hatch, Offset(x, y - h), Size(w, h))
                    y -= h
                }
                for (m in b.missing) {
                    val h = maxOf((m.minutes / max * size.height).toFloat(), 6.dp.toPx())
                    val top = y - h
                    drawRect(hatch, Offset(x, top), Size(w, h), style = Stroke(1.dp.toPx()))
                    clipRect(x, top, x + w, y) {
                        var d = -h
                        while (d < w) {
                            drawLine(hatch, Offset(x + d, y), Offset(x + d + h, top), strokeWidth = 1.dp.toPx())
                            d += 6.dp.toPx()
                        }
                    }
                    y = top
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            // 12 sp at least (labelMedium); a label wider than its bar ends in "…" instead of being cut mid-letter
            bars.forEach { b ->
                Text(
                    b.label, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Legend(names: List<Pair<String, String>>, order: List<String>, missing: Boolean) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
) {
    names.forEach { (id, name) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(deviceColor(order.indexOf(id)), CircleShape))
            Text(" $name", style = MaterialTheme.typography.bodySmall)
        }
    }
    if (missing) Text("▨ missing: not synced, shown as its usual, not as 0", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun AppRows(rows: List<Insights.AppRow>, onOpen: ((Insights.AppRow) -> Unit)? = null) = Column {
    rows.forEach { r ->
        androidx.compose.runtime.key(r.appId) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).let { m -> if (onOpen != null) m.clickable { onOpen(r) } else m },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Small(r.category + if (Math.round(r.trend) != 0L) " · ${Insights.fmtDelta(r.trend)}" else "")
                }
                Text(Insights.fmtMinutes(r.minutes), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

// ---- Home ----

/** Home's summary of every device (above this phone's own list). */
@Composable
internal fun HomeSummaryView(model: AppController, s: HomeSummary) {
    Small(s.dateLine)
    Text(s.greeting, style = MaterialTheme.typography.headlineMedium)
    s.stale.forEach { Note(it) }
    if (s.noUsage) {
        Section("Screen time today") {
            Body("No screen time yet. Time on this phone is counted once Usage Access is on; add your computer in Devices.")
        }
    } else {
        val order = s.split.map { it.id }
        Section("Screen time today") {
            Text(Insights.fmtMinutes(s.total), style = MaterialTheme.typography.displaySmall)
            Small(s.vsUsual)
            s.split.forEach { d ->
                Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(deviceColor(order.indexOf(d.id)), CircleShape))
                    Text("  ${d.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Insights.fmtMinutes(d.minutes), style = MaterialTheme.typography.bodyLarge)
                }
            }
            val facts = listOfNotNull(s.pickups?.let { "$it pickups" }, if (s.longest >= 1) "longest stretch ${Insights.fmtMinutes(s.longest)}" else null)
            if (facts.isNotEmpty()) Small(facts.joinToString(" · "))
            Link("See the whole day") { model.goTab(Tab.TIME) }
        }
    }
    Section("Looking after yourself") {
        Body(s.next)
        if (s.done.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.done.forEach { (label, n) ->
                    Column(Modifier.weight(1f).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(8.dp)).padding(8.dp)) {
                        Text("×$n", style = MaterialTheme.typography.titleLarge)
                        Small(label)
                    }
                }
            }
        }
        Link("Your reminders") { model.goTab(Tab.REMINDERS) }
    }
    if (!s.noUsage && s.top.isNotEmpty()) Section("Most used today") { AppRows(s.top) }
}

// ---- Screen time ----

@Composable
internal fun TimeScreen(model: AppController, s: Screen.Time) = Page {
    val tabs = model.tabs ?: return@Page
    Title("Screen time")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Choice("Day", !s.week) { if (s.week) tabs.goTime(s.date, false, s.device) }
        Choice("Week", s.week) { if (!s.week) tabs.goTime(s.date, true, s.device) }
    }
    s.error?.let { Error(it); Primary("Try again") { tabs.loadTime(s) } }
    val v = s.view
    if (v == null) {
        if (s.error == null) Busy()
        return@Page
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { tabs.timeShift(s, -1) }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (s.week) "Week before" else "Day before" }) { Text("‹") }
        Text(v.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { tabs.timeShift(s, 1) }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (s.week) "Week after" else "Day after" }) { Text("›") }
    }
    val order = s.devices.map { it.id }
    if (s.devices.size > 1) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("All devices", s.device == null) { tabs.goTime(s.date, s.week, null) }
            s.devices.filter { it.kind != "web" }.forEach { d -> Choice(d.name, s.device == d.id) { tabs.goTime(s.date, s.week, d.id) } }
        }
    }
    Text(Insights.fmtMinutes(v.total), style = MaterialTheme.typography.displaySmall)
    BarChart(v.bars, order)
    Legend(v.devices.map { it.id to it.name }, order, v.anyMissing)
    val facts = listOfNotNull(v.pickups?.let { "$it pickups" }, if (v.longest >= 1) "longest stretch ${Insights.fmtMinutes(v.longest)}" else null)
    if (facts.isNotEmpty()) Body(facts.joinToString(" · "))
    s.devices.filter { it.status == DeviceState.MISSING || it.status == DeviceState.PAUSED }.forEach { d ->
        Small("${d.name} is ${if (d.status == DeviceState.PAUSED) "paused" else "missing"}: its time isn't here, so it's shown hatched rather than as none.")
    }
    Section("Apps") {
        if (v.apps.isEmpty()) Body("No app time here.") else AppRows(v.apps) { tabs.openApp(it, s) }
    }
}

@Composable
internal fun AppDetailScreen(model: AppController, s: Screen.AppDetail) = Page {
    Title(s.name)
    s.error?.let { Error(it) }
    val w = s.week
    if (w == null) {
        if (s.error == null) Busy()
    } else {
        Small("This week")
        Text(Insights.fmtMinutes(w.total), style = MaterialTheme.typography.displaySmall)
        Body("${Insights.fmtDelta(w.vsLastWeek)} on last week · about ${Insights.fmtMinutes(w.perDay)} a day")
        w.peak?.let { Body("Busiest 90 minutes: ${it.from}–${it.to}") }
        BarChart(w.bars, w.bars.flatMap { b -> b.segments.map { it.deviceId } + b.missing.map { it.deviceId } }.distinct())
    }
    BackButton(model)
}

// ---- Reminders ----

@Composable
internal fun RemindersScreen(model: AppController, s: Screen.Reminders) = Page {
    val tabs = model.tabs ?: return@Page
    Title("Reminders")
    s.note?.let { Body(it) }
    s.error?.let { Error(it) }
    val rows = s.rows
    if (rows == null) {
        if (s.error == null) Busy()
        return@Page
    }
    if (rows.isEmpty()) Body("No reminders yet. Add one, or start with one of the reminders below.")
    rows.forEach { r ->
        androidx.compose.runtime.key(r.reminder.id) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { tabs.edit(r.reminder) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(r.reminder.icon, style = MaterialTheme.typography.headlineSmall)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(r.reminder.title, style = MaterialTheme.typography.titleMedium)
                    Small(r.trigger)
                    Small(r.today)
                }
                Switch(
                    checked = r.reminder.on,
                    onCheckedChange = { tabs.setOn(r.reminder, it) },
                    modifier = Modifier.semantics { contentDescription = "${r.reminder.title} on" },
                )
            }
            HorizontalDivider()
        }
    }
    Primary("New reminder") { tabs.edit(null) }
    if (s.addable.isNotEmpty()) {
        Section("Start with one of these") {
            s.addable.forEach { r -> Secondary("${r.icon} ${r.title}") { tabs.edit(r, new = true) } }
        }
    }
    Small("With sync on, a reminder shows on the device you're using. When you're on none, clock reminders come to this phone; screen-use reminders wait until you're back on a screen.")
}

@Composable
internal fun EditReminderScreen(model: AppController, s: Screen.EditReminder) = Page {
    val tabs = model.tabs ?: return@Page
    var f by remember(s.id, s.form) { mutableStateOf(s.form) }
    Title(if (s.id == null) "New reminder" else f.title.ifBlank { "Edit reminder" })
    Small("Choose when it appears and what it says.")
    OutlinedTextField(f.title, { f = f.copy(title = it.take(80)) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true, isError = "title" in s.errors)
    s.errors["title"]?.let { Error(it) }
    OutlinedTextField(f.message, { f = f.copy(message = it.take(200)) }, Modifier.fillMaxWidth(), label = { Text("Message") })
    Small("Icon")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ReminderForm.ICONS.forEach { i ->
            Box(
                Modifier.size(48.dp)
                    .background(if (f.icon == i) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, CircleShape)
                    .clickable(role = Role.RadioButton) { f = f.copy(icon = i) }
                    .semantics { stateDescription = if (f.icon == i) "Selected" else "Not selected" },
                contentAlignment = Alignment.Center,
            ) { Text(i, style = MaterialTheme.typography.titleLarge) }
        }
    }
    Section("When should it remind you?") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("By the clock", !f.screen) { f = f.copy(screen = false) }
            Choice("After screen use", f.screen) { f = f.copy(screen = true) }
        }
        if (f.screen) {
            Small("After this long on screens without a pause")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReminderForm.withCurrent(ReminderForm.AFTER, f.after).forEach { n -> Choice("$n min", f.after == n) { f = f.copy(after = n) } }
            }
            Small("A pause this long resets the count")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ReminderForm.withCurrent(ReminderForm.PAUSE, f.pause).forEach { n -> Choice("$n min", f.pause == n) { f = f.copy(pause = n) } }
            }
            Small(if (s.syncOn) "Counts time across all your synced devices." else "Sync is off on this phone, so it counts this phone's time only.")
        } else {
            val every = f.every
            ReminderForm.withCurrent(ReminderForm.EVERY, every ?: 60).forEach { n ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { f = f.copy(every = n) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = every == n, onClick = null)
                    Text(if (n % 60 == 0 && n >= 120) "Every ${n / 60} hours" else "Every $n minutes", Modifier.padding(start = 8.dp))
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.RadioButton) { f = f.copy(every = null, at = f.at.ifEmpty { listOf("09:00") }) }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = every == null, onClick = null)
                Text("At set times", Modifier.padding(start = 8.dp))
            }
            if (every == null) {
                f.at.forEachIndexed { k, t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(t, { v -> f = f.copy(at = f.at.mapIndexed { j, x -> if (j == k) v.take(5) else x }) }, Modifier.weight(1f), label = { Text("Time ${k + 1} (HH:MM)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        TextButton(onClick = { f = f.copy(at = f.at.filterIndexed { j, _ -> j != k }) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove") }
                    }
                }
                Secondary("Add a time") { f = f.copy(at = f.at + "09:00") }
                s.errors["at"]?.let { Error(it) }
            }
        }
        // set times are their own hours (saved all day), so From/Until only show for the other triggers (app#775)
        if (!f.setTimes) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(f.from, { f = f.copy(from = it.take(5)) }, Modifier.weight(1f), label = { Text("From") }, singleLine = true, isError = "from" in s.errors)
                OutlinedTextField(f.until, { f = f.copy(until = it.take(5)) }, Modifier.weight(1f), label = { Text("Until") }, singleLine = true, isError = "until" in s.errors)
            }
            (s.errors["from"] ?: s.errors["until"])?.let { Error(it) }
            Small("From the same time to the same time means all day.")
        }
        val names = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            names.forEachIndexed { k, day ->
                DayToggle(day, f.days[k]) { on -> f = f.copy(days = f.days.mapIndexed { j, d -> if (j == k) on else d }) }
            }
        }
        s.errors["days"]?.let { Error(it) }
    }
    Section("Which devices may show it") {
        if (s.devices.isEmpty()) Small("Every device of your account.")
        val all = s.devices.map { it.first }
        s.devices.forEach { (id, label) ->
            CheckRow(label, f.devices == null || id in f.devices!!) { on -> f = f.toggleDevice(all, id, on) }
        }
        s.errors["devices"]?.let { Error(it) }
        HorizontalDivider()
        CheckRow("Show a Done button and count it on Home", f.markDone) { f = f.copy(markDone = it) }
        SwitchRow("On", f.on) { f = f.copy(on = it) }
    }
    s.error?.let { Error(it) }
    if (s.busy) {
        Busy()
    } else {
        Primary("Save") { tabs.saveReminder(s, f) }
        BackButton(model)
        if (s.id != null) {
            var sure by rememberSaveable(s.id) { mutableStateOf(false) }
            if (!sure) {
                TextButton(onClick = { sure = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Delete reminder", color = MaterialTheme.colorScheme.error) }
            } else {
                Error("Delete \"${f.title}\" on every device?")
                Secondary("Delete it") { tabs.deleteReminder(s) }
                TextButton(onClick = { sure = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
            }
        }
    }
}

// ---- Devices ----

private fun stateText(d: com.onelifestack.android.insights.DeviceStatus): String = when (d.status) {
    DeviceState.HERE -> "This phone"
    DeviceState.SYNCING -> "Up to date"
    DeviceState.BEHIND -> "Behind: hasn't sent its latest time"
    DeviceState.PAUSED -> "Sync paused"
    DeviceState.MISSING -> "Missing: not seen for a day, or can't count"
}

@Composable
internal fun DevicesScreen(model: AppController, s: Screen.Devices) = Page {
    Title("Devices")
    s.note?.let { Body(it) }
    s.error?.let { Error(it) }
    val list = s.list
    if (list == null) {
        if (s.error == null) Busy()
    } else {
        val tz = java.time.ZoneId.systemDefault().id
        list.forEach { d ->
            androidx.compose.runtime.key(d.id) {
                val st = s.statuses.firstOrNull { it.id == d.id }
                var renaming by rememberSaveable(d.id) { mutableStateOf(false) }
                var unlinking by rememberSaveable(d.id) { mutableStateOf(false) }
                Section(d.name + if (d.current) " (this phone)" else "") {
                    Small(kindLabel(d.kind).replaceFirstChar { it.uppercase() } + (st?.let { " · ${stateText(it)}" } ?: ""))
                    Insights.parseInstant(d.lastSeenAt)?.let { at ->
                        val day = Insights.parseInstant(d.lastSeenAt)?.let { com.onelifestack.android.insights.Ranges.dateIn(it, tz) }
                        Small("Last seen ${if (day == LocalDate.now().toString()) "today at " + clock(at, tz) else "$day at ${clock(at, tz)}"}")
                    }
                    if (!d.live) Small("Signed out")
                    if (s.busy) return@Section
                    if (renaming) {
                        var name by rememberSaveable(d.id) { mutableStateOf(d.name) }
                        OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { renaming = false; model.tabs?.renameDevice(d.id, name) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save") }
                            TextButton(onClick = { renaming = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                        }
                    } else if (unlinking) {
                        Error(
                            if (d.current) "Remove this phone from your account? Its copy of your data is cleared here; your other devices keep theirs."
                            else "Unlink ${d.name}? It stops syncing and clears its data the next time it opens.",
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { unlinking = false; model.tabs?.unlink(d.id) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (d.current) "Remove" else "Unlink") }
                            TextButton(onClick = { unlinking = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
                        }
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { renaming = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Rename") }
                            OutlinedButton(onClick = { model.tabs?.setSync(d.id, !d.sync) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (d.sync) "Pause sync" else "Resume sync") }
                            OutlinedButton(onClick = { unlinking = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text(if (d.current) "Remove this phone" else "Unlink") }
                        }
                    }
                }
            }
        }
    }
    if (s.busy) Busy()
    Section("Add a device") {
        Body("On the new device, choose \"Sign in with another device\". It shows a code: scan it here, or type it.")
        Primary("Scan a code", onClick = model::goScan)
        Secondary("Type a code", onClick = model::goTypeCode)
    }
}

// ---- Settings ----

/** The system's "confirm your screen lock" screen, or null when the phone has no screen lock. */
internal fun screenLockIntent(context: Context, title: String, text: String): Intent? {
    val km = context.getSystemService(KeyguardManager::class.java) ?: return null
    if (!km.isDeviceSecure) return null
    @Suppress("DEPRECATION") // the one way without androidx.biometric or USE_BIOMETRIC (no new dependency or permission)
    return km.createConfirmDeviceCredentialIntent(title, text)
}

/** Has this phone a screen lock (PIN, pattern, password)? */
internal fun hasScreenLock(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

private fun openNotificationSettings(context: Context) {
    val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    try {
        context.startActivity(i)
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

@Composable
internal fun SettingsScreen(model: AppController, s: Screen.Settings) = Page {
    val tabs = model.tabs ?: return@Page
    val context = LocalContext.current
    Title("Settings")
    s.note?.let { Body(it) }
    s.error?.let { Error(it) }
    val v = s.view
    if (v == null) {
        if (s.error == null) Busy()
        return@Page
    }
    val unlock = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) tabs.showCode()
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) tabs.export { text -> RecoverySave.write(Dispatchers.IO, { context.contentResolver.openOutputStream(uri, "w") }, text) }
    }
    Section("Profile") {
        var name by rememberSaveable(v.displayName) { mutableStateOf(v.displayName) }
        OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true)
        Small("Home greets you by it, on every device.")
        if (!s.busy) Secondary("Save name") { tabs.saveDisplayName(name) }
        Small("This phone is called \"${v.deviceName.ifBlank { "this phone" }}\". Rename it in Devices.")
    }
    Section("Account and security") {
        Body("$ACCOUNT_SIGNED_IN_AS ${v.email}")
        SwitchRow("App lock: ask for this phone's screen lock when OneLifeStack opens", v.appLock) { tabs.setAppLock(it) }
        Small("While it's on, recent apps show nothing of OneLifeStack and screenshots are off.")
        // asked once per Settings load (v), not on every recomposition
        val hasLock = remember(v) { hasScreenLock(context) }
        if (!hasLock) Small("This phone has no screen lock, so App lock can't ask for one.")
        var sure by rememberSaveable { mutableStateOf(false) }
        if (!sure) {
            Secondary("Sign out of this phone") { sure = true }
        } else {
            Error("This clears your data from this phone, including its key. Your other devices keep theirs. If this is your only device, you'll need your recovery code to get back in.")
            Secondary("Sign out and clear this phone", onClick = model::signOutHere)
            TextButton(onClick = { sure = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
        }
    }
    Section(LENDING_TITLE) {
        Body(LENDING_BODY)
        Small(LENDING_LIMITS)
        Secondary(FAMILY_LINK, onClick = model::goFamily)
    }
    Section("Recovery code") {
        Body("Your recovery code is the only way back into your data if you lose all your devices. Keep it somewhere safe, away from this phone too.")
        Secondary("Show recovery code") {
            val i = screenLockIntent(context, "Show recovery code", "Confirm it's you")
            if (i == null) tabs.showCode() else unlock.launch(i)
        }
    }
    Section("Notifications and quiet hours") {
        val allowed = ReminderNotifier.canShow(context)
        Body(if (allowed) "Reminders can show on this phone." else "Notifications are off for OneLifeStack, so reminders can't show on this phone.")
        Secondary(if (allowed) "Notification settings" else "Turn on notifications") { openNotificationSettings(context) }
        var from by rememberSaveable(v.quiet) { mutableStateOf(v.quiet.from ?: "") }
        var to by rememberSaveable(v.quiet) { mutableStateOf(v.quiet.to ?: "") }
        Small("Quiet hours: no reminders on any device between these times.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(from, { from = it.take(5) }, Modifier.weight(1f), label = { Text("From") }, placeholder = { Text("22:00") }, singleLine = true)
            OutlinedTextField(to, { to = it.take(5) }, Modifier.weight(1f), label = { Text("To") }, placeholder = { Text("07:00") }, singleLine = true)
        }
        if (!s.busy) Secondary("Save quiet hours") { tabs.saveQuietHours(from, to) }
        Small("Reminder times follow ${v.timezone}${if (v.timezoneSet) "" else " (not chosen yet)"}.")
        if (v.timezone != v.phoneZone && !s.busy) Secondary("Use this phone's time zone (${v.phoneZone})", onClick = tabs::useThisZone)
    }
    Section("Data and privacy") {
        Body("Your screen time and reminders are kept encrypted on this phone. With sync on they go to your other devices end-to-end encrypted: the server passes them on but can't read them. No ads, no analytics.")
        Body("Sync on this phone is ${if (v.syncOn) "on" else "off"}. Pause or resume it in Devices.")
        if (!s.busy) Secondary("Export my data") { export.launch(DataExport.fileName(System.currentTimeMillis())) }
        Small("To erase this phone's data, sign out of this phone above. To erase a device that's lost, unlink it in Devices.")
    }
    Section("About") {
        Body("OneLifeStack app ${v.version}")
        Small(if (BuildConfig.SERVER_URL.isBlank()) "No server set in this build." else "Server: ${BuildConfig.SERVER_URL}")
    }
    if (s.busy) Busy()
}

/** The account's recovery code from Settings: Copy (cleared after 60 s) and Save recovery file. */
@Composable
internal fun RecoveryCodeShownScreen(model: AppController, s: Screen.RecoveryCodeShown) = Page {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember(s) { mutableStateOf(s.note) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(RecoveryFile.MIME)) { uri ->
        if (uri != null) {
            val text = RecoveryFile.text(s.code, s.email, LocalDate.now())
            scope.launch { note = RecoverySave.write(Dispatchers.IO, { context.contentResolver.openOutputStream(uri, "w") }, text) }
        }
    }
    Title("Your recovery code")
    Body("Anyone with this code and your account can open your data. Keep it private.")
    CodeGroups(s.code)
    Secondary("Copy") { note = copyCode(context, s.code) }
    Secondary("Save recovery file") { save.launch(RecoveryFile.name(s.code)) }
    note?.let { Body(it) }
    Primary("Done", onClick = model::back)
}

/** Centred column helper for the bar + page layout. */
@Composable
internal fun WithTabBar(screen: Screen, model: AppController, content: @Composable () -> Unit) {
    val tab = screen.tab
    val bar = tab != null && screen !is Screen.EditReminder && screen !is Screen.RecoveryCodeShown && screen !is Screen.Scan &&
        screen !is Screen.TypeCode && screen !is Screen.Approve && screen !is Screen.AppDetail
    Column {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 640.dp)) { content() }
        }
        // watched: the bar loses the two tabs the moment the handover lands (review #4)
        val handed = model.handedOverState.collectAsState().value
        if (bar && tab != null) TabBar(tab, model::goTab, handed)
    }
}

// ---- Settings: the account this app holds for the other OneLifeStack apps ----
internal const val ACCOUNT_SIGNED_IN_AS = "OneLifeStack account:"
internal const val LENDING_TITLE = "Apps using your account"
internal const val LENDING_BODY =
    "Other OneLifeStack apps on this phone can ask this app for your sign-in, so you only sign in once. " +
        "Only apps signed with the OneLifeStack key can ask, and they never see your password or recovery code."
internal const val LENDING_LIMITS =
    "Signing out of this phone takes the sign-in away from all of them. They still work without it."
internal const val FAMILY_LINK = "More from OneLifeStack"
