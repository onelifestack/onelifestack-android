package com.onelifestack.wellbeing.insights

import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.core.contract.Categories
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/*
 * What the Home, Screen time and app screens show, from the synced rows of every device: the web's
 * `platform/insights/` (ranges.ts, bars.ts, status.ts, apps.ts), rule for rule, in pure Kotlin (java.time for Intl).
 * Minutes are `seconds / 60` at read time (RECORDS.md). "Missing" devices are hatched, never counted as zero.
 */

data class Range(val start: Long, val end: Long)

/** One usage hour as the insights read it. */
data class Hour(val deviceId: String, val appId: String, val hourStart: Long, val minutes: Double) {
    companion object {
        fun of(r: UsageHourRec) = Hour(r.deviceId, r.appId, r.hourStart, r.seconds / 60.0)
    }
}

data class Filter(val device: String? = null, val category: String? = null)

data class Segment(val deviceId: String, val minutes: Double)

data class Bar(val label: String, val segments: List<Segment>, val missing: List<Segment>) {
    val total get() = segments.sumOf { it.minutes }
}

enum class DeviceState { HERE, SYNCING, BEHIND, PAUSED, MISSING }

data class DeviceStatus(
    val id: String,
    val name: String,
    val kind: String,
    val status: DeviceState,
    val usageUntil: Long?,
    val lastSeenAt: Long?,
)

object Ranges {
    const val MIN = 60_000L
    const val HOUR = 3_600_000L
    const val DAY = 86_400_000L

    private fun zone(tz: String) = ZoneId.of(tz)

    /** The instant at which the local wall clock of [tz] reads [date] + [minutes] after midnight. */
    fun localToUtc(date: String, minutes: Int, tz: String): Long =
        LocalDate.parse(date).atTime(LocalTime.MIDNIGHT).plusMinutes(minutes.toLong()).atZone(zone(tz)).toInstant().toEpochMilli()

    fun addDays(date: String, n: Int): String = LocalDate.parse(date).plusDays(n.toLong()).toString()

    /** The calendar date in [tz] at [ts]: "today" is the account's, not UTC's. */
    fun dateIn(ts: Long, tz: String): String = Instant.ofEpochMilli(ts).atZone(zone(tz)).toLocalDate().toString()

    /** 0 = Monday … 6 = Sunday. */
    fun weekdayIndex(date: String): Int = LocalDate.parse(date).dayOfWeek.value - 1

    fun dayRange(date: String, tz: String) = Range(localToUtc(date, 0, tz), localToUtc(addDays(date, 1), 0, tz))

    /** Monday 00:00 to the next Monday 00:00 of the week containing [date]. */
    fun weekRange(date: String, tz: String): Range {
        val monday = addDays(date, -weekdayIndex(date))
        return Range(localToUtc(monday, 0, tz), localToUtc(addDays(monday, 7), 0, tz))
    }

    fun weekDates(date: String): List<String> {
        val monday = addDays(date, -weekdayIndex(date))
        return (0 until 7).map { addDays(monday, it) }
    }

    fun minuteOfDay(ts: Long, tz: String): Int = Instant.ofEpochMilli(ts).atZone(zone(tz)).let { it.hour * 60 + it.minute }

    /** The same local wall-clock time [k] days earlier (DST-safe). */
    fun shiftLocalDays(ts: Long, k: Int, tz: String): Long = localToUtc(addDays(dateIn(ts, tz), -k), minuteOfDay(ts, tz), tz)
}

object Insights {
    val WEEK_LABELS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    fun categoryOf(appId: String, meta: AppRec?): String = meta?.category ?: Categories.of(appId)

    /**
     * Which app an id belongs to: its name, trimmed and lowercased; no name, its id (web fix/st-small-three). The
     * desktop records one product's programs apart, and the phone and the PC have two ids for the same app.
     */
    fun appKey(appId: String, meta: AppRec?): String = meta?.name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: appId

    /**
     * Every id of the app [appId] belongs to (itself included): what the app's page covers. [seen] are the ids of the
     * hours and sessions read: one with no `app_meta` (its key is its id) is found there, not in [apps].
     */
    fun sameApp(appId: String, apps: Map<String, AppRec>, seen: Iterable<String> = emptyList()): Set<String> {
        val key = appKey(appId, apps[appId])
        return sortedSetOf(appId).apply { (apps.keys + seen).forEach { id -> if (appKey(id, apps[id]) == key) add(id) } }
    }

    private fun matcher(apps: Map<String, AppRec>, filter: Filter, appIds: Set<String>? = null): (Hour) -> Boolean = { h ->
        (filter.device == null || h.deviceId == filter.device) &&
            (filter.category == null || categoryOf(h.appId, apps[h.appId]) == filter.category) &&
            (appIds == null || h.appId in appIds)
    }

