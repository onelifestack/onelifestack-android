package com.onelifestack.wellbeing.ui

import com.onelifestack.wellbeing.insights.Bar
import com.onelifestack.wellbeing.insights.DeviceState
import com.onelifestack.wellbeing.insights.DeviceStatus
import com.onelifestack.wellbeing.insights.Filter
import com.onelifestack.wellbeing.insights.Hour
import com.onelifestack.wellbeing.insights.Insights
import com.onelifestack.wellbeing.insights.Range
import com.onelifestack.wellbeing.insights.Ranges
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.Labels
import com.onelifestack.wellbeing.reminders.Schedule
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.wellbeing.usage.Today
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The four tabs (the main app's, without Devices in this version). */
enum class Tab(val label: String) { HOME("Home"), TIME("Screen time"), REMINDERS("Reminders"), SETTINGS("Settings");

    companion object {
        /** The tabs there are here: no Reminders on a TV, which can't show one. */
        val shown: List<Tab> get() = if (Device.tv) entries - REMINDERS else entries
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

/**
 * Statuses of the devices in `device_meta`. No server device list in this version (the main app's "offline" rule):
 * nothing is called missing on a guess.
 */
fun statuses(meta: List<DeviceRec>, self: String?): List<DeviceStatus> =
    meta.map { DeviceStatus(it.deviceId, it.name, it.kind, if (it.deviceId == self) DeviceState.HERE else DeviceState.SYNCING, it.usageUntil, null) }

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
    /** "About the usual", "38 min less than usual"; null with no earlier day to compare with. */
    val vsUsual: String?,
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
    /** Every device in the account's order, so each keeps the colour it has on Screen time. */
    val colorOrder: List<String> = emptyList(),
    /** Minutes on each of the last 7 days, today last (Home's small columns); every device, today as [total]. */
    val last7: List<Double> = emptyList(),
)

object HomeModel {
    /** Home's "Screen time today" with nothing counted and Usage Access off. */
    val NO_USAGE_ACCESS_OFF get() = "No screen time yet. Time on this ${Device.word} is counted once Usage Access is on."

    /** The same with Usage Access on (a new day, or after Delete everything): nothing counted yet, nothing to fix. */
    val NO_USAGE_YET get() = "Nothing counted today yet. Time on this ${Device.word} shows here as you use it."

    /** What Home says for an empty day: Usage Access is named only when it is off. */
    fun noUsageText(usageOff: Boolean): String = if (usageOff) NO_USAGE_ACCESS_OFF else NO_USAGE_YET

    private val DATE = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.UK)

    fun greeting(hour: Int, name: String): String {
        val g = when {
            hour < 5 -> "Good evening" // after midnight it is still night (#40 item 4)
            hour < 12 -> "Good morning"
            hour < 18 -> "Good afternoon"
            else -> "Good evening"
        }
        return if (name.isBlank()) g else "$g, ${name.trim()}"
    }

    /** Home's name for this phone before it has a `device_meta` of its own. */
    val THIS_PHONE get() = "This ${Device.word}"

    private val WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.UK)

    /**
     * When the next reminder is, after "next": "at 15:30, in 90 minutes" up to 90 minutes (across midnight too), then
     * "tomorrow at 00:53", "on Thursday at 09:00", or later today "at 17:20, in about 3 hours" (#40 item 4).
     */
    fun whenNext(now: Long, at: Long, tz: String): String {
        val zone = ZoneId.of(tz)
        val mins = maxOf(0L, Math.round((at - now) / 60_000.0))
        val days = java.time.temporal.ChronoUnit.DAYS.between(
            Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), Instant.ofEpochMilli(at).atZone(zone).toLocalDate(),
        )
        return when {
            // within 90 minutes it says minutes, even across midnight (00:10 at 23:50)
            mins <= 90 -> "at ${clock(at, tz)}, in $mins ${if (mins == 1L) "minute" else "minutes"}"
            days == 1L -> "tomorrow at ${clock(at, tz)}"
            days > 1L -> "on ${Instant.ofEpochMilli(at).atZone(zone).format(WEEKDAY)} at ${clock(at, tz)}"
            else -> "at ${clock(at, tz)}, in about ${Math.round(mins / 60.0)} hours"
        }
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
        /** This phone's device id, for [here]. */
        self: String? = null,
        /** This phone's own count today ("Today on this phone"); null when it wasn't read. */
        here: Today? = null,
    ): HomeSummary {
        val tz = settings.timezone
        val today = Ranges.dateIn(now, tz)
        val day = Ranges.dayRange(today, tz)
        val hours = rows.hourList
        val t = Insights.totals(hours, day, Filter(), rows.appMap)
        // this phone's part is its own count, as "Today on this phone" shows it (whole minutes): the synced hours lag it
        // (the app in front isn't in them until it closes) (#40 items 4, 8, 16)
        val byDevice = LinkedHashMap(t.byDevice)
        // only for Home's own day: a count read before midnight is yesterday's (PR #43 review)
        if (self != null && here != null && here.day.toString() == today) byDevice[self] = (here.totalSeconds / 60).toDouble()
        val total = byDevice.values.sum()
        val usual = Insights.usualSoFar(hours, today, tz, now)
        val names = devices.associate { it.id to it } + rows.devices.filter { d -> devices.none { it.id == d.deviceId } }
            .associate { it.deviceId to DeviceStatus(it.deviceId, it.name, it.kind, DeviceState.SYNCING, it.usageUntil, null) }
        val shares = names.values.map { DeviceShare(it.id, it.name, it.kind, byDevice[it.id] ?: 0.0) } +
            byDevice.filterKeys { it == self && it !in names }.map { (id, m) -> DeviceShare(id, THIS_PHONE, "android", m) }
        // a device with nothing counted today (it would read "0m") is left out (#40 item 2)
        val split = shares.filter { Math.round(it.minutes) > 0 }
        val stale = devices.filter { it.kind != "web" && (it.status == DeviceState.BEHIND || it.status == DeviceState.MISSING) }.map { d ->
            d.usageUntil?.let { "Your ${d.name} hasn't synced since ${clock(it, tz)}, so today's ${kindLabel(d.kind)} time stops there." }
                ?: "Your ${d.name} hasn't synced yet, so today's ${kindLabel(d.kind)} time isn't here."
        }
        val nextR = next?.let { n -> reminders.firstOrNull { it.id == n.first } }
        val nextText = if (next != null && nextR != null) {
            "${nextR.title} next ${whenNext(now, next.second, tz)}"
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
            total = total,
            vsUsual = usual?.let { u ->
                val delta = Math.round(total - u)
                if (delta == 0L) "About the usual" else "${Insights.fmtShort(Math.abs(delta).toDouble())} ${if (delta < 0) "less" else "more"} than usual"
            },
            split = split,
            stale = stale,
            top = Insights.appRows(hours, rows.appMap, day, Filter(), Insights.Prev.AVG7, tz).take(5),
            next = nextText,
            done = done,
            noUsage = Math.round(total) <= 0,
            pickups = Insights.pickups(rows.devices, today),
            // a stretch spans short pauses: never shown longer than the day's total (#40 item 16)
            longest = minOf(Insights.longestStretch(rows.sessions, Range(day.start, minOf(day.end, now))), total),
            colorOrder = names.keys.toList() + byDevice.keys.filter { it !in names },
            last7 = (6 downTo 0).map { k ->
                if (k == 0) total else Insights.totals(hours, Ranges.dayRange(Ranges.addDays(today, -k), tz), Filter(), rows.appMap).total
            },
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
    /** Week only: the average per day (over the days so far) and its change on last week's average; null for a day. */
    val perDay: Double? = null,
    val perDayVsLastWeek: Double? = null,
    /** The busiest 90 minutes of the day over the range (null: no sessions). */
    val peak: Insights.Peak? = null,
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
        val perDay: Double?
        val perDayVs: Double?
        if (week) {
            val today = Ranges.dateIn(now, tz)
            val elapsed = Ranges.weekDates(date).count { it <= today }.let { if (it == 0) 7 else it }
            val last = Insights.totals(hours, Ranges.weekRange(Ranges.addDays(date, -7), tz), filter, rows.appMap).total
            perDay = t.total / elapsed
            perDayVs = perDay - last / 7
        } else {
            perDay = null
            perDayVs = null
        }
        return TimeView(
            title, t.total, bars, shares,
            Insights.appRows(hours, rows.appMap, range, filter, if (week) Insights.Prev.LAST_WEEK else Insights.Prev.AVG7, tz),
            // a stretch spans short pauses: never shown longer than the total (#40 item 16)
            pick, minOf(Insights.longestStretch(sessions, Range(range.start, minOf(range.end, now))), t.total), bars.any { it.missing.isNotEmpty() },
            perDay, perDayVs, Insights.peak(sessions, range, tz),
        )
    }

    /** The window the screen needs: 8 weeks back covers the 7-day averages and last week's trend. */
    fun window(date: String, tz: String): Range {
        val w = Ranges.weekRange(date, tz)
        return Range(w.start - 15 * Ranges.DAY, w.end)
    }
}

