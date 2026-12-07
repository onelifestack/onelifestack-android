package com.onelifestack.android.ui

import com.onelifestack.android.insights.Bar
import com.onelifestack.android.insights.DeviceState
import com.onelifestack.android.insights.DeviceStatus
import com.onelifestack.android.insights.Filter
import com.onelifestack.android.insights.Hour
import com.onelifestack.android.insights.Insights
import com.onelifestack.android.insights.Range
import com.onelifestack.android.insights.Ranges
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.reminders.Labels
import com.onelifestack.android.reminders.Schedule
import com.onelifestack.android.sync.AccountSettings
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The five tabs of a signed-in phone (the canvas's Android pages). */
enum class Tab(val label: String) {
    HOME("Home"), TIME("Screen time"), REMINDERS("Reminders"), DEVICES("Devices"), SETTINGS("Settings");

    companion object {
        /** The bar's tabs: without Screen time and Reminders once My Digital Well Being took them over. */
        fun shown(handedOver: Boolean): List<Tab> = if (handedOver) entries - setOf(TIME, REMINDERS) else entries
    }
}

/** Every synced row the screens read for a window of time. */
data class UsageRows(
    val hours: List<UsageHourRec> = emptyList(),
    val sessions: List<SessionRec> = emptyList(),
    val apps: List<AppRec> = emptyList(),
    val devices: List<DeviceRec> = emptyList(),
) {
    val hourList get() = hours.map(Hour::of)
    val appMap get() = apps.associateBy { it.appId }
}

/** A device as the charts name and colour it. */
data class DeviceShare(val id: String, val name: String, val kind: String, val minutes: Double)

/** Statuses of the account's devices: the server's list joined with each one's synced `device_meta`. */
fun statuses(views: List<DeviceView>?, meta: List<DeviceRec>, self: String?, now: Long): List<DeviceStatus> {
    if (views == null) {
        // offline: the synced device_meta only, so nothing is called missing on a guess
        return meta.map { DeviceStatus(it.deviceId, it.name, it.kind, if (it.deviceId == self) DeviceState.HERE else DeviceState.SYNCING, it.usageUntil, null) }
    }
    val m = meta.associateBy { it.deviceId }
    return views.filter { it.live || it.current }.map { v ->
        Insights.deviceStatus(v.id, v.name, v.kind, v.sync, Insights.parseInstant(v.lastSeenAt), v.current || v.id == self, m[v.id], now)
    }
}

fun kindLabel(kind: String) = when (kind) {
    "android" -> "phone"
    "desktop" -> "computer"
    else -> "browser"
}

fun clock(ms: Long, tz: String): String = Schedule.hhmm(Schedule.local(ms, tz).minutes)

// ---- Home ----

data class HomeSummary(
    val dateLine: String,
    val greeting: String,
    val total: Double,
    /** "About the usual", "38 min less than usual". */
    val vsUsual: String,
    val split: List<DeviceShare>,
    /** "Your Laptop hasn't synced since 14:05, so today's computer time stops there." */
    val stale: List<String>,
    val top: List<Insights.AppRow>,
    /** "Drink water next at 15:00 in 20 minutes", or "Nothing coming up in the next day." */
    val next: String,
    /** (label, count) of the reminders that count Done: "water ×6". */
    val done: List<Pair<String, Int>>,
    val noUsage: Boolean,
    val pickups: Long?,
    val longest: Double,
)

object HomeModel {
    private val DATE = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)

    fun greeting(hour: Int, name: String): String {
        val g = when {
            hour < 12 -> "Good morning"
            hour < 18 -> "Good afternoon"
            else -> "Good evening"
        }
        return if (name.isBlank()) g else "$g, ${name.trim()}"
    }

    /** The canvas's short labels for the starters; a custom reminder keeps its own title. */
    fun doneLabel(title: String, n: Int) = when (title) {
        "Drink water" -> "water"
        "Take a break" -> "breaks"
        "Go for a walk" -> if (n == 0) "walks so far" else "walks"
        else -> title
    }

    fun build(
        now: Long,
        settings: AccountSettings,
        rows: UsageRows,
        devices: List<DeviceStatus>,
        reminders: List<Reminder>,
        events: List<EventRec>,
        next: Pair<String, Long>?,
    ): HomeSummary {
        val tz = settings.timezone
        val today = Ranges.dateIn(now, tz)
        val day = Ranges.dayRange(today, tz)
        val hours = rows.hourList
        val t = Insights.totals(hours, day, Filter(), rows.appMap)
        val delta = Insights.vsUsual(hours, today, tz, now)
        val names = devices.associate { it.id to it } + rows.devices.filter { d -> devices.none { it.id == d.deviceId } }
            .associate { it.deviceId to DeviceStatus(it.deviceId, it.name, it.kind, DeviceState.SYNCING, it.usageUntil, null) }
        val split = names.values.filter { it.kind != "web" || (t.byDevice[it.id] ?: 0.0) > 0 }
            .map { DeviceShare(it.id, it.name, it.kind, t.byDevice[it.id] ?: 0.0) }
        val stale = devices.filter { it.kind != "web" && (it.status == DeviceState.BEHIND || it.status == DeviceState.MISSING) }.map { d ->
            d.usageUntil?.let { "Your ${d.name} hasn't synced since ${clock(it, tz)}, so today's ${kindLabel(d.kind)} time stops there." }
                ?: "Your ${d.name} hasn't synced yet, so today's ${kindLabel(d.kind)} time isn't here."
        }
        val nextR = next?.let { n -> reminders.firstOrNull { it.id == n.first } }
        val nextText = if (next != null && nextR != null) {
            val mins = maxOf(0L, Math.round((next.second - now) / 60_000.0))
            "${nextR.title} next at ${clock(next.second, tz)}, in $mins ${if (mins == 1L) "minute" else "minutes"}"
        } else {
            "Nothing coming up in the next day."
        }
        val todays = events.filter { it.at >= day.start && it.at < day.end }
        val done = reminders.filter { it.on && it.markDone }.take(3).map { r ->
            val n = todays.count { it.reminderId == r.id && it.action == "done" }
            doneLabel(r.title, n) to n
        }
        return HomeSummary(
            dateLine = Instant.ofEpochMilli(now).atZone(ZoneId.of(tz)).format(DATE),
            greeting = greeting(Instant.ofEpochMilli(now).atZone(ZoneId.of(tz)).hour, settings.displayName),
            total = t.total,
            vsUsual = if (delta == 0L) "About the usual" else "${Insights.fmtShort(Math.abs(delta).toDouble())} ${if (delta < 0) "less" else "more"} than usual",
            split = split,
            stale = stale,
            top = Insights.appRows(hours, rows.appMap, day, Filter(), Insights.Prev.AVG7, tz).take(5),
            next = nextText,
            done = done,
            noUsage = rows.hours.isEmpty(),
            pickups = Insights.pickups(rows.devices, today),
            longest = Insights.longestStretch(rows.sessions, Range(day.start, minOf(day.end, now))),
        )
    }
}

