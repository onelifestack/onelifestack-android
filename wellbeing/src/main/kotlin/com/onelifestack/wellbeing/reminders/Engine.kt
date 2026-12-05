package com.onelifestack.wellbeing.reminders

import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.Schedule.activeAt
import com.onelifestack.wellbeing.reminders.Schedule.addDays
import com.onelifestack.wellbeing.reminders.Schedule.hhmm
import com.onelifestack.wellbeing.reminders.Schedule.inActive
import com.onelifestack.wellbeing.reminders.Schedule.inQuiet
import com.onelifestack.wellbeing.reminders.Schedule.local
import com.onelifestack.wellbeing.reminders.Schedule.minutesOf
import com.onelifestack.wellbeing.reminders.Schedule.weekdayOf
import com.onelifestack.wellbeing.reminders.Schedule.zoned
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.SessionRec

/** Another device's latest presence ping (opened), with its kind from the device list. */
data class PeerPresence(
    val deviceId: String,
    /** web, android, desktop */
    val kind: String,
    /** active or idle */
    val state: String,
    val inUseSince: Long?,
    val lastInputAt: Long,
    /** `<reminderId>|<slot>` it just showed, or null. */
    val fired: String? = null,
)

data class Self(
    val deviceId: String,
    val inUse: Boolean,
    val inUseSince: Long?,
    /** Breaks ties with peers; when null and in use, it counts as now. */
    val lastInputAt: Long? = null,
)

data class EngineInput(
    val now: Long,
    /** The account's `settings.timezone` (the web's default is "UTC"). */
    val timeZone: String,
    val self: Self,
    val syncOn: Boolean,
    val peers: List<PeerPresence> = emptyList(),
    /** Other devices' sessions (own ones are left out, as on the web: self's use comes from [self] and [selfSpans]). */
    val sessions: List<SessionRec> = emptyList(),
    val reminders: List<Reminder> = emptyList(),
    val events: List<EventRec> = emptyList(),
    val quietHours: QuietHours = QuietHours(),
    /**
     * This phone's own use as spans (its sessions, per app, and the app in front now). Android only: a phone has no
     * presence of its own, so an app switch must not reset its count. The web passes none.
     */
    val selfSpans: List<Pair<Long, Long>> = emptyList(),
)

data class Due(val reminderId: String, val slot: String, val title: String, val message: String, val icon: String, val markDone: Boolean)

/**
 * The reminders engine: the web's `platform/reminders/engine.ts` (spec 5.5, 5.11; RECORDS.md), rule for rule. Pure:
 * time comes in as `now`, the zone as an IANA name. Slots: clock "YYYY-MM-DD@HH:MM" (local), screen use
 * "YYYY-MM-DD@screen:<streak start ms>". [due] is the web's (a browser or desktop host); a phone uses [dueOnPhone].
 */
object Engine {
    const val IN_USE_MS = 120_000L
    const val SNOOZE_MS = 600_000L

    /** A clock slot (or a snoozed slot coming back) fires only this long after its time: no burst after a sleep. */
    const val LATE_MS = 600_000L

    // ---- who is in use ----

    /** The device in use: self or a web/desktop peer, active, input within 2 min; the most recent input wins. */
    fun deviceInUse(input: EngineInput): String? {
        val self = input.self
        var best: String? = null
        var bestAt = Long.MIN_VALUE
        if (self.inUse) {
            best = self.deviceId
            bestAt = self.lastInputAt ?: input.now
        }
        if (!input.syncOn) return best
        for (p in input.peers) {
            if (p.deviceId == self.deviceId || p.kind == "android" || p.state != "active") continue
            if (input.now - p.lastInputAt > IN_USE_MS) continue
            if (p.lastInputAt > bestAt) {
                best = p.deviceId
                bestAt = p.lastInputAt
            }
        }
        return best
    }

    /**
     * Spec 5.11 for a phone: a web or desktop device in use shows it (even with the phone in hand); otherwise the phone,
     * if its screen is in use. Null: nobody in use.
     */
    fun deviceInUseFromPhone(input: EngineInput): String? =
        deviceInUse(input.copy(self = input.self.copy(inUse = false))) ?: input.self.deviceId.takeIf { input.self.inUse }

    /** Start of the continuous-use stretch that reaches now, or null when nobody is in use now. */
    fun stretchStart(input: EngineInput, pauseMin: Int): Long? {
        val now = input.now
        val self = input.self
        if (deviceInUse(input) == null) return null
        val spans = ArrayList<Pair<Long, Long>>()
        if (self.inUse) spans += (self.inUseSince ?: now) to now
        for ((s, e) in input.selfSpans) if (s < now) spans += s to minOf(e, now)
        if (input.syncOn) {
            for (p in input.peers) {
                if (p.deviceId == self.deviceId || p.inUseSince == null) continue
                spans += p.inUseSince to minOf(p.lastInputAt, now)
            }
            for (s in input.sessions) if (s.deviceId != self.deviceId && s.start < now) spans += s.start to minOf(s.end, now)
        }
        val pauseMs = pauseMin * 60_000L
        var cursor = now
        var moved = true
        while (moved) {
            moved = false
            for ((start, end) in spans) {
                if (start < cursor && cursor - end < pauseMs) {
                    cursor = start
                    moved = true
                }
            }
        }
        return cursor
    }

