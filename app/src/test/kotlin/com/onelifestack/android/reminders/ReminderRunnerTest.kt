package com.onelifestack.android.reminders

import com.onelifestack.android.contract.DataKey
import com.onelifestack.android.contract.JsonObject
import com.onelifestack.android.contract.JsonString
import com.onelifestack.android.contract.Presence
import com.onelifestack.android.net.PresenceItem
import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.sync.AccountSettings
import com.onelifestack.android.sync.DeviceRec
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.MemoryLocalStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The phone's reminder host over the in-memory store: fired, announce, notify, arm, and the three actions. */
class ReminderRunnerTest {
    private fun at(hh: Int, mm: Int, ss: Int = 0) = LocalDateTime.of(2026, 12, 1, hh, mm, ss).toInstant(ZoneOffset.UTC).toEpochMilli()

    private val me = "phone-1"
    private val db = MemoryLocalStore()
    private var t = at(10, 0, 30)
    private var screen = false
    private var sync = true
    private var presence = emptyList<PresenceItem>()
    private val shown = ArrayList<Due>()
    private val armed = ArrayList<Long?>()
    private val announced = ArrayList<Presence>()
    private var changes = 0
    private val key = DataKey.derive(ByteArray(16) { it.toByte() })
    private var deviceId: String? = me
    private var notifyFails = false
    private var canShow = true
    /** The network, swappable: a test makes it slow or dead. */
    private var fetch: suspend () -> List<PresenceItem> = { presence }
    private var send: suspend (Presence) -> Unit = { announced += it }

