package com.onelifestack.wellbeing.reminders

import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.core.sync.EventRec

/** The web's `platform/reminders/labels.ts`: the reminder list's two lines. */
object Labels {
    private val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    fun daysLabel(days: List<Boolean>): String? {
        val key = days.joinToString("") { if (it) "1" else "0" }
        if (key == "1111111") return null
        if (key == "1111100") return "weekdays"
        if (key == "0000011") return "weekends"
        val names = DAY_NAMES.filterIndexed { i, _ -> days[i] }
        return if (names.isNotEmpty()) names.joinToString(", ") else "no days"
    }

    /** "09:00" → "9", "08:30" → "8:30" (for the compact "9–19" hours). */
    private fun shortTime(t: String): String {
        val (h, m) = t.split(":")
        return if (m == "00") h.toInt().toString() else "${h.toInt()}:$m"
    }

    /** "Every 60 min · 9–19", "After 50 min on screens", "15:00 · weekdays". */
    fun triggerLabel(r: Reminder): String {
        val parts = ArrayList<String>()
        when (val t = r.trigger) {
            is Reminder.Trigger.Screen -> parts += "After ${t.after} min on screens"
            is Reminder.Trigger.Clock -> if (t.every != null && t.every != 0) {
                parts += "Every ${t.every} min"
                if (r.from != r.until) parts += "${shortTime(r.from)}–${shortTime(r.until)}"
            } else {
                parts += t.at.joinToString(", ")
            }
        }
        daysLabel(r.days)?.let { parts += it }
        return parts.joinToString(" · ")
    }

    /** "Done 6 times today" (done events of the account's today), else "Next at 15:00", else "Off" or "Nothing more today". */
    fun todayLine(r: Reminder, events: List<EventRec>, nextAt: Long?, now: Long, timeZone: String): String {
        if (!r.on) return "Off"
        val today = Schedule.local(now, timeZone).date
        val slots = events.filter { it.reminderId == r.id && it.action == "done" && Schedule.local(it.at, timeZone).date == today }
            .map { it.slot }.toSet()
        if (slots.size == 1) return "Done once today"
        if (slots.size > 1) return "Done ${slots.size} times today"
        if (nextAt != null) return "Next at ${Schedule.hhmm(Schedule.local(nextAt, timeZone).minutes)}"
        return "Nothing more today"
    }

    /** Done count today per reminder (Home's "water ×6"). */
    fun doneToday(events: List<EventRec>, now: Long, timeZone: String): Map<String, Int> {
        val today = Schedule.local(now, timeZone).date
        return events.filter { it.action == "done" && Schedule.local(it.at, timeZone).date == today }
            .groupBy { it.reminderId }.mapValues { (_, e) -> e.map { it.slot }.toSet().size }
    }
}