    /** Whole minutes of continuous screen use up to now; 0 when nobody is in use. */
    fun continuousMinutes(input: EngineInput, pauseMin: Int): Long {
        val start = stretchStart(input, pauseMin) ?: return 0
        return Math.floorDiv(input.now - start, 60_000L)
    }

    // ---- slots ----

    private sealed interface SlotState {
        data object Open : SlotState
        data object Closed : SlotState
        data class Snoozed(val until: Long) : SlotState
    }

    private fun slotState(events: List<EventRec>): SlotState {
        if (events.any { it.action == "done" || it.action == "skipped" }) return SlotState.Closed
        val snoozes = events.filter { it.action == "snoozed" }
        if (snoozes.isNotEmpty()) {
            val until = snoozes.maxOf { it.at } + SNOOZE_MS
            return if (events.any { it.action == "fired" && it.at >= until }) SlotState.Closed else SlotState.Snoozed(until)
        }
        return if (events.any { it.action == "fired" }) SlotState.Closed else SlotState.Open
    }

    /** Presence `fired` value for a shown reminder: `<reminderId>|<slot>` (RECORDS.md). */
    fun firedKey(reminderId: String, slot: String) = "$reminderId|$slot"

    /** Did a peer's latest ping (sent at or after [since]) say it just showed this slot? Only with sync on. */
    private fun pinged(input: EngineInput, reminderId: String, slot: String, since: Long): Boolean {
        if (!input.syncOn) return false
        val key = firedKey(reminderId, slot)
        return input.peers.any { it.deviceId != input.self.deviceId && it.fired == key && it.lastInputAt >= since }
    }

    /** Can [slot], whose own time is [at], fire now? */
    private fun fires(input: EngineInput, r: Reminder, events: List<EventRec>, slot: String, at: Long): Boolean {
        val now = input.now
        return when (val st = slotState(events.filter { it.slot == slot })) {
            SlotState.Closed -> false
            is SlotState.Snoozed -> now >= st.until && now < st.until + LATE_MS && !pinged(input, r.id, slot, st.until)
            SlotState.Open -> now >= at && now < at + LATE_MS && !pinged(input, r.id, slot, Long.MIN_VALUE)
        }
    }

    /** On, not deleted (a deleted one never reaches here) and allowed on [deviceId]. */
    private fun allowedHere(r: Reminder, deviceId: String) = r.on && (r.devices == null || deviceId in r.devices)

    private fun clockSlot(at: Long, timeZone: String): String {
        val l = local(at, timeZone)
        return "${l.date}@${hhmm(l.minutes)}"
    }

    /** The clock reminder's slot times whose window starts on local [date] (days, from–until incl., quiet hours). */
    private fun clockTimes(r: Reminder, date: String, input: EngineInput): List<Long> {
        val t = r.trigger as? Reminder.Trigger.Clock ?: return emptyList()
        if (!r.days[weekdayOf(date)]) return emptyList()
        val from = minutesOf(r.from)
        val allDay = from == minutesOf(r.until)
        val last = if (allDay) from + 1439 else from + ((minutesOf(r.until) - from + 1440) % 1440)
        val mins = ArrayList<Int>()
        val every = t.every
        if (every != null && every > 0) {
            var m = from
            while (m <= last) {
                mins += m
                m += every
            }
        } else {
            for (s in t.at) {
                val m = minutesOf(s)
                if (inActive(m, r.from, r.until)) mins += if (m < from) m + 1440 else m
            }
        }
        // Local times in a DST gap move forward and can land on a real slot: one instant, one slot.
        val times = LinkedHashSet(mins.map { m -> zoned(addDays(date, m / 1440), m % 1440, input.timeZone) })
        return times.filter { !inQuiet(local(it, input.timeZone).minutes, input.quietHours) }.sorted()
    }

    /** Only the latest slot at or before now can fire; a snoozed slot comes back on its own timer. */
    private fun clockDue(input: EngineInput, r: Reminder, mine: List<EventRec>): String? {
        val today = local(input.now, input.timeZone).date
        val times = listOf(addDays(today, -1), today).flatMap { clockTimes(r, it, input) }.filter { it <= input.now }.sorted()
        for (i in times.indices.reversed()) {
            val slot = clockSlot(times[i], input.timeZone)
            val latest = i == times.size - 1
            if (!latest && slotState(mine.filter { it.slot == slot }) !is SlotState.Snoozed) continue
            if (fires(input, r, mine, slot, times[i])) return slot
        }
        return null
    }

    private fun screenSlot(base: Long, timeZone: String) = "${local(base, timeZone).date}@screen:$base"

    private data class Next(val slot: String, val at: Long, val snoozed: Boolean)

