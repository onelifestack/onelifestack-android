package com.onelifestack.wellbeing.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.onelifestack.wellbeing.BuildConfig
import com.onelifestack.wellbeing.insights.Bar
import com.onelifestack.wellbeing.insights.DeviceState
import com.onelifestack.wellbeing.insights.Insights
import com.onelifestack.wellbeing.reminders.ReminderNotifier

// ---- shared pieces ----

private fun tabIcon(t: Tab, selected: Boolean): ImageVector = when (t) {
    Tab.HOME -> if (selected) Icons.Rounded.Home else Icons.Outlined.Home
    Tab.TIME -> OlsIcons.BarChart
    Tab.REMINDERS -> if (selected) Icons.Rounded.Notifications else Icons.Outlined.Notifications
    Tab.SETTINGS -> if (selected) Icons.Rounded.Settings else Icons.Outlined.Settings
}

/** The bottom bar (M3 navigation bar, pill indicator): filled icon when selected, outlined when not. */
@Composable
internal fun TabBar(current: Tab, onPick: (Tab) -> Unit) = NavigationBar(Modifier.testTag(TAB_BAR_TAG)) {
    for (t in Tab.shown) {
        NavigationBarItem(
            selected = t == current,
            onClick = { onPick(t) },
            icon = { Icon(tabIcon(t, t == current), contentDescription = null) },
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


/** A device's colour on the charts: the same one everywhere on a screen, by its place in the account's list. */
@Composable
internal fun deviceColor(index: Int): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // the first device is the brand blue (the scheme's primary); the others keep their own hues
    val light = listOf(Color(0xFF1A73E8), Color(0xFF2E7D5B), Color(0xFFC2185B), Color(0xFFB26A00), Color(0xFF6A4FB3))
    val night = listOf(Color(0xFFAAC7FF), Color(0xFF7FD4A8), Color(0xFFF48FB1), Color(0xFFFFC66E), Color(0xFFB9A3F2))
    return (if (dark) night else light)[Math.floorMod(index, 5)]
}

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Link(text: String, onClick: () -> Unit) =
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) { Text(text, fontWeight = FontWeight.SemiBold) }

/** A tonal note (stale device, a result): secondary container. */
@Composable
private fun Note(text: String) = Text(
    text,
    Modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(16.dp))
        .background(MaterialTheme.colorScheme.secondaryContainer)
        .padding(16.dp),
    color = MaterialTheme.colorScheme.onSecondaryContainer,
    style = MaterialTheme.typography.bodyMedium,
)

/** A filter chip (8 dp corners): the selected one carries the secondary container. */
@Composable
private fun Choice(text: String, selected: Boolean, onClick: () -> Unit) =
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(text) },
        modifier = Modifier.heightIn(min = 48.dp).semantics { stateDescription = if (selected) "Selected" else "Not selected" },
    )

/**
 * One toggleable node (device pass finding 3): TalkBack reads its state ("on"/"off"), as the Home handover card. Under
 * the title an optional supporting line.
 */
@Composable
internal fun SwitchRow(text: String, on: Boolean, support: String? = null, lead: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 8.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    lead?.invoke()
    Column(Modifier.weight(1f)) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        support?.let { Small(it) }
    }
    Switch(checked = on, onCheckedChange = null)
}

@Composable
internal fun CheckRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = on, role = Role.Checkbox, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically,
) {
    androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
    Text(text, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyLarge)
}

/**
 * Stacked columns, one colour per device, rounded at the top; what a missing or paused device would likely have added is
 * hatched (never counted as zero). [order] gives each device its colour. Read out as text for TalkBack.
 */