// ---- Screen time ----

data class TimeView(
    val title: String,
    val total: Double,
    val bars: List<Bar>,
    val devices: List<DeviceShare>,
    val apps: List<Insights.AppRow>,
    val pickups: Long?,
    val longest: Double,
    val anyMissing: Boolean,
)

object TimeModel {
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)

    /** The days of [week] or the day [date], every device stacked, missing devices hatched; [filter] by device. */
    fun build(now: Long, tz: String, date: String, week: Boolean, filter: Filter, rows: UsageRows, devices: List<DeviceStatus>): TimeView {
        val range = if (week) Ranges.weekRange(date, tz) else Ranges.dayRange(date, tz)
        val hours = rows.hourList
        val input = Insights.BarInput(hours, rows.appMap, devices, date, tz, now, filter)
        val bars = if (week) Insights.weekBars(input) else Insights.dayBars(input)
        val t = Insights.totals(hours, range, filter, rows.appMap)
        val known = devices.associateBy { it.id }
        val shares = t.byDevice.map { (id, m) ->
            val d = known[id] ?: rows.devices.firstOrNull { it.deviceId == id }?.let { DeviceStatus(it.deviceId, it.name, it.kind, DeviceState.SYNCING, it.usageUntil, null) }
            DeviceShare(id, d?.name ?: "Another device", d?.kind ?: "", m)
        }.sortedByDescending { it.minutes }
        val sessions = rows.sessions.filter { filter.device == null || it.deviceId == filter.device }
        val pick = if (week) {
            Ranges.weekDates(date).mapNotNull { Insights.pickups(rows.devices.filter { filter.device == null || it.deviceId == filter.device }, it) }
                .takeIf { it.isNotEmpty() }?.sum()
        } else {
            Insights.pickups(rows.devices.filter { filter.device == null || it.deviceId == filter.device }, date)
        }
        val title = if (week) {
            val ds = Ranges.weekDates(date)
            "${java.time.LocalDate.parse(ds.first()).format(DAY)} – ${java.time.LocalDate.parse(ds.last()).format(DAY)}"
        } else if (date == Ranges.dateIn(now, tz)) {
            "Today"
        } else {
            java.time.LocalDate.parse(date).format(DAY)
        }
        return TimeView(
            title, t.total, bars, shares,
            Insights.appRows(hours, rows.appMap, range, filter, if (week) Insights.Prev.LAST_WEEK else Insights.Prev.AVG7, tz),
            pick, Insights.longestStretch(sessions, Range(range.start, minOf(range.end, now))), bars.any { it.missing.isNotEmpty() },
        )
    }

    /** The window the screen needs: 8 weeks back covers the 7-day averages and last week's trend. */
    fun window(date: String, tz: String): Range {
        val w = Ranges.weekRange(date, tz)
        return Range(w.start - 15 * Ranges.DAY, w.end)
    }
}

