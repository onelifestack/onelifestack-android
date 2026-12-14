package com.onelifestack.wellbeing.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.onelifestack.wellbeing.insights.Bar
import com.onelifestack.wellbeing.insights.DeviceState
import com.onelifestack.wellbeing.insights.Insights
import com.onelifestack.wellbeing.reminders.ReminderNotifier

// ---- shared pieces ----

/** The bottom bar. Text glyphs as icons: no icon library (no new dependency). */
@Composable
internal fun TabBar(current: Tab, onPick: (Tab) -> Unit) = NavigationBar(Modifier.testTag(TAB_BAR_TAG)) {
    for (t in Tab.entries) {
        NavigationBarItem(
            selected = t == current,
            onClick = { onPick(t) },
            icon = { Text(glyph(t), style = MaterialTheme.typography.titleMedium) },
            label = { TabLabel(t.label) },
        )
    }
}

/** The bottom tab bar, for tests. */
internal const val TAB_BAR_TAG = "tab-bar"

/** A tab label's most height (two lines at 2.0 of the smallest size), so the bar doesn't grow without bound. */
internal val TAB_LABEL_MAX_HEIGHT = 40.dp

/**
 * A tab's label, whole at any font scale (device pass finding 6: "Scree…" at 2.0 on 360 dp): up to two lines, broken
 * only between words, at most [TAB_LABEL_MAX_HEIGHT] tall so the bar keeps a sane height (review of #36), and shrunk
 * step by step only while it doesn't fit (never below 7 sp, so 14 sp at font scale 2.0). Centred.
 */
@Composable
private fun TabLabel(text: String) {
    val style = MaterialTheme.typography.labelMedium
    BasicText(
        text,
        modifier = Modifier.heightIn(max = TAB_LABEL_MAX_HEIGHT),
        // the line height follows the size (labelMedium's is a fixed 16 sp, which wouldn't shrink with it)
        style = style.copy(color = LocalContentColor.current, textAlign = TextAlign.Center, lineHeight = 1.25.em),
        maxLines = 2,
        autoSize = WholeWords(max = style.fontSize),
    )
}

/**
 * Like `TextAutoSize.StepBased`, but a size fits only when nothing overflows (width, height, lines) and no line ends
 * inside a word. From [max] down by [step]; [min] when none fits.
 */
private class WholeWords(
    private val max: TextUnit,
    private val min: TextUnit = 7.sp,
    private val step: TextUnit = 0.5.sp,
) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        var size = max.value
        while (size > min.value) {
            val r = performLayout(constraints, text, size.sp)
            if (fits(r, text.text)) return size.sp
            size -= step.value
        }
        return min
    }

    private fun fits(r: TextLayoutResult, text: String): Boolean {
        if (r.hasVisualOverflow || r.getLineEnd(r.lineCount - 1) < text.length) return false
        for (line in 0 until r.lineCount - 1) {
            val end = r.getLineEnd(line)
            if (end <= 0 || end >= text.length) return false
            if (!text[end - 1].isWhitespace() && !text[end].isWhitespace()) return false
        }
        return true
    }

    override fun equals(other: Any?) = other is WholeWords && other.max == max && other.min == min && other.step == step
    override fun hashCode() = (max.hashCode() * 31 + min.hashCode()) * 31 + step.hashCode()
}