    /** The open screen-use slot and when it is due (base + after), or a pending snooze; null when nobody is in use. */
    private fun screenNext(input: EngineInput, r: Reminder, mine: List<EventRec>): Next? {
        val t = r.trigger as? Reminder.Trigger.Screen ?: return null
        val start = stretchStart(input, t.pause) ?: return null
        for (slot in LinkedHashSet(mine.map { it.slot })) {
            val st = slotState(mine.filter { it.slot == slot })
            if (st is SlotState.Snoozed && input.now < st.until + LATE_MS) return Next(slot, st.until, true)
        }
        val base = maxOf(start, mine.maxOfOrNull { it.at } ?: Long.MIN_VALUE)
        return Next(screenSlot(base, input.timeZone), base + t.after * 60_000L, false)
    }

    private fun screenDue(input: EngineInput, r: Reminder, mine: List<EventRec>): String? {
        if (!activeAt(r.days, r.from, r.until, input.now, input.timeZone)) return null
        val next = screenNext(input, r, mine) ?: return null
        if (input.now < next.at) return null
        if (next.snoozed) return if (fires(input, r, mine, next.slot, next.at)) next.slot else null
        val st = slotState(mine.filter { it.slot == next.slot })
        return if (st == SlotState.Open && !pinged(input, r.id, next.slot, Long.MIN_VALUE)) next.slot else null
    }

    private fun dueOf(r: Reminder, slot: String) = Due(r.id, slot, r.title, r.message, r.icon, r.markDone)

    // ---- public ----

    /**
     * What a web or desktop host shows now (the web's `due`, unchanged): at most one slot per reminder. Clock: with
     * sync on only the device in use, sync off every host. Screen use: only the device in use.
     */
    fun due(input: EngineInput): List<Due> {
        if (inQuiet(local(input.now, input.timeZone).minutes, input.quietHours)) return emptyList()
        val here = deviceInUse(input) == input.self.deviceId
        return input.reminders.mapNotNull { r ->
            if (!allowedHere(r, input.self.deviceId)) return@mapNotNull null
            val mine = input.events.filter { it.reminderId == r.id }
            val slot = if (r.trigger is Reminder.Trigger.Clock) {
                if (input.syncOn && !here) null else clockDue(input, r, mine)
            } else {
                if (!here) null else screenDue(input, r, mine)
            }
            slot?.let { dueOf(r, it) }
        }
    }

    /**
     * What this phone shows now (spec 5.5 and 5.11): a web or desktop device in use takes every reminder; otherwise
     * clock reminders show here (the phone is the fallback when nobody is in use), and screen-use ones only while
     * this phone is the one in use. Sync off: peers are ignored, clock reminders always show here.
     */
    fun dueOnPhone(input: EngineInput): List<Due> {
        if (inQuiet(local(input.now, input.timeZone).minutes, input.quietHours)) return emptyList()
        val user = deviceInUseFromPhone(input)
        val me = input.self.deviceId
        return input.reminders.mapNotNull { r ->
            if (!allowedHere(r, me)) return@mapNotNull null
            val mine = input.events.filter { it.reminderId == r.id }
            val slot = if (r.trigger is Reminder.Trigger.Clock) {
                if (user != null && user != me) null else clockDue(input, r, mine)
            } else {
                if (user != me) null else screenDue(input, r, mine)
            }
            slot?.let { dueOf(r, it) }
        }
    }

    /** When a reminder is next due (≥ now), ignoring which device will be in use; null when not within the horizon. */
    fun nextAt(input: EngineInput, r: Reminder, horizonMs: Long = 86_400_000L): Long? {
        if (!r.on) return null
        val now = input.now
        val end = now + horizonMs
        val mine = input.events.filter { it.reminderId == r.id }
        if (r.trigger is Reminder.Trigger.Clock) {
            val snoozed = LinkedHashSet(mine.map { it.slot })
                .map { s -> slotState(mine.filter { it.slot == s }) }
                .mapNotNull { st -> if (st is SlotState.Snoozed && now < st.until + LATE_MS) maxOf(now, st.until) else null }
            val today = local(now, input.timeZone).date
            val days = Math.ceil(horizonMs / 86_400_000.0).toInt() + 1
            for (d in -1..days) {
                for (at in clockTimes(r, addDays(today, d), input)) {
                    if (at < now || at > end) continue
                    val slot = clockSlot(at, input.timeZone)
                    if (at == now && slotState(mine.filter { it.slot == slot }) != SlotState.Open) continue
                    return (snoozed + at).min()
                }
            }
            return snoozed.minOrNull()
        }
        val next = screenNext(input, r, mine) ?: return null
        val at = maxOf(now, next.at)
        if (at > end) return null
        return if (activeAt(r.days, r.from, r.until, at, input.timeZone) && !inQuiet(local(at, input.timeZone).minutes, input.quietHours)) at else null
    }

    /** The earliest reminder due next within the horizon, on any device (ignores `devices` and who is in use). */
    fun nextDue(input: EngineInput, horizonMs: Long = 86_400_000L): Pair<String, Long>? {
        var best: Pair<String, Long>? = null
        for (r in input.reminders) {
            val at = nextAt(input, r, horizonMs) ?: continue
            if (best == null || at < best.second) best = r.id to at
        }
        return best
    }
}