// ---- Data & privacy: export ----

/**
 * Everything this phone holds for the account, as readable JSON (the person's own copy): usage hours, sessions, apps,
 * devices, reminders, reminder events and settings, with the RECORDS.md field names. No keys, no tokens.
 */
object DataExport {
    fun text(email: String, exportedAt: Long, rows: UsageRows, snap: com.onelifestack.android.reminders.ReminderRunner.Snapshot): String {
        val o = org.json.JSONObject()
        o.put("account", email)
        o.put("exportedAt", Instant.ofEpochMilli(exportedAt).toString())
        o.put("usageHours", org.json.JSONArray(rows.hours.map { org.json.JSONObject().put("deviceId", it.deviceId).put("appId", it.appId).put("hourStart", it.hourStart).put("seconds", it.seconds) }))
        o.put("sessions", org.json.JSONArray(rows.sessions.map { org.json.JSONObject().put("id", it.id).put("deviceId", it.deviceId).put("appId", it.appId).put("start", it.start).put("end", it.end) }))
        o.put("apps", org.json.JSONArray(rows.apps.map { org.json.JSONObject().put("appId", it.appId).put("name", it.name).put("category", it.category) }))
        o.put("devices", org.json.JSONArray(rows.devices.map { org.json.JSONObject().put("deviceId", it.deviceId).put("name", it.name).put("kind", it.kind) }))
        o.put("reminders", org.json.JSONArray(snap.reminders.map { org.json.JSONObject(com.onelifestack.android.onboarding.ReminderJson.write(it)) }))
        o.put("reminderEvents", org.json.JSONArray(snap.events.map { org.json.JSONObject().put("reminderId", it.reminderId).put("deviceId", it.deviceId).put("slot", it.slot).put("action", it.action).put("at", it.at) }))
        val q = snap.settings.quietHours
        o.put("settings", org.json.JSONObject().put("timezone", snap.settings.timezone).put("displayName", snap.settings.displayName)
            .put("quietHours", org.json.JSONObject().apply { q.from?.let { put("from", it) }; q.to?.let { put("to", it) } }))
        return o.toString(2)
    }

    fun fileName(exportedAt: Long) = "OneLifeStack data ${Instant.ofEpochMilli(exportedAt).toString().take(10)}.json"
}

// ---- Reminders ----

data class ReminderRow(val reminder: Reminder, val trigger: String, val today: String)

object RemindersModel {
    fun rows(reminders: List<Reminder>, events: List<EventRec>, upcoming: Map<String, Long>, now: Long, tz: String): List<ReminderRow> =
        reminders.map { r -> ReminderRow(r, Labels.triggerLabel(r), Labels.todayLine(r, events, upcoming[r.id], now, tz)) }