private fun glyph(t: Tab) = when (t) {
    Tab.HOME -> "⌂"
    Tab.TIME -> "◔"
    Tab.REMINDERS -> "♡"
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

/** One toggleable node (device pass finding 3): TalkBack reads its state ("on"/"off"), as the Home handover card. */
@Composable
internal fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Switch(checked = on, onCheckedChange = null)
}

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
internal fun HomeSummaryView(model: AppController, s: HomeSummary, usageOff: Boolean) {
    Small(s.dateLine)
    Text(s.greeting, style = MaterialTheme.typography.headlineMedium)
    s.stale.forEach { Note(it) }
    if (s.noUsage) {
        Section("Screen time today") {
            Body(HomeModel.noUsageText(usageOff))
        }
    } else {
        val order = s.colorOrder // each device's colour as on Screen time
        Section("Screen time today") {
            Text(Insights.fmtMinutes(s.total), style = MaterialTheme.typography.displaySmall)
            s.vsUsual?.let { Small(it) }
            s.split.forEach { d ->
                Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(12.dp).background(deviceColor(order.indexOf(d.id)), CircleShape))
                    Text("  ${d.name}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Insights.fmtMinutes(d.minutes), style = MaterialTheme.typography.bodyLarge)
                }
            }
            val facts = listOfNotNull(s.pickups?.let { TimeText.pickups(it) }, if (s.longest >= 1) "longest stretch ${Insights.fmtMinutes(s.longest)}" else null)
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
    val facts = listOfNotNull(v.pickups?.let { TimeText.pickups(it) }, if (v.longest >= 1) "longest stretch ${Insights.fmtMinutes(v.longest)}" else null)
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
    Small("Clock reminders show on this phone; screen-use reminders show while you're using it.")
    // the zone the times above and the alarms are in
    s.timezone?.let { Small(zoneLine(it, s.timezoneSet)) }
}

/** "Reminder times follow Asia/Kolkata." (Settings' wording). */
internal fun zoneLine(zone: String, set: Boolean) = "Reminder times follow $zone${if (set) "" else " (not chosen yet)"}."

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
            Small("Sync is off, so it counts this phone's time only.")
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
                val on = f.days[k]
                Box(
                    Modifier.size(48.dp)
                        .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                        .clickable(role = Role.Checkbox) { f = f.copy(days = f.days.mapIndexed { j, d -> if (j == k) !d else d }) }
                        .semantics { contentDescription = day; stateDescription = if (on) "On" else "Off" },
                    contentAlignment = Alignment.Center,
                ) { Text(day.take(1), color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold) }
            }
        }
        s.errors["days"]?.let { Error(it) }
    }
    // no device list here (the account's devices aren't read): a reminder's devices are kept as they are
    Section("More") {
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
                Error("Delete \"${f.title}\"?")
                Secondary("Delete it") { tabs.deleteReminder(s) }
                TextButton(onClick = { sure = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
            }
        }
    }
}