    private val runner = ReminderRunner(
        store = { db }, self = { deviceId }, now = { t }, screenInUse = { screen }, syncOn = { sync }, canShow = { canShow },
        fetchPresence = { fetch() }, announce = { send(it) }, dataKey = { key },
        notify = { if (notifyFails) throw IllegalStateException("no channel"); shown += it },
        arm = { armed += it }, changed = { onChanged() },
    )
    private var onChanged: () -> Unit = { changes++ }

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
        assertEquals(1, queued("reminder_event").size) // goes out with the next sync round
        assertEquals(1, changes)
        assertEquals(at(11, 0), armed.last())
        assertEquals(listOf("starter-water|2026-12-01@10:00"), announced.map { it.fired })
    }

    @Test fun aSecondTickNeverShowsTheSameSlotAgain() = runTest {
        runner.tick()
        t = at(10, 1)
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(1, shown.size)
    }

    @Test fun doneWritesADoneEventThatSyncs() = runTest {
        runner.tick()
        t = at(10, 2)
        assertTrue(runner.act("starter-water", "2026-12-01@10:00", "done"))
        val e = events("done").single()
        assertEquals("starter-water|2026-12-01@10:00|$me|done|${at(10, 2)}", e.id)
        assertEquals(2, queued("reminder_event").size)
        assertEquals("the queued change carries the event's id (ReminderProofTest looks it up so)", e.id, queued("reminder_event").last().id)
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

    @Test fun aDesktopInUseTakesItAndThePhoneShowsNothing() = runTest {
        db.putDevice(DeviceRec("desk-1", "Laptop", "desktop", null, "ok", null, "h"))
        presence = listOf(PresenceItem("desk-1", Presence.seal(key, "desk-1", Presence("active", at(9, 0), at(10, 0), null)), null))
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(0, events("fired").size)
    }

    @Test fun aPingFromADeviceNotInTheAccountOrSealedWithAnotherKeyIsLeftOut() = runTest {
        val other = DataKey.derive(ByteArray(16) { 9 })
        db.putDevice(DeviceRec("desk-2", "Old", "desktop", null, "ok", null, "h"))
        presence = listOf(
            PresenceItem("stranger", Presence.seal(key, "stranger", Presence("active", at(9, 0), at(10, 0), null)), null),
            PresenceItem("desk-2", Presence.seal(other, "desk-2", Presence("active", at(9, 0), at(10, 0), null)), null),
        )
        assertEquals(1, runner.tick().size)
    }

    @Test fun aFiredEventSyncedFromAnotherDeviceSuppressesIt() = runTest {
        db.tx { db.addEvent(com.onelifestack.android.sync.EventRec("x", "starter-water", "desk-1", "2026-12-01@10:00", "fired", at(10, 0, 5))) }
        assertEquals(emptyList<Due>(), runner.tick())
    }

    @Test fun syncOffIgnoresPresenceAndAnnouncesNothing() = runTest {
        sync = false
        db.putDevice(DeviceRec("desk-1", "Laptop", "desktop", null, "ok", null, "h"))
        presence = listOf(PresenceItem("desk-1", Presence.seal(key, "desk-1", Presence("active", at(9, 0), at(10, 0), null)), null))
        assertEquals(1, runner.tick().size)
        assertEquals(emptyList<Presence>(), announced)
    }

    @Test fun theAccountsTimeZoneNamesTheSlot() = runTest {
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

    // ---- the receivers' time budget: no network under the lock (PR #19 review, important 1) ----

    @Test fun doneDoesNotWaitForASlowPresenceFetch() = runTest {
        fetch = { delay(30_000); presence }
        val tick = launch { runner.tick() }
        runCurrent() // the tick is now waiting on the network
        val start = currentTime
        assertTrue(runner.act("starter-water", "2026-12-01@10:00", "done"))
        assertEquals("Done waited on the tick's network call", start, currentTime)
        tick.join()
    }

    @Test fun theNotificationShowsBeforeTheAnnounceWaitsOnTheNetwork() = runTest {
        send = { delay(30_000); announced += it }
        val tick = launch { runner.tick() }
        runCurrent()
        assertEquals(1, events("fired").size)
        assertEquals("shown before the announce returned", 1, shown.size)
        tick.join()
    }

    @Test fun aSlowAnnounceNeitherHoldsTheLockNorTheReceiverForLong() = runTest {
        send = { delay(30_000); announced += it }
        val tick = launch { runner.tick() }
        runCurrent()
        val start = currentTime
        assertTrue(runner.act("starter-water", "2026-12-01@10:00", "done"))
        assertEquals("Done waited on the tick's announce", start, currentTime)
        tick.join()
        assertTrue("the announce is cut short", currentTime < 30_000)
    }

    @Test fun aPresenceFetchThatTimesOutFallsBackToNoPeersAndFiresOnce() = runTest {
        db.putDevice(DeviceRec("desk-1", "Laptop", "desktop", null, "ok", null, "h"))
        // a desktop in use would take it, but its ping arrives far too late to count
        presence = listOf(PresenceItem("desk-1", Presence.seal(key, "desk-1", Presence("active", at(9, 0), at(10, 0), null)), null))
        fetch = { delay(30_000); presence }
        assertEquals(1, runner.tick().size)
        assertTrue("gave up on presence after the short timeout", currentTime < 30_000)
        assertEquals(1, events("fired").size)
        assertEquals(1, shown.size)
        t = at(10, 1)
        fetch = { presence }
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(1, events("fired").size)
    }

    /** The instrumented proof's inputs (ReminderProofTest), pinned here where they run on every build. */
    private fun proofReminder(): String {
        db.tx { db.allFields(com.onelifestack.android.sync.FieldTable.REMINDER).forEach { (id, _) -> Own.reminder(db, me, id, mapOf("on" to com.onelifestack.android.contract.JsonBool(false)), at(8, 0)) } }
        val r = com.onelifestack.android.onboarding.Reminder(
            "proof-drink", "Drink water", "Time for a glass of water.", "💧",
            com.onelifestack.android.onboarding.Reminder.Trigger.Clock(null, listOf("10:00")),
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

    @Test fun theProofsPeerPingThatJustShowedTheSlotKeepsItOffThePhone() = runTest {
        val id = proofReminder()
        db.putDevice(DeviceRec("desk-1", "Laptop", "desktop", null, "ok", null, "h"))
        presence = listOf(PresenceItem("desk-1", Presence.seal(key, "desk-1", Presence("idle", null, t, Engine.firedKey(id, "2026-12-01@10:00"))), null))
        assertEquals(emptyList<Due>(), runner.tick())
        assertEquals(0, events("fired").size)
    }

    /**
     * PR #21 review, minor 1: three slots due together with an announce that hangs must not take 3 x 3 s (with the
     * presence fetch, past the ~10 s `goAsync` budget). The announces run side by side under one 3 s timeout, and the
     * sync round is still planned after them.
     */
    @Test fun threeDueSlotsWithAHangingAnnounceFinishInAboutThreeSeconds() = runTest {
        for (id in listOf("water-2", "water-3")) {
            val r = Starters.ALL.first { it.id == "starter-water" }.copy(id = id)
            db.tx { Own.reminder(db, me, id, SyncedReminders.fieldsOf(r), at(8, 0)) }
        }
        var announcing = 0
        send = { announcing++; delay(60_000); announced += it }
        var announcesStartedBeforeChanged = -1
        onChanged = { changes++; announcesStartedBeforeChanged = announcing }
        val d = runner.tick()
        assertEquals(3, d.size)
        assertEquals(3, shown.size)
        assertTrue("took ${currentTime} ms", currentTime in ReminderRunner.NET_TIMEOUT_MS..ReminderRunner.NET_TIMEOUT_MS + 500)
        assertEquals(3, announcesStartedBeforeChanged)
        assertEquals(1, changes)
    }

    /**
     * Review of the PR #19 fixes, minor 3: the check inside the sync-soon job plans a sync round, which REPLACEs (so
     * cancels) that very job; the announce must already be out by then.
     */
    @Test fun theSyncRoundACheckPlansDoesNotCancelItsOwnAnnounce() = runTest {
        var job: kotlinx.coroutines.Job? = null
        onChanged = { changes++; job?.cancel() } // WorkManager's REPLACE stops the running worker
        send = { delay(10); announced += it }
        job = launch { runner.tick() }
        job.join()
        assertEquals(1, shown.size)
        assertEquals(listOf("starter-water|2026-12-01@10:00"), announced.map { it.fired })
        assertEquals(1, changes)
    }
}
