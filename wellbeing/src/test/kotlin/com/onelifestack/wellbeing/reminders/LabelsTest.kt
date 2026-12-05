package com.onelifestack.wellbeing.reminders

import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.core.sync.EventRec
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The web's `platform/reminders/labels.test.ts` (onelifestack-app e623dd99), case for case. */
class LabelsTest {
    private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun at(hh: Int, mm: Int, day: Int = 1) = utc(2026, 12, day, hh, mm)
    private fun byId(id: String) = Starters.ALL.first { it.id == "starter-$id" }
    private val now = at(16, 0)
    private val tz = "Europe/London"

    @Test fun theFourStartersWithTheirIconsAndOnOffDefaults() {
        assertEquals(
            listOf(Triple("starter-water", "💧", true), Triple("starter-break", "🧘", true), Triple("starter-walk", "🚶", true), Triple("starter-eyes", "👀", false)),
            Starters.ALL.map { Triple(it.id, it.icon, it.on) },
        )
        assertEquals(Reminder.Trigger.Clock(60, emptyList()), byId("water").trigger)
        assertEquals("09:00" to "19:00", byId("water").from to byId("water").until)
        assertEquals(Reminder.Trigger.Screen(50, 5), byId("break").trigger)
        assertEquals(Reminder.Trigger.Clock(null, listOf("15:00")), byId("walk").trigger)
        assertEquals(listOf(true, true, true, true, true, false, false), byId("walk").days)
        assertEquals(Reminder.Trigger.Screen(20, 5), byId("eyes").trigger)
    }

    @Test fun labelsTheFourStarters() = assertEquals(
        listOf("Every 60 min · 9–19", "After 50 min on screens", "15:00 · weekdays", "After 20 min on screens"),
        Starters.ALL.map(Labels::triggerLabel),
    )

    @Test fun labelsMinutesSeveralTimesAndOtherDays() {
        val w = byId("water")
        assertEquals("Every 60 min · 8:30–18", Labels.triggerLabel(w.copy(from = "08:30", until = "18:00")))
        assertEquals(
            "09:00, 13:30 · weekends",
            Labels.triggerLabel(w.copy(trigger = Reminder.Trigger.Clock(null, listOf("09:00", "13:30")), days = listOf(false, false, false, false, false, true, true))),
        )
        assertEquals("15:00 · Mon, Wed", Labels.triggerLabel(byId("walk").copy(days = listOf(true, false, true, false, false, false, false))))
    }

    private fun ev(action: String, ms: Long, slot: String = "x", reminderId: String = "starter-water") =
        EventRec("$action$ms$slot", reminderId, "d", slot, action, ms)

    @Test fun countsOnlyDoneEventsOfTheAccountsToday() {
        val events = listOf(
            ev("done", at(9, 0), "a"), ev("done", at(10, 1), "b"), ev("skipped", at(11, 0), "c"), ev("fired", at(12, 0), "d"),
            ev("done", utc(2026, 11, 30, 15, 0), "e"), // yesterday
            ev("done", at(13, 0), "f", reminderId = "other"),
        )
        assertEquals("Done 2 times today", Labels.todayLine(byId("water"), events, null, now, tz))
    }

    @Test fun saysOnceForOneNextAtForNoneDoneOffWhenOff() {
        assertEquals("Done once today", Labels.todayLine(byId("water"), listOf(ev("done", at(9, 0))), null, now, tz))
        assertEquals("Next at 15:00", Labels.todayLine(byId("walk"), emptyList(), at(15, 0, 2), now, tz))
        assertEquals("Off", Labels.todayLine(byId("eyes"), emptyList(), null, now, tz))
        assertEquals("Nothing more today", Labels.todayLine(byId("water"), emptyList(), null, now, tz))
    }

    @Test fun usesTheAccountsTimeZoneForTodayAndTheNextTime() {
        // 23:30 UTC Dec 1 is 05:00 Dec 2 in Kolkata: a done at 04:00 UTC Dec 1 is "yesterday" there.
        val k = utc(2026, 12, 1, 23, 30)
        assertEquals("Next at 09:00", Labels.todayLine(byId("water"), listOf(ev("done", utc(2026, 12, 1, 4, 0))), utc(2026, 12, 2, 3, 30), k, "Asia/Kolkata"))
    }
}