    private fun sumByDevice(hours: List<Hour>, r: Range, keep: (Hour) -> Boolean): Map<String, Double> {
        val out = LinkedHashMap<String, Double>()
        for (h in hours) if (h.hourStart >= r.start && h.hourStart < r.end && keep(h)) out[h.deviceId] = (out[h.deviceId] ?: 0.0) + h.minutes
        return out
    }

    // ---- device status ----

    fun deviceStatus(
        id: String, name: String, kind: String, sync: Boolean, lastSeenAt: Long?, current: Boolean, meta: DeviceRec?, now: Long,
    ): DeviceStatus {
        val usageUntil = meta?.usageUntil
        val status = when {
            current -> DeviceState.HERE
            kind == "web" || meta?.tracking == "none" -> DeviceState.SYNCING // records no usage: nothing to be missing
            !sync -> DeviceState.PAUSED
            usageUntil == null || lastSeenAt == null || now - lastSeenAt > Ranges.DAY || meta.tracking == "no_access" -> DeviceState.MISSING
            now - usageUntil > 60 * Ranges.MIN -> DeviceState.BEHIND
            else -> DeviceState.SYNCING
        }
        return DeviceStatus(id, name, kind, status, usageUntil, lastSeenAt)
    }

    /** ISO-8601 text from the server, or null. */
    fun parseInstant(s: String?): Long? = s?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    // ---- bars ----

    data class BarInput(
        val hours: List<Hour>,
        val apps: Map<String, AppRec>,
        val devices: List<DeviceStatus>,
        val date: String,
        val tz: String,
        val now: Long,
        val filter: Filter = Filter(),
    )

    private fun build(labels: List<String>, ranges: List<Range>, shift: (Int, Int) -> Range, i: BarInput, keep: (Hour) -> Boolean): List<Bar> {
        val absent = i.devices.filter {
            it.kind != "web" && (it.status == DeviceState.MISSING || it.status == DeviceState.PAUSED) && (i.filter.device == null || i.filter.device == it.id)
        }
        return ranges.mapIndexed { idx, r ->
            val segments = sumByDevice(i.hours, r, keep).filter { it.value > 0 }.toSortedMap().map { (d, m) -> Segment(d, m) }
            val missing = ArrayList<Segment>()
            for (d in absent) {
                // usageUntil null (never sent usage): missing from the start of the range
                if (r.start < (d.usageUntil ?: Long.MIN_VALUE) || r.start >= i.now) continue
                var sum = 0.0
                for (k in 1..7) sum += sumByDevice(i.hours, shift(idx, k), keep)[d.id] ?: 0.0
                missing += Segment(d.id, sum / 7) // 0 when there is no history: still hatched
            }
            Bar(labels[idx], segments, missing)
        }
    }

    fun dayBucketRanges(date: String, tz: String): List<Range> {
        val day = Ranges.dayRange(date, tz)
        val edges = ArrayList<Long>()
        for (b in 0 until 12) edges += maxOf(day.start, edges.lastOrNull() ?: day.start, Ranges.localToUtc(date, b * 120, tz))
        edges += day.end
        return (0 until 12).map { Range(edges[it], edges[it + 1]) }
    }

    /** Two-hour bars of a day, trimmed to where there is use but always 6–22. */
    fun dayBars(i: BarInput): List<Bar> {
        val ranges = dayBucketRanges(i.date, i.tz)
        val keep = matcher(i.apps, i.filter)
        val shift = { idx: Int, k: Int -> dayBucketRanges(Ranges.addDays(i.date, -k), i.tz)[idx] }
        val labels = ranges.indices.map { b -> "${b * 2}–${b * 2 + 2}" }
        val bars = build(labels, ranges, shift, i, keep)
        val filled = { b: Bar -> b.segments.isNotEmpty() } // hatching alone does not widen the chart
        // today before 06:00: the chart starts where the time is now, not at 6–8 (#40 item 7)
        val nowBar = ranges.indexOfFirst { i.now >= it.start && i.now < it.end }.takeIf { it in 0 until 3 } ?: 3
        var lo = bars.indexOfFirst(filled)
        if (lo < 0) return bars.subList(nowBar, 11)
        var hi = bars.size - 1
        while (!filled(bars[hi])) hi--
        lo = minOf(lo, nowBar)
        hi = maxOf(hi, 10)
        return bars.subList(lo, hi + 1)
    }

    fun weekBars(i: BarInput, appIds: Set<String>? = null): List<Bar> {
        val dates = Ranges.weekDates(i.date)
        val ranges = dates.map { Ranges.dayRange(it, i.tz) }
        val keep = matcher(i.apps, i.filter, appIds)
        val shift = { idx: Int, k: Int -> Ranges.dayRange(Ranges.addDays(dates[idx], -k), i.tz) }
        return build(WEEK_LABELS, ranges, shift, i, keep)
    }