// ---- Reminders ----

data class ReminderRow(val reminder: Reminder, val trigger: String, val today: String, val done: Int = 0)

object RemindersModel {
    fun rows(reminders: List<Reminder>, events: List<EventRec>, upcoming: Map<String, Long>, now: Long, tz: String): List<ReminderRow> =
        Labels.doneToday(events, now, tz).let { done ->
            reminders.map { r -> ReminderRow(r, Labels.triggerLabel(r), Labels.todayLine(r, events, upcoming[r.id], now, tz), if (r.markDone) done[r.id] ?: 0 else 0) }
        }

    /** The Reminders card: "Next: Drink water at 19:00, in 26 minutes", or that nothing is coming up. */
    fun nextLine(reminders: List<Reminder>, upcoming: Map<String, Long>, now: Long, tz: String): String {
        val n = upcoming.minByOrNull { it.value }
        val r = n?.let { e -> reminders.firstOrNull { it.id == e.key } }
        return if (n != null && r != null) "Next: ${r.title} ${HomeModel.whenNext(now, n.value, tz)}" else "Nothing coming up in the next day."
    }

    /** Starters not on this account (never added, or deleted): offered under "Add a starter". */
    fun addable(reminders: List<Reminder>) = com.onelifestack.wellbeing.onboarding.Starters.ALL.filter { s -> reminders.none { it.id == s.id } }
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
