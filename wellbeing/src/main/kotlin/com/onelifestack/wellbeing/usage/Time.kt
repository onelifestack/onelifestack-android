package com.onelifestack.wellbeing.usage

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** `usage_hour` (RECORDS.md): `hourStart` is the start of the UTC hour, `seconds` an integer 0..3600. */
object Hours {
    const val HOUR_MS = 3_600_000L

    fun startOf(t: Long): Long = Math.floorDiv(t, HOUR_MS) * HOUR_MS

    /**
     * The whole seconds [start] until [end] spent in each UTC hour. Each piece counts the whole-second marks it
     * crosses (`end/1000 - start/1000`), so the pieces of one session add up exactly to the session's seconds and
     * pieces of many sessions in one hour never pass 3600.
     */
    fun split(start: Long, end: Long): Map<Long, Int> {
        val out = LinkedHashMap<Long, Int>()
        var t = start
        while (t < end) {
            val h = startOf(t)
            val stop = minOf(end, h + HOUR_MS)
            val s = (Math.floorDiv(stop, 1000L) - Math.floorDiv(t, 1000L)).toInt()
            if (s > 0) out[h] = (out[h] ?: 0) + s
            t = stop
        }
        return out
    }
}

/**
 * Which time zone the phone was in, from when: a day is the local date in the zone in force at that instant, so a
 * session across midnight, or across a change of zone, splits where the person's own day did.
 */
data class ZoneLog(val entries: List<Pair<Long, String>>) {
    init {
        require(entries.isNotEmpty())
    }

    fun zoneAt(t: Long): ZoneId = ZoneId.of((entries.lastOrNull { it.first <= t } ?: entries.first()).second)

    fun dayOf(t: Long): LocalDate = Instant.ofEpochMilli(t).atZone(zoneAt(t)).toLocalDate()

    /** The zone seen [at]; a new entry only when it differs. */
    fun seen(at: Long, zone: String): ZoneLog =
        if (entries.last().second == zone) this else ZoneLog(entries + (at to zone))

    /** Entries before [t] no longer needed, except the one in force at [t]. */
    fun prunedBefore(t: Long): ZoneLog {
        val keepFrom = entries.indexOfLast { it.first <= t }.coerceAtLeast(0)
        return ZoneLog(entries.drop(keepFrom))
    }

    /** Milliseconds of [start]..[end] in each local day. */
    fun splitDays(start: Long, end: Long): Map<LocalDate, Long> {
        val out = LinkedHashMap<LocalDate, Long>()
        var t = start
        while (t < end) {
            val z = zoneAt(t)
            val day = Instant.ofEpochMilli(t).atZone(z).toLocalDate()
            val midnight = day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
            val change = entries.firstOrNull { it.first > t }?.first ?: Long.MAX_VALUE
            val stop = minOf(end, midnight, change)
            out[day] = (out[day] ?: 0L) + (stop - t)
            t = stop
        }
        return out
    }

    /** [day]'s start and end instants (ms), in the zone in force at its start. */
    fun bounds(day: LocalDate, near: Long): Pair<Long, Long> {
        val z = zoneAt(near)
        return day.atStartOfDay(z).toInstant().toEpochMilli() to day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
    }

    companion object {
        fun of(zone: String) = ZoneLog(listOf(Long.MIN_VALUE to zone))
    }
}

object Stretch {
    /** A pause shorter than this keeps a stretch going (a screen-use reminder's default pause, spec 5.5). */
    const val PAUSE_MS = 5 * 60_000L

    /** The longest run of use, any apps, with no pause of [pauseMs] or more. */
    fun longest(spans: List<Pair<Long, Long>>, pauseMs: Long = PAUSE_MS): Long {
        var best = 0L
        var runStart = Long.MIN_VALUE
        var runEnd = Long.MIN_VALUE
        for ((s, e) in spans.sortedBy { it.first }) {
            if (runStart == Long.MIN_VALUE || s - runEnd >= pauseMs) {
                runStart = s
                runEnd = e
            } else {
                runEnd = maxOf(runEnd, e)
            }
            best = maxOf(best, runEnd - runStart)
        }
        return best
    }
}
