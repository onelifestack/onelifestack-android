package com.onelifestack.wellbeing.reminders

import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The phone's reminder host over the in-memory store: fired, notify, arm, and the three actions. The main app's test
 * (Task 2 copy) without its presence and announce cases: this app has no presence (sync off, no peers).
 */
class ReminderRunnerTest {
    private fun at(hh: Int, mm: Int, ss: Int = 0) = LocalDateTime.of(2026, 12, 1, hh, mm, ss).toInstant(ZoneOffset.UTC).toEpochMilli()

    private val me = "phone-1"
    private val db = MemoryLocalStore()
    private var t = at(10, 0, 30)
    private var screen = false
    private val shown = ArrayList<Due>()
    private val armed = ArrayList<Long?>()
    private var changes = 0
    private var deviceId: String? = me
    private var notifyFails = false
    private var canShow = true

    private val runner = ReminderRunner(
        store = { db }, self = { deviceId }, now = { t }, screenInUse = { screen }, syncOn = { false }, canShow = { canShow },
        notify = { if (notifyFails) throw IllegalStateException("no channel"); shown += it },
        arm = { armed += it }, changed = { changes++ },
    )

    init {
        val water = Starters.ALL.first { it.id == "starter-water" }
        db.tx { Own.reminder(db, me, water.id, SyncedReminders.fieldsOf(water), at(8, 0)) }
        db.outboxRows.clear()
    }

    private fun events(action: String) = db.events.values.filter { it.action == action }
    private fun queued(t: String) = db.outboxRows.values.filter { it.t == t }

    @Test fun aClockSlotWithNobodyInUseShowsOnThePhoneRecordsFiredAndArmsTheNext() = runTest {
        val d = runner.tick()
        assertEquals(listOf("2026-12-01@10:00"), d.map { it.slot })
        assertEquals(d, shown)
        assertEquals(1, events("fired").size)
        assertEquals(me, events("fired").single().deviceId)
        assertEquals(1, queued("reminder_event").size) // this store queues; the app's (NoOutbox) only once the phone has an account device
        assertEquals(1, changes)
        assertEquals(at(11, 0), armed.last())
    }

    @Test fun aSecondTickNeverShowsTheSameSlotAgain() = runTest {
        runner.tick()
        t = at(10, 1)
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(1, shown.size)
    }

    @Test fun doneWritesADoneEvent() = runTest {
        runner.tick()
        t = at(10, 2)
        assertTrue(runner.act("starter-water", "2026-12-01@10:00", "done"))
        val e = events("done").single()
        assertEquals("starter-water|2026-12-01@10:00|$me|done|${at(10, 2)}", e.id)
        assertEquals(2, queued("reminder_event").size)
        assertEquals(e.id, queued("reminder_event").last().id)
        val body = queued("reminder_event").last().body as JsonObject
        assertEquals(JsonString("done"), body["action"])
    }

    @Test fun snoozeArmsTenMinutesLaterAndComesBackThen() = runTest {
        runner.tick()
        t = at(10, 1)
        runner.act("starter-water", "2026-12-01@10:00", "snoozed")
        assertEquals(at(10, 11), armed.last())
        t = at(10, 11)
        assertEquals(listOf("2026-12-01@10:00"), runner.tick().map { it.slot })
    }

    @Test fun skipClosesTheSlot() = runTest {
        runner.tick()
        t = at(10, 1)
        runner.act("starter-water", "2026-12-01@10:00", "skipped")
        t = at(10, 11)
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(1, events("skipped").size)
    }

    @Test fun aFiredEventFromAnotherDeviceSuppressesIt() = runTest {
        db.tx { db.addEvent(com.onelifestack.core.sync.EventRec("x", "starter-water", "desk-1", "2026-12-01@10:00", "fired", at(10, 0, 5))) }
        assertEquals(emptyList<Due>(), runner.tick())
    }

    @Test fun theTimeZoneNamesTheSlot() = runTest {
        db.tx { Own.settings(db, me, mapOf("timezone" to JsonString("Asia/Kolkata")), at(8, 0)) }
        t = LocalDateTime.of(2026, 12, 1, 4, 30, 30).toInstant(ZoneOffset.UTC).toEpochMilli() // 10:00:30 in Kolkata
        assertEquals(listOf("2026-12-01@10:00"), runner.tick().map { it.slot })
    }

    @Test fun quietHoursFromSettingsWin() = runTest {
        db.tx { Own.settings(db, me, mapOf("quietHours" to AccountSettings.quietJson(QuietHours("09:30", "10:30"))), at(8, 0)) }
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(at(11, 0), armed.last())
    }

    @Test fun aNotificationThatFailsStillLeavesTheFiredRecord() = runTest {
        notifyFails = true
        runner.tick()
        assertEquals(1, events("fired").size)
    }

    @Test fun noDeviceIdYetMeansNothingFiresAndNothingIsRecorded() = runTest {
        deviceId = null
        assertEquals(emptyList<Due>(), runner.tick())
        assertFalse(runner.act("starter-water", "2026-12-01@10:00", "done"))
        assertTrue(db.events.isEmpty())
    }

    @Test fun notificationsBlockedMeansNothingFiresSoNoFiredHidesItElsewhere() = runTest {
        canShow = false
        assertEquals(emptyList<Due>(), runner.tick())
        assertTrue(db.events.isEmpty())
        assertEquals(at(11, 0), armed.last())
    }

    @Test fun woken11MinutesLateItShowsNothingAndArmsTheNextSlot() = runTest {
        t = at(10, 11)
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(at(11, 0), armed.last())
    }

    @Test fun aScreenUseReminderShowsOnlyWhileThisPhoneIsInUse() = runTest {
        val brk = Starters.ALL.first { it.id == "starter-break" }
        db.tx { Own.reminder(db, me, brk.id, SyncedReminders.fieldsOf(brk), at(8, 0)) }
        // 55 minutes of this phone's own use, ending now
        db.tx { Own.session(db, com.onelifestack.core.sync.SessionRec("$me|app|${at(9, 5)}", me, "app", at(9, 5), at(10, 0, 30), null), at(10, 0)) }
        screen = false
        assertEquals(listOf("starter-water"), runner.tick().map { it.reminderId })
        screen = true
        t = at(10, 0, 40)
        assertEquals(listOf("starter-break"), runner.tick().map { it.reminderId })
    }

    /** The instrumented proof's inputs (the main app's ReminderProofTest), pinned here too. */
    private fun proofReminder(): String {
        db.tx { db.allFields(com.onelifestack.core.sync.FieldTable.REMINDER).forEach { (id, _) -> Own.reminder(db, me, id, mapOf("on" to com.onelifestack.core.contract.JsonBool(false)), at(8, 0)) } }
        val r = com.onelifestack.wellbeing.onboarding.Reminder(
            "proof-drink", "Drink water", "Time for a glass of water.", "💧",
            com.onelifestack.wellbeing.onboarding.Reminder.Trigger.Clock(null, listOf("10:00")),
            List(7) { true }, "00:00", "00:00", null, markDone = true, on = true,
        )
        db.tx { Own.reminder(db, me, r.id, SyncedReminders.fieldsOf(r), at(9, 59)) }
        return r.id
    }

    @Test fun theProofsClockReminderAtTheCurrentMinuteIsDueWithDone() = runTest {
        val id = proofReminder()
        val d = runner.tick().single()
        assertEquals(id, d.reminderId)
        assertEquals("2026-12-01@10:00", d.slot)
        assertTrue(d.markDone)
    }
}