    // ---- totals, apps, stretch, pickups ----

    data class Totals(val total: Double, val byDevice: Map<String, Double>)

    fun totals(hours: List<Hour>, range: Range, filter: Filter, apps: Map<String, AppRec>): Totals {
        val by = sumByDevice(hours, range, matcher(apps, filter))
        return Totals(by.values.sum(), by)
    }

    /**
     * Minutes of [date] so far minus the usual ([usualSoFar]: the average, up to the same local time, of the previous
     * 7 days that have time; none, the usual is 0).
     */
    fun vsUsual(hours: List<Hour>, date: String, tz: String, now: Long): Long {
        val day = Ranges.dayRange(date, tz)
        val clock = Ranges.minuteOfDay(now, tz)
        val cutoff = if (now >= day.end) day.end else minOf(day.end, Ranges.localToUtc(date, clock, tz))
        val today = sumByDevice(hours, Range(day.start, cutoff)) { true }.values.sum()
        return Math.round(today - (usualSoFar(hours, date, tz, now) ?: 0.0))
    }

    /** How many of [ranges] have any time counted (any device, any app): what a "usual" averages over (at least 1). */
    private fun daysWithTime(hours: List<Hour>, ranges: List<Range>): Int =
        maxOf(1, ranges.count { r -> hours.any { it.hourStart >= r.start && it.hourStart < r.end } })

    /**
     * The average, up to the same local time, of those of the previous 7 days that have any time counted (a phone
     * with two days of history is compared with those two); null when none has (a fresh install: no usual, #40 item 9).
     */
    fun usualSoFar(hours: List<Hour>, date: String, tz: String, now: Long): Double? {
        val day = Ranges.dayRange(date, tz)
        val clock = Ranges.minuteOfDay(now, tz)
        var prev = 0.0
        var days = 0
        for (k in 1..7) {
            val d = Ranges.addDays(date, -k)
            val r = Ranges.dayRange(d, tz)
            if (hours.none { it.hourStart >= r.start && it.hourStart < r.end }) continue
            days++
            val cutoff = if (now >= day.end) r.end else minOf(r.end, Ranges.localToUtc(d, clock, tz))
            prev += sumByDevice(hours, Range(r.start, cutoff)) { true }.values.sum()
        }
        return if (days > 0) prev / days else null
    }

    data class AppRow(val appId: String, val name: String, val category: String, val minutes: Double, val devices: List<String>, val trend: Double)

    enum class Prev { AVG7, LAST_WEEK }

    private class AppSum {
        val byId = HashMap<String, Double>()
        val devices = sortedSetOf<String>()
        var minutes = 0.0
    }

