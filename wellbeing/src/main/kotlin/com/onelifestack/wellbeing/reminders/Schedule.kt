package com.onelifestack.wellbeing.reminders

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Wall-clock helpers in an IANA time zone: the web's `platform/reminders/schedule.ts`, rule for rule (java.time for
 * Intl). [zoned] keeps the web's own offset arithmetic rather than `LocalDateTime.atZone`, so a time in a repeated
 * autumn hour lands on the same instant on every device.
 */
object Schedule {
    /** [date] "YYYY-MM-DD", [minutes] of the day, [weekday] 0 = Monday. */
    data class Local(val date: String, val minutes: Int, val weekday: Int)

    private val zones = java.util.concurrent.ConcurrentHashMap<String, ZoneId>()
    private fun zone(id: String): ZoneId = zones.getOrPut(id) { ZoneId.of(id) }

    /** Weekday of a "YYYY-MM-DD" date, Monday = 0. */
    fun weekdayOf(date: String): Int = LocalDate.parse(date).dayOfWeek.value - 1

    /** Local date, minute of day and weekday of an instant in [timeZone]. */
    fun local(ms: Long, timeZone: String): Local {
        val t = Instant.ofEpochMilli(ms).atZone(zone(timeZone))
        val date = t.toLocalDate().toString()
        return Local(date, t.hour * 60 + t.minute, t.dayOfWeek.value - 1)
    }

    /** The zone's offset at [ms] (whole seconds, as the web reads it from the formatted fields). */
    private fun offset(ms: Long, timeZone: String): Long =
        zone(timeZone).rules.getOffset(Instant.ofEpochMilli(ms)).totalSeconds * 1000L

    /** The instant of a local date + minute of day in [timeZone] (a time in a DST gap moves forward by the gap). */
    fun zoned(date: String, minutes: Int, timeZone: String): Long {
        val wall = LocalDate.parse(date).toEpochDay() * 86_400_000L + minutes * 60_000L
        val o1 = offset(wall, timeZone)
        val o2 = offset(wall - o1, timeZone)
        if (o2 == o1) return wall - o1
        if (offset(wall - o2, timeZone) == o2) return wall - o2
        return wall - minOf(o1, o2) // in a gap: the same wall time read with the earlier offset
    }

    fun addDays(date: String, n: Int): String = LocalDate.parse(date).plusDays(n.toLong()).toString()

    /** "HH:MM" → minute of day. */
    fun minutesOf(hhmm: String): Int {
        val (h, m) = hhmm.split(":").map { it.toInt() }
        return h * 60 + m
    }

    /** Minute of day → "HH:MM". */
    fun hhmm(minutes: Int): String = "%02d:%02d".format((minutes / 60) % 24, minutes % 60)

    /** `from` ≤ t < `until` (quiet hours); a window with until ≤ from runs over midnight; from = until is the whole day. */
    fun inWindow(t: Int, from: String, until: String): Boolean {
        val f = minutesOf(from)
        val u = minutesOf(until)
        if (f == u) return true
        return if (f < u) t >= f && t < u else t >= f || t < u
    }

    /** A reminder's active hours: `from` ≤ t ≤ `until` (the end included); until < from runs over midnight. */
    fun inActive(t: Int, from: String, until: String): Boolean {
        val f = minutesOf(from)
        val u = minutesOf(until)
        if (f == u) return true
        return if (f < u) t in f..u else t >= f || t <= u
    }

    /** Inside a reminder's active days and hours? The day that counts is the day the window started. */
    fun activeAt(days: List<Boolean>, from: String, until: String, ms: Long, timeZone: String): Boolean {
        val l = local(ms, timeZone)
        if (!inActive(l.minutes, from, until)) return false
        val f = minutesOf(from)
        val startedYesterday = f > minutesOf(until) && l.minutes < f
        return days[if (startedYesterday) (l.weekday + 6) % 7 else l.weekday]
    }

    /** Quiet hours need both ends; an empty pair means none. */
    fun inQuiet(t: Int, quiet: QuietHours): Boolean {
        val from = quiet.from
        val to = quiet.to
        if (from.isNullOrEmpty() || to.isNullOrEmpty() || from == to) return false
        return inWindow(t, from, to)
    }
}

/** `settings.quietHours` (`{from?, to?}`, "HH:MM"). */
data class QuietHours(val from: String? = null, val to: String? = null)