// ---- Settings ----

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
    // a result ("Deleted.", "You're signed in.") is read out by TalkBack, as an error is
    s.note?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge) }
    s.error?.let { Error(it) }
    val v = s.view
    if (v == null) {
        if (s.error == null) Busy()
        return@Page
    }
    Section("Appearance") {
        Body("Light unless you choose dark. This phone's own dark setting is not used.")
    }
    Section("Notifications and quiet hours") {
        val allowed = ReminderNotifier.canShow(context)
        Body(if (allowed) "Reminders can show on this phone." else "Notifications are off for My Digital Well Being, so reminders can't show on this phone.")
        Secondary(if (allowed) "Notification settings" else "Turn on notifications") { openNotificationSettings(context) }
        var from by rememberSaveable(v.quiet) { mutableStateOf(v.quiet.from ?: "") }
        var to by rememberSaveable(v.quiet) { mutableStateOf(v.quiet.to ?: "") }
        Small("Quiet hours: no reminders between these times.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(from, { from = it.take(5) }, Modifier.weight(1f), label = { Text("From") }, placeholder = { Text("22:00") }, singleLine = true)
            OutlinedTextField(to, { to = it.take(5) }, Modifier.weight(1f), label = { Text("To") }, placeholder = { Text("07:00") }, singleLine = true)
        }
        if (!s.busy) Secondary("Save quiet hours") { tabs.saveQuietHours(from, to) }
    }
    Section("Time zone") {
        Body(zoneLine(v.timezone, v.timezoneSet))
        if (v.timezone != v.phoneZone && !s.busy) Secondary("Use this phone's time zone (${v.phoneZone})", onClick = tabs::useThisZone)
    }
    Section("Sync & data") {
        v.syncNote?.let { Error(it) }
        if (v.signedIn == null) {
            // the main app holds the sign-in but didn't answer: neither signed out (no Sign in) nor the switch; read
            // again when the app comes to the front. Opening the main app starts it (and lifts an auto-start block)
            Body(Everyday.ACCOUNT_UNKNOWN)
            if (!s.busy) Primary("Open OneLifeStack", onClick = model::signIn)
            // the delete is still offered: this phone's copy only (the server's needs the main app), and it says so
            if (!s.busy) DeleteButton(model, s, Everyday.DELETE_LOCAL, Everyday.DELETE_LOCAL_ASK)
        } else if (!v.signedIn) {
            // sync needs the account: the main app's sign-in when it is installed, else this app's own
            Body(s.syncText)
            if (v.holder) {
                Body(Everyday.SIGN_IN_IN_MAIN_APP)
                if (!s.busy) Primary("Open OneLifeStack", onClick = model::signIn)
            } else {
                Body("Sign in with your OneLifeStack account to turn sync on.")
                if (!s.busy) Primary("Sign in", onClick = model::signIn)
            }
            // signed out, the delete is still here: this phone's copy only, and it says so
            if (!s.busy) DeleteButton(model, s, Everyday.DELETE_LOCAL, Everyday.DELETE_LOCAL_ASK)
        } else {
            // the switch never turns sync on by itself: it first shows what sync keeps on the server
            SwitchRow("Sync", v.syncOn || s.syncAsk) { on -> if (!s.busy) model.syncSwitch(on) }
            Body(s.syncText)
            if (s.syncAsk && !s.busy) {
                Primary("Turn sync on", onClick = model::syncConfirm)
                TextButton(onClick = model::syncCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
            }
            // what the privacy copy promises: delete all of it at any time, here, sync on or off
            if (!s.busy && !s.syncAsk) {
                // refused as unlinked with nothing erased: only this phone's copy can be deleted
                if (s.localDelete) DeleteButton(model, s, Everyday.DELETE_LOCAL, Everyday.DELETE_LOCAL_ASK)
                else DeleteButton(model, s, Everyday.DELETE, Everyday.DELETE_ASK)
            }
        }
    }
    Section("About") {
        Body("My Digital Well Being ${v.version}")
    }
    if (s.busy) Busy()
}

/** Sync & data's delete: [label], then [ask] with its confirm once tapped. */
@Composable
private fun DeleteButton(model: AppController, s: Screen.Settings, label: String, ask: String) {
    if (!s.deleteAsk) {
        TextButton(onClick = model::deleteAsk, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(label, color = MaterialTheme.colorScheme.error)
        }
    } else {
        DeleteAsk(ask, onConfirm = model::deleteConfirm, onKeep = model::deleteCancel)
    }
}

/**
 * What a delete deletes, then "Keep it" and its confirm side by side (#40 item 14: "Keep it" under the confirm was past
 * the bottom of the screen); at a large font they wrap.
 */
@Composable
internal fun DeleteAsk(ask: String, onConfirm: () -> Unit, onKeep: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Error(ask)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onKeep, modifier = Modifier.heightIn(min = 48.dp)) { Text(Everyday.DELETE_KEEP) }
        OutlinedButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(Everyday.DELETE_CONFIRM, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** Centred column helper for the bar + page layout. */
@Composable
internal fun WithTabBar(screen: Screen, model: AppController, content: @Composable () -> Unit) {
    val tab = screen.tab?.takeIf { screen !is Screen.EditReminder && screen !is Screen.AppDetail }
    Column {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 640.dp)) { content() }
        }
        if (tab != null) TabBar(tab, model::goTab)
    }
}