    /**
     * Per-app minutes in [range], biggest first; trend against the 7 periods before or the same period last week.
     * One row per app name ([appKey]): it sums every id under the key, its id is the one with the most minutes (ties:
     * the smallest id), its devices the union. The filters apply per hour record, before grouping.
     */
    fun appRows(hours: List<Hour>, apps: Map<String, AppRec>, range: Range, filter: Filter, prev: Prev, tz: String): List<AppRow> {
        val keep = matcher(apps, filter)
        fun earlier(k: Int) = Range(Ranges.shiftLocalDays(range.start, k, tz), Ranges.shiftLocalDays(range.end, k, tz))
        val prevRanges = if (prev == Prev.LAST_WEEK) listOf(earlier(7)) else (1..7).map(::earlier)
        val cur = LinkedHashMap<String, AppSum>()
        val before = HashMap<String, Double>()
        for (h in hours) {
            if (!keep(h)) continue
            val key = appKey(h.appId, apps[h.appId])
            if (h.hourStart >= range.start && h.hourStart < range.end) {
                val e = cur.getOrPut(key, ::AppSum)
                e.minutes += h.minutes
                e.byId[h.appId] = (e.byId[h.appId] ?: 0.0) + h.minutes
                e.devices += h.deviceId
            } else if (prevRanges.any { h.hourStart >= it.start && h.hourStart < it.end }) {
                before[key] = (before[key] ?: 0.0) + h.minutes
            }
        }
        // the usual: the average of the earlier days that have time, as Home's "than usual" (PR #43 re-review)
        val div = if (prev == Prev.AVG7) daysWithTime(hours, prevRanges) else 1
        return cur.map { (key, e) ->
            val appId = e.byId.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).first().key
            AppRow(appId, apps[appId]?.name?.trim()?.ifEmpty { null } ?: appId, categoryOf(appId, apps[appId]), e.minutes, e.devices.toList(), e.minutes - (before[key] ?: 0.0) / div)
        }.sortedWith(compareByDescending<AppRow> { it.minutes }.thenBy { it.appId })
    }

    /** Longest run of screen time in [range], in minutes; sessions closer than [pauseMin] count as one stretch. */
    fun longestStretch(sessions: List<SessionRec>, range: Range, pauseMin: Int = 5): Double {
        val spans = sessions.map { maxOf(it.start, range.start) to minOf(it.end, range.end) }.filter { it.second > it.first }.sortedBy { it.first }
        var best = 0L
        var cur: LongArray? = null
        for ((s, e) in spans) {
            val c = cur
            if (c != null && s - c[1] <= pauseMin * Ranges.MIN) {
                c[1] = maxOf(c[1], e)
            } else {
                if (c != null) best = maxOf(best, c[1] - c[0])
                cur = longArrayOf(s, e)
            }
        }
        cur?.let { best = maxOf(best, it[1] - it[0]) }
        return best.toDouble() / Ranges.MIN
    }

    /** Pickups on [date], or null when no device sends them (Android only). */
    fun pickups(devices: List<DeviceRec>, date: String): Long? {
        val senders = devices.filter { it.pickups != null }
        return if (senders.isEmpty()) null else senders.sumOf { it.pickups?.get(date) ?: 0L }
    }

    data class Peak(val from: String, val to: String)
    data class AppWeek(val bars: List<Bar>, val total: Double, val vsLastWeek: Double, val perDay: Double, val peak: Peak?)

    private fun hhmm(min: Int) = "%02d:%02d".format(min / 60, min % 60)

    fun appWeek(hours: List<Hour>, sessions: List<SessionRec>, appId: String, date: String, tz: String, devices: List<DeviceStatus> = emptyList(), now: Long? = null): AppWeek =
        appWeek(hours, sessions, setOf(appId), date, tz, devices, now)

    /** The app's week over every id of it ([sameApp]): its bars, its devices, its peak. */
    fun appWeek(hours: List<Hour>, sessions: List<SessionRec>, appIds: Set<String>, date: String, tz: String, devices: List<DeviceStatus> = emptyList(), now: Long? = null): AppWeek {
        val week = Ranges.weekRange(date, tz)
        val input = BarInput(hours, emptyMap(), devices, date, tz, now ?: week.end)
        val keep = matcher(input.apps, input.filter, appIds)
        fun sum(r: Range) = sumByDevice(hours, r, keep).values.sum()
        val total = sum(week)
        val lastWeek = sum(Ranges.weekRange(Ranges.addDays(date, -7), tz))
        val peak = peak(sessions, week, tz, appIds)
        return AppWeek(weekBars(input, appIds), total, total - lastWeek, total / 7, peak)
    }


    /**
     * The busiest 90 minutes of the local day over [range]: session minutes per half hour of the day, then the best 3
     * in a row. [appIds] null: every app. Null when no session falls in the range.
     */
    fun peak(sessions: List<SessionRec>, range: Range, tz: String, appIds: Set<String>? = null): Peak? {
        val bins = DoubleArray(48)
        val step = 30 * Ranges.MIN
        val zone = ZoneId.of(tz)
        for (s in sessions) {
            if (appIds != null && s.appId !in appIds) continue
            var t = maxOf(s.start, range.start)
            val end = minOf(s.end, range.end)
            while (t < end) {
                val off = zone.rules.getOffset(Instant.ofEpochMilli(t)).totalSeconds * 1000L
                val local = t + off
                val next = minOf(end, (Math.floorDiv(local, step) + 1) * step - off)
                val bin = (Math.floorMod(local, Ranges.DAY) / step).toInt()
                bins[bin] += (next - t).toDouble() / Ranges.MIN
                t = next
            }
        }
        var peak: Peak? = null
        var best = 0.0
        for (i in 0 until 46) {
            val v = bins[i] + bins[i + 1] + bins[i + 2]
            if (v > best) {
                best = v
                peak = Peak(hhmm(i * 30), hhmm((i + 3) * 30))
            }
        }
        return peak
    }

    // ---- format ----

    /** "6h 12m", "46m", "0m" (the web's fmtMinutes). */
    fun fmtMinutes(min: Double): String {
        val m = Math.round(min).coerceAtLeast(0)
        return if (m < 60) "${m}m" else "${m / 60}h ${m % 60}m"
    }

    /** "+18m", "−5m", "0m". */
    fun fmtDelta(min: Double): String {
        val m = Math.round(min)
        if (m == 0L) return "0m"
        return (if (m < 0) "−" else "+") + fmtMinutes(Math.abs(m).toDouble())
    }

    /** "38 min" under an hour, else "1h 5m": for "N less than usual". */
    fun fmtShort(min: Double): String {
        val m = Math.round(min)
        return if (m < 60) "$m min" else fmtMinutes(m.toDouble())
    }
}