@Composable
private fun BarChart(bars: List<Bar>, order: List<String>) {
    val max = bars.maxOfOrNull { b -> b.total + b.missing.sumOf { it.minutes } }?.takeIf { it > 0 } ?: 60.0
    val colors = order.indices.associate { order[it] to deviceColor(it) }
    val fallback = deviceColor(0)
    val hatch = MaterialTheme.colorScheme.outline
    val said = bars.joinToString("; ") { b ->
        "${b.label}: ${Insights.fmtMinutes(b.total)}" + if (b.missing.isNotEmpty()) ", some missing" else ""
    }
    Column(Modifier.semantics { contentDescription = "Chart. $said" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            val slot = size.width / bars.size
            val w = slot * 0.72f
            val r = androidx.compose.ui.geometry.CornerRadius(minOf(6.dp.toPx(), w / 2))
            bars.forEachIndexed { i, b ->
                val x = i * slot + (slot - w) / 2
                var y = size.height
                for (s in b.segments) {
                    val h = (s.minutes / max * size.height).toFloat()
                    if (h <= 0f) continue
                    // rounded on the top segment only; the stack under it stays square
                    val top = s === b.segments.last() && b.missing.isEmpty()
                    if (top && h > r.x) {
                        drawRoundRect(colors[s.deviceId] ?: fallback, Offset(x, y - h), Size(w, h), r)
                        drawRect(colors[s.deviceId] ?: fallback, Offset(x, y - h / 2), Size(w, h / 2))
                    } else {
                        drawRect(colors[s.deviceId] ?: fallback, Offset(x, y - h), Size(w, h))
                    }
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
                    // a two-hour bucket "6–8" shows its start ("6"); the chart's description keeps the whole label
                    b.label.substringBefore('–'), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            Text(" $name", style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (missing) Text("▨ missing: not synced, shown as its usual, not as 0", style = MaterialTheme.typography.bodyMedium)
}

/** The apps of a day or week, each with its icon, a bar and the time; [onOpen] opens one. */
@Composable
private fun AppRows(rows: List<Insights.AppRow>, onOpen: ((Insights.AppRow) -> Unit)? = null) = Column {
    val max = rows.maxOfOrNull { it.minutes }?.coerceAtLeast(1.0) ?: 1.0
    rows.forEach { r ->
        androidx.compose.runtime.key(r.appId) {
            UsageRow(
                r.name, Insights.fmtMinutes(r.minutes), (r.minutes / max).toFloat(),
                note = if (Math.round(r.trend) != 0L) Insights.fmtDelta(r.trend) else null,
                onClick = onOpen?.let { f -> { f(r) } },
                lead = { AppTile(r.appId, r.name) },
            )
        }
    }
}

// ---- Screen time ----

@Composable
internal fun TimeScreen(model: AppController, s: Screen.Time) = Page {
    val tabs = model.tabs ?: return@Page
    ScreenTitle("Screen time")
    Segmented(listOf(false to "Day", true to "Week"), s.week) { week -> if (week != s.week) tabs.goTime(s.date, week, s.device) }
    s.error?.let { Error(it); Primary("Try again") { tabs.loadTime(s) } }
    val v = s.view
    if (v == null) {
        if (s.error == null) Busy()
        return@Page
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { tabs.timeShift(s, -1) }, modifier = Modifier.semantics { contentDescription = if (s.week) "Week before" else "Day before" }) {
            Icon(Icons.Rounded.KeyboardArrowLeft, contentDescription = null)
        }
        Text(v.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        IconButton(onClick = { tabs.timeShift(s, 1) }, modifier = Modifier.semantics { contentDescription = if (s.week) "Week after" else "Day after" }) {
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null)
        }
    }
    val order = s.devices.map { it.id }
    if (s.devices.size > 1) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("All devices", s.device == null) { tabs.goTime(s.date, s.week, null) }
            s.devices.filter { it.kind != "web" }.forEach { d -> Choice(d.name, s.device == d.id) { tabs.goTime(s.date, s.week, d.id) } }
        }
    }
    TwoPane({
        Panel(Tone.LOW) {
            val perDay = v.perDay
            Text(if (perDay != null) "Daily average" else "Total", style = MaterialTheme.typography.titleSmall)
            Text(Insights.fmtMinutes(perDay ?: v.total), style = MaterialTheme.typography.displaySmall)
            v.perDayVsLastWeek?.let { d ->
                val r = Math.round(d)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (r != 0L) Icon(if (r < 0) OlsIcons.TrendDown else OlsIcons.TrendUp, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(
                        if (r == 0L) "About the same as last week" else "${Insights.fmtShort(Math.abs(r).toDouble())} ${if (r < 0) "less" else "more"} than last week",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Box(Modifier.padding(top = 8.dp)) { BarChart(v.bars, order) }
            Legend(v.devices.map { it.id to it.name }, order, v.anyMissing)
            val facts = listOfNotNull(
                if (perDay != null) "${Insights.fmtMinutes(v.total)} in all" else null,
                v.pickups?.let { TimeText.pickups(it) },
                if (v.longest >= 1) "longest stretch ${Insights.fmtMinutes(v.longest)}" else null,
            )
            if (facts.isNotEmpty()) Small(facts.joinToString(" · "))
        }
        v.peak?.let { p ->
            Panel(Tone.LOW, padding = 8.dp) {
                ListRow(
                    "Busiest 90 minutes",
                    support = (if (s.week) "Most days, " else "") + "${p.from} to ${p.to}",
                    lead = { IconTile(OlsIcons.Bolt, MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer) },
                )
            }
        }
        s.devices.filter { it.status == DeviceState.MISSING || it.status == DeviceState.PAUSED }.forEach { d ->
            Note("${d.name} is ${if (d.status == DeviceState.PAUSED) "paused" else "missing"}: its time isn't here, so it's shown hatched rather than as none.")
        }
    }, {
        Panel(Tone.LOW) {
            Text(if (s.week) "Apps this week" else "Apps", style = MaterialTheme.typography.titleSmall)
            if (v.apps.isEmpty()) Body("No app time here.") else AppRows(v.apps) { tabs.openApp(it, s) }
        }
    })
}

@Composable
internal fun AppDetailScreen(model: AppController, s: Screen.AppDetail) = Page {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = model::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
        Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    s.error?.let { Error(it) }
    val w = s.week
    if (w == null) {
        if (s.error == null) Busy()
    } else {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            AppTile(s.appId, s.name, size = 56.dp)
            Column {
                Text(Insights.fmtMinutes(w.total), style = MaterialTheme.typography.headlineMedium)
                Small("this week")
            }
        }
        TwoPane({
            Panel(Tone.LOW) {
                Text("Through the week", style = MaterialTheme.typography.titleSmall)
                BarChart(w.bars, w.bars.flatMap { b -> b.segments.map { it.deviceId } + b.missing.map { it.deviceId } }.distinct())
            }
        }, {
            Panel(Tone.LOW, padding = 8.dp) {
                ListRow(
                    "This week", support = "${Insights.fmtDelta(w.vsLastWeek)} on last week",
                    lead = { Icon(Icons.Rounded.DateRange, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                ListRow(
                    "A day", support = "about ${Insights.fmtMinutes(w.perDay)} a day",
                    lead = { Icon(OlsIcons.TrendUp, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                w.peak?.let {
                    ListRow(
                        "Busiest 90 minutes", support = "${it.from} to ${it.to}",
                        lead = { Icon(OlsIcons.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    )
                }
            }
        })
    }
}

// ---- Reminders ----

@Composable
internal fun RemindersScreen(model: AppController, s: Screen.Reminders) {
    val tabs = model.tabs ?: return
    Box(Modifier.fillMaxSize()) {
        Page {
            ScreenTitle("Reminders")
            s.note?.let { Body(it) }
            s.error?.let { Error(it) }
            val rows = s.rows
            if (rows == null) {
                if (s.error == null) Busy()
                return@Page
            }
            s.next?.let { next ->
                Panel(Tone.PRIMARY) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Icon(Icons.Rounded.Notifications, contentDescription = null)
                        Column {
                            Text(next, style = MaterialTheme.typography.titleSmall)
                            s.quiet?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                }
            }
            TwoPane({
                if (rows.isEmpty()) Body("No reminders yet. Add one, or start with one of the reminders below.")
                else Panel(Tone.LOW, padding = 8.dp) {
                    rows.forEach { r ->
                        androidx.compose.runtime.key(r.reminder.id) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { tabs.edit(r.reminder) }.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Tile(if (r.reminder.on) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest) {
                                    Text(r.reminder.icon, style = MaterialTheme.typography.titleMedium)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(r.reminder.title, style = MaterialTheme.typography.bodyLarge)
                                    Small(r.trigger)
                                    // "Done 3 times today" is the badge's; otherwise "Next at 15:00" / "Off"
                                    if (r.done == 0) Small(r.today)
                                }
                                if (r.done > 0) Badge("Done ${r.done}")
                                Switch(
                                    checked = r.reminder.on,
                                    onCheckedChange = { tabs.setOn(r.reminder, it) },
                                    modifier = Modifier.semantics { contentDescription = "${r.reminder.title} on" },
                                )
                            }
                        }
                    }
                }
            }, {
                if (s.addable.isNotEmpty()) {
                    SubHead("Start with one of these")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        s.addable.forEach { r ->
                            androidx.compose.material3.AssistChip(
                                onClick = { tabs.edit(r, new = true) },
                                label = { Text("${r.icon} ${r.title}") },
                                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }
                Small("Clock reminders show on this ${Device.word}; screen-use reminders show while you're using it.")
                // the zone the times above and the alarms are in
                s.timezone?.let { Small(zoneLine(it, s.timezoneSet)) }
            })
            // room for the button over the last line (FAB 56 + 16 + 16)
            Box(Modifier.height(88.dp))
        }
        ExtendedFloatingActionButton(
            onClick = { tabs.edit(null) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
            text = { Text("New reminder") },
        )
    }
}

/** "Reminder times follow Asia/Kolkata." (Settings' wording). */
internal fun zoneLine(zone: String, set: Boolean) = "Reminder times follow $zone${if (set) "" else " (not chosen yet)"}."

@Composable
internal fun EditReminderScreen(model: AppController, s: Screen.EditReminder) = Page {
    val tabs = model.tabs ?: return@Page
    var f by remember(s.id, s.form) { mutableStateOf(s.form) }
    // close + title + Save in one bar; Save is Busy while it works
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = model::back, enabled = !s.busy) { Icon(Icons.Rounded.Close, contentDescription = "Close") }
        Text(
            if (s.id == null) "New reminder" else f.title.ifBlank { "Edit reminder" },
            Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (s.busy) Busy() else TextButton(onClick = { tabs.saveReminder(s, f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Save", fontWeight = FontWeight.SemiBold) }
    }
    Support("Choose when it appears and what it says.")
    OutlinedTextField(f.title, { f = f.copy(title = it.take(80)) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true, isError = "title" in s.errors)
    s.errors["title"]?.let { Error(it) }
    OutlinedTextField(f.message, { f = f.copy(message = it.take(200)) }, Modifier.fillMaxWidth(), label = { Text("Message") })
    SubHead("Icon")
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
    SubHead("When should it remind you?")
    // Every / At times (both by the clock) / After use (after screen time)
    val mode = when {
        f.screen -> 2
        f.every == null -> 1
        else -> 0
    }
    Segmented(listOf(0 to "Every", 1 to "At times", 2 to "After use"), mode) { m ->
        f = when (m) {
            0 -> f.copy(screen = false, every = f.every ?: 60)
            1 -> f.copy(screen = false, every = null, at = f.at.ifEmpty { listOf("09:00") })
            else -> f.copy(screen = true)
        }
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
        Small("Sync is off, so it counts this ${Device.word}'s time only.")
    } else if (f.every != null) {
        Small("Every")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ReminderForm.withCurrent(ReminderForm.EVERY, f.every ?: 60).forEach { n ->
                Choice(if (n % 60 == 0 && n >= 120) "${n / 60} hours" else "$n min", f.every == n) { f = f.copy(every = n) }
            }
        }
    } else {
        f.at.forEachIndexed { k, t ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(t, { v -> f = f.copy(at = f.at.mapIndexed { j, x -> if (j == k) v.take(5) else x }) }, Modifier.weight(1f), label = { Text("Time ${k + 1} (HH:MM)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                TextButton(onClick = { f = f.copy(at = f.at.filterIndexed { j, _ -> j != k }) }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove") }
            }
        }
        Secondary("Add a time") { f = f.copy(at = f.at + "09:00") }
        s.errors["at"]?.let { Error(it) }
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
    SubHead("Days")
    val names = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        names.forEachIndexed { k, day ->
            val on = f.days[k]
            Box(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .let {
                        if (on) it.background(MaterialTheme.colorScheme.secondaryContainer)
                        else it.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    }
                    .clickable(role = Role.Checkbox) { f = f.copy(days = f.days.mapIndexed { j, d -> if (j == k) !d else d }) }
                    .semantics { contentDescription = day; stateDescription = if (on) "On" else "Off" },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    day.take(1), style = MaterialTheme.typography.labelLarge,
                    color = if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    s.errors["days"]?.let { Error(it) }
    // no device list here (the account's devices aren't read): a reminder's devices are kept as they are
    Panel(Tone.LOW, padding = 8.dp) {
        SwitchRow("Show a Done button", f.markDone, support = "And count it on Home") { f = f.copy(markDone = it) }
        SwitchRow("On", f.on) { f = f.copy(on = it) }
    }
    s.error?.let { Error(it) }
    if (!s.busy && s.id != null) {
        var sure by rememberSaveable(s.id) { mutableStateOf(false) }
        if (!sure) {
            TextButton(onClick = { sure = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                Text("  Delete reminder", color = MaterialTheme.colorScheme.error)
            }
        } else {
            Error("Delete \"${f.title}\"?")
            Secondary("Delete it") { tabs.deleteReminder(s) }
            TextButton(onClick = { sure = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Keep it") }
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

/** Opens [url] in the browser; no browser (or one that refuses) goes to [none], never a crash. */
private fun openWeb(context: Context, url: String, none: () -> Unit) {
    val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
    try {
        context.startActivity(i)
    } catch (e: ActivityNotFoundException) {
        none()
    } catch (e: SecurityException) {
        none()
    }
}

/** A Settings row that opens a web page. */
@Composable
private fun WebRow(title: String, support: String, lead: ImageVector, onClick: () -> Unit) = ListRow(
    title, support = support, onClick = onClick,
    lead = { Icon(lead, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    trailing = { Icon(OlsIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) },
)

/** Whether this app's Usage Access is on (read again when the screen comes back from system settings). */
private fun usageAccessOn(context: Context): Boolean = try {
    val ops = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
    ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName) ==
        android.app.AppOpsManager.MODE_ALLOWED
} catch (e: Exception) {
    false
}

@Composable
internal fun SettingsScreen(model: AppController, s: Screen.Settings) = Page {
    val tabs = model.tabs ?: return@Page
    val context = LocalContext.current
    ScreenTitle("Settings")
    // a result ("Deleted.", "You're signed in.") is read out by TalkBack, as an error is
    s.note?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge) }
    s.error?.let { Error(it) }
    val v = s.view
    if (v == null) {
        if (s.error == null) Busy()
        return@Page
    }
    TwoPane({
        SubHead("Appearance")
        val mode by ThemeChoice.mode.collectAsStateWithLifecycle()
        Segmented(ThemeMode.entries.map { it to it.label }, mode) { ThemeChoice.setMode(context, it) }
        Support("Light unless you choose dark. \"Same as ${Device.word}\" follows the ${Device.word}'s own dark setting.")

        if (!Device.tv) {
            SubHead("Notifications")
            Panel(Tone.LOW, padding = 8.dp) {
                val allowed = ReminderNotifier.canShow(context)
                ListRow(
                    if (allowed) "Notification settings" else "Turn on notifications",
                    support = if (allowed) "Reminders can show on this ${Device.word}." else "Notifications are off for My Digital Wellbeing, so reminders can't show on this ${Device.word}.",
                    onClick = { openNotificationSettings(context) },
                    lead = { Icon(Icons.Rounded.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                    trailing = { Icon(OlsIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) },
                )
                val quietOn = v.quiet.from != null && v.quiet.to != null
                SwitchRow(
                    "Quiet hours", quietOn,
                    support = if (quietOn) "${v.quiet.from} to ${v.quiet.to}: no reminders between these times." else "Off",
                    lead = { Icon(OlsIcons.Moon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                ) { on -> if (!s.busy) { if (on) tabs.saveQuietHours("22:00", "07:00") else tabs.saveQuietHours("", "") } }
                if (quietOn) {
                    var from by rememberSaveable(v.quiet) { mutableStateOf(v.quiet.from ?: "") }
                    var to by rememberSaveable(v.quiet) { mutableStateOf(v.quiet.to ?: "") }
                    Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(from, { from = it.take(5) }, Modifier.weight(1f), label = { Text("From") }, placeholder = { Text("22:00") }, singleLine = true)
                        OutlinedTextField(to, { to = it.take(5) }, Modifier.weight(1f), label = { Text("To") }, placeholder = { Text("07:00") }, singleLine = true)
                    }
                    if (!s.busy) Secondary("Save quiet hours") { tabs.saveQuietHours(from, to) }
                }
                ListRow(
                    "Time zone", support = zoneLine(v.timezone, v.timezoneSet),
                    lead = { Icon(OlsIcons.Globe, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                )
                if (v.timezone != v.phoneZone && !s.busy) {
                    FilledTonalButton(onClick = tabs::useThisZone, modifier = Modifier.padding(horizontal = 8.dp).heightIn(min = 48.dp)) {
                        Text("Use this ${Device.word}'s time zone (${v.phoneZone})")
                    }
                }
            }
        }
    }, {
        SubHead("Account & sync")
        Panel(Tone.LOW) {
            v.syncNote?.let { Error(it) }
            if (v.signedIn == null) {
                // the main app holds the sign-in but didn't answer: neither signed out (no Sign in) nor the switch; read
                // again when the app comes to the front. Opening the main app starts it (and lifts an auto-start block)
                Body(Everyday.ACCOUNT_UNKNOWN)
                if (!s.busy) Primary("Open OneLifeStack", onClick = model::signIn)
            } else if (!v.signedIn) {
                // sync needs the account: the main app's sign-in when it is installed, else this app's own
                Body(s.syncText)
                if (v.holder) {
                    Body(Everyday.SIGN_IN_IN_MAIN_APP)
                    if (!s.busy) Primary("Open OneLifeStack", onClick = model::signIn)
                } else if (!model.signInAvailable) {
                    // a beta with no accounts host: the design's disabled switch, saying so
                    ListRow(
                        "Sync with your account", support = AppController.SIGN_IN_NOT_IN_BUILD,
                        lead = { Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        trailing = { Switch(checked = false, onCheckedChange = null, enabled = false) },
                    )
                } else {
                    Body("Sign in with your OneLifeStack account to turn sync on.")
                    if (!s.busy) Primary("Sign in", onClick = model::signIn)
                }
            } else {
                // the switch never turns sync on by itself: it first shows what sync keeps on the server
                SwitchRow("Sync", v.syncOn || s.syncAsk) { on -> if (!s.busy) model.syncSwitch(on) }
                Body(s.syncText)
                if (s.syncAsk && !s.busy) {
                    Primary("Turn sync on", onClick = model::syncConfirm)
                    TextButton(onClick = model::syncCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text("Not now") }
                }
            }
        }

        if (v.signedIn == true && v.family) {
            Panel(Tone.LOW, padding = 8.dp) {
                WebRow(Family.TITLE, "Open your family page in the browser.", Icons.Rounded.Person) {
                    openWeb(context, Family.link(BuildConfig.SERVER_URL), tabs::familyNoBrowser)
                }
            }
        }

        SubHead("Data")
        Panel(Tone.LOW, padding = 8.dp) {
            var usageOn by remember { mutableStateOf(usageAccessOn(context)) }
            androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { usageOn = usageAccessOn(context) }
            ListRow(
                "Usage Access", support = if (usageOn) "On" else "Off: time on this ${Device.word} isn't being counted",
                onClick = { openUsageAccess(context) },
                lead = { Icon(OlsIcons.Hourglass, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                trailing = { Icon(OlsIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp)) },
            )
            // what the privacy copy promises: delete all of it at any time, here, sync on or off. Signed out, unknown, or
            // refused as unlinked with nothing erased: this phone's copy only, and it says so
            if (!s.busy && !s.syncAsk) {
                if (v.signedIn != true || s.localDelete) DeleteRow(model, s, Everyday.DELETE_LOCAL, Everyday.DELETE_LOCAL_ASK)
                else DeleteRow(model, s, Everyday.DELETE, Everyday.DELETE_ASK)
            }
        }

        SubHead("About")
        Panel(Tone.LOW, padding = 8.dp) {
            ListRow("My Digital Wellbeing", support = "Version ${v.version}")
            WebRow(Links.PRIVACY_TITLE, "What is kept, where, and for how long.", OlsIcons.Globe) {
                openWeb(context, Links.PRIVACY) { tabs.linkNoBrowser(Links.PRIVACY) }
            }
            // only with an account, and only in a build that has an accounts host to open
            if (v.signedIn == true && model.signInAvailable) {
                val page = Links.account(BuildConfig.ACCOUNTS_URL)
                WebRow(Links.DELETE_ACCOUNT_TITLE, Links.DELETE_ACCOUNT_SUPPORT, Icons.Rounded.Person) {
                    openWeb(context, page) { tabs.linkNoBrowser(page) }
                }
            }
        }
    })
    if (s.busy) Busy()
}

/** Data's delete, in the error colour: [label], then [ask] with its confirm once tapped. */
@Composable
private fun DeleteRow(model: AppController, s: Screen.Settings, label: String, ask: String) {
    if (!s.deleteAsk) {
        ListRow(
            label, titleColor = MaterialTheme.colorScheme.error, onClick = model::deleteAsk,
            lead = { IconTile(Icons.Rounded.Delete, MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer) },
        )
    } else {
        Box(Modifier.padding(8.dp)) { DeleteAsk(ask, onConfirm = model::deleteConfirm, onKeep = model::deleteCancel) }
    }
}

/**
 * What a delete deletes, then "Keep it" and its confirm side by side (#40 item 14: "Keep it" under the confirm was past
 * the bottom of the screen); at a large font they wrap.
 */
@Composable
internal fun DeleteAsk(ask: String, onConfirm: () -> Unit, onKeep: () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Error(ask)
    val keep = remember { FocusRequester() }
    RemoteStartsAt(keep)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onKeep, modifier = Modifier.focusRequester(keep).heightIn(min = 48.dp)) { Text(Everyday.DELETE_KEEP) }
        OutlinedButton(onClick = onConfirm, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(Everyday.DELETE_CONFIRM, color = MaterialTheme.colorScheme.error)
        }
    }
}

/** The side bar of a wide window: the same four tabs, the same icons. */
@Composable
internal fun TabRail(current: Tab, onPick: (Tab) -> Unit) = NavigationRail(Modifier.testTag(TAB_RAIL_TAG)) {
    val here = remember { FocusRequester() }
    Column(
        Modifier.remoteEnters(here).fillMaxHeight().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        for (t in Tab.shown) {
            NavigationRailItem(
                selected = t == current,
                onClick = { onPick(t) },
                modifier = if (t == current) Modifier.focusRequester(here) else Modifier,
                icon = { Icon(tabIcon(t, t == current), contentDescription = null) },
                label = { TabLabel(t.label) },
            )
        }
    }
}

internal const val TAB_RAIL_TAG = "tab-rail"

/** The tabs (a bar below, or a rail at the side where [Frame] has one) around a centred page. */
@Composable
internal fun WithTabBar(screen: Screen, model: AppController, content: @Composable () -> Unit) = BoxWithConstraints {
    val frame = Frame.of(maxWidth.value, maxHeight.value)
    // an app's own page hides the bar on a phone; the rail stays beside it, so the page doesn't jump sideways
    val tab = screen.tab?.takeIf { screen !is Screen.EditReminder && (frame.rail || screen !is Screen.AppDetail) }
    // a form and the first steps stay one column: their lines would only get too long to read
    val twoPane = frame.twoPane && screen.tab != null && screen !is Screen.EditReminder
    val bar = tab != null && !frame.rail
    // the first steps keep their button near what it answers, not at the foot of a tall tablet
    val steps = frame.rail && screen is Screen.Onboard
    Row {
        if (tab != null && frame.rail) TabRail(tab, model::goTab)
        // the tab bar draws under the gesture bar itself (its own insets); a screen without one keeps clear of it
        Column(Modifier.weight(1f)) {
            Box(
                Modifier.weight(1f).fillMaxWidth().let { if (!bar) it.navigationBarsPadding() else it },
                contentAlignment = if (steps) Alignment.Center else Alignment.TopCenter,
            ) {
                CompositionLocalProvider(LocalTwoPane provides twoPane) {
                    Box(Modifier.widthIn(max = if (twoPane) 1200.dp else 640.dp).heightIn(max = if (steps) 720.dp else Dp.Unspecified)) { content() }
                }
            }
            if (bar) TabBar(tab!!, model::goTab)
        }
    }
}