    /** Starters not on this account (never added, or deleted): offered under "Add a starter". */
    fun addable(reminders: List<Reminder>) = com.onelifestack.android.onboarding.Starters.ALL.filter { s -> reminders.none { it.id == s.id } }
}

/** The reminder editor's form: the web's `ReminderEditPage` fields and checks. */
data class ReminderForm(
    val title: String = "",
    val message: String = "",
    val icon: String = "🔔",
    val screen: Boolean = false,
    val every: Int? = 60,
    val at: List<String> = emptyList(),
    val after: Int = 50,
    val pause: Int = 5,
    val from: String = "09:00",
    val until: String = "18:00",
    val days: List<Boolean> = List(7) { true },
    val devices: List<String>? = null,
    val markDone: Boolean = true,
    val on: Boolean = true,
) {
    /**
     * "At set times": the times are their own hours (the web's fix for app#775). From/Until are hidden, not checked,
     * and saved as all day, so a time outside the old 09:00–18:00 default still fires.
     */
    val setTimes get() = !screen && every == null

    fun validate(): Map<String, String> {
        val bad = LinkedHashMap<String, String>()
        if (title.isBlank()) bad["title"] = "Give it a title"
        if (!setTimes && !AccountSettings.isTime(from)) bad["from"] = "Use a time like 09:00"
        if (!setTimes && !AccountSettings.isTime(until)) bad["until"] = "Use a time like 18:00"
        if (!screen && every == null) {
            when {
                at.isEmpty() -> bad["at"] = "Add at least one time"
                at.any { !AccountSettings.isTime(it) } -> bad["at"] = "Fill in every time"
                at.toSet().size != at.size -> bad["at"] = "Each time can be there once"
            }
        }
        if (days.none { it }) bad["days"] = "Pick at least one day"
        if (devices != null && devices.isEmpty()) bad["devices"] = "Pick at least one device"
        return bad
    }

    /** What Save writes: set times are all day (`00:00`–`00:00`), whatever From/Until held. */
    fun toReminder(id: String) = saved(id).let { if (setTimes) it.copy(from = ALL_DAY, until = ALL_DAY) else it }

    /**
     * The reminder exactly as this form holds it, From/Until included even when hidden. The editor diffs a save
     * against `start.saved(id)` (the values on the account), so a set-times reminder saved with narrow hours sends
     * `from`/`until` and is widened.
     */
    fun saved(id: String) = Reminder(
        id, title.trim(), message, icon,
        if (screen) Reminder.Trigger.Screen(after, pause) else Reminder.Trigger.Clock(every, if (every == null) at else emptyList()),
        days, from, until, devices, markDone, on,
    )

    /** A device box ticked or unticked; all ticked is `null` (every device, new ones too). */
    fun toggleDevice(all: List<String>, id: String, on: Boolean): ReminderForm {
        val now = LinkedHashSet(devices ?: all)
        if (on) now += id else now -= id
        return copy(devices = if (all.all { it in now }) null else now.toList())
    }

    companion object {
        /** From the same time to the same time: all day. */
        const val ALL_DAY = "00:00"
        val ICONS = listOf("🔔", "💧", "🧘", "🚶", "👀", "🍎", "💊", "📖", "🌿", "😴")
        val AFTER = listOf(20, 30, 50, 60, 90)
        val PAUSE = listOf(3, 5, 10)
        val EVERY = listOf(30, 60, 120)

        fun of(r: Reminder) = when (val t = r.trigger) {
            is Reminder.Trigger.Clock -> ReminderForm(r.title, r.message, r.icon, false, t.every, t.at, from = r.from, until = r.until, days = r.days, devices = r.devices, markDone = r.markDone, on = r.on)
            is Reminder.Trigger.Screen -> ReminderForm(r.title, r.message, r.icon, true, after = t.after, pause = t.pause, from = r.from, until = r.until, days = r.days, devices = r.devices, markDone = r.markDone, on = r.on)
        }

        /** The presets, plus the saved value when it isn't one of them (so opening a reminder never changes it). */
        fun withCurrent(presets: List<Int>, v: Int) = if (v in presets) presets else (presets + v).sorted()
    }
}
