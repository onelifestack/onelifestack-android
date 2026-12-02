package com.onelifestack.android.reminders

import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.sync.EventRec
import com.onelifestack.android.sync.SessionRec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The web's `platform/reminders/engine.test.ts` (onelifestack-app e623dd99, vendored), case for case, against
 * [Engine.due]; then the phone's own rule ([Engine.dueOnPhone], spec 5.11) and its own-use spans.
 * Europe/London in December is UTC+0, so local wall time equals UTC here. Tuesday 2026-12-01.
 */
class EngineTest {
    private fun utc(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi, s).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun at(hh: Int, mm: Int, ss: Int = 0, day: Int = 1) = utc(2026, 12, day, hh, mm, ss)

    private val SELF = "self-dev"
    private fun starter(id: String) = Starters.ALL.first { it.id == "starter-$id" }.copy(on = true)
    private val water = starter("water")
    private val brk = starter("break")
    private val walk = starter("walk")
    private val all7 = List(7) { true }

    private fun input(
        now: Long = at(10, 0, 30),
        timeZone: String = "Europe/London",
        self: Self = Self(SELF, true, at(9, 55)),
        syncOn: Boolean = true,
        peers: List<PeerPresence> = emptyList(),
        sessions: List<SessionRec> = emptyList(),
        reminders: List<Reminder> = listOf(water),
        events: List<EventRec> = emptyList(),
        quietHours: QuietHours = QuietHours(),
        selfSpans: List<Pair<Long, Long>> = emptyList(),
    ) = EngineInput(now, timeZone, self, syncOn, peers, sessions, reminders, events, quietHours, selfSpans)

    private var n = 0
    private fun ev(reminderId: String, slot: String, action: String, atMs: Long, deviceId: String = "other-dev") =
        EventRec("e${++n}", reminderId, deviceId, slot, action, atMs)

    private fun peer(
        deviceId: String = "desk-1",
        kind: String = "desktop",
        state: String = "active",
        inUseSince: Long? = at(9, 0),
        lastInputAt: Long = at(10, 0),
        fired: String? = null,
    ) = PeerPresence(deviceId, kind, state, inUseSince, lastInputAt, fired)

    private fun slots(d: List<Due>) = d.map { it.slot }

    // ---- clock reminders ----

    @Test fun waterAt100030IsDueOnceForThe1000Slot() {
        assertEquals(
            listOf(Due("starter-water", "2026-12-01@10:00", water.title, water.message, "💧", water.markDone)),
            Engine.due(input()),
        )
    }

    @Test fun aSlotMissedByMoreThan10MinDoesNotFire() = assertEquals(emptyList<Due>(), Engine.due(input(now = at(10, 12))))

    @Test fun afterTheActiveHoursNothingFires() =
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(19, 30), self = Self(SELF, true, at(19, 20)))))

    @Test fun aWeekdayOnlyReminderDoesNotFireOnSaturday() {
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(15, 0, 30, 5), reminders = listOf(walk))))
        assertEquals(listOf("2026-12-01@15:00"), slots(Engine.due(input(now = at(15, 0, 30), reminders = listOf(walk)))))
    }

    @Test fun quietHoursWinOverAFixedTimeInsideThem() {
        val late = walk.copy(id = "late", trigger = Reminder.Trigger.Clock(null, listOf("22:30")), days = all7)
        assertEquals(1, Engine.due(input(now = at(22, 30, 30), reminders = listOf(late))).size)
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(22, 30, 30), reminders = listOf(late), quietHours = QuietHours("22:00", "07:00"))))
    }

    @Test fun aLaptopWakingAfterHoursFiresOnlyTheCurrentSlotNoBurst() {
        assertEquals(listOf("2026-12-01@14:00"), slots(Engine.due(input(now = at(14, 3), self = Self(SELF, true, at(14, 2))))))
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(14, 40), self = Self(SELF, true, at(14, 39)))))
    }

    @Test fun aFiredEventFromAnotherDeviceForTheSlotStopsIt() =
        assertEquals(emptyList<Due>(), Engine.due(input(events = listOf(ev("starter-water", "2026-12-01@10:00", "fired", at(10, 0, 5))))))

    @Test fun aPeerPingThatFiredThisRemindersSlotStopsItOneForAnotherReminderDoesNot() {
        val p = peer(state = "idle", lastInputAt = at(9, 50), fired = "starter-water|2026-12-01@10:00")
        assertEquals(emptyList<Due>(), Engine.due(input(peers = listOf(p))))
        val other = peer(state = "idle", lastInputAt = at(9, 50), fired = "custom|2026-12-01@10:00")
        assertEquals(1, Engine.due(input(peers = listOf(other))).size)
        assertEquals("starter-water|2026-12-01@10:00", Engine.firedKey("starter-water", "2026-12-01@10:00"))
    }

    @Test fun doneForTheSlotMeansNotAgainForThatSlot() =
        assertEquals(emptyList<Due>(), Engine.due(input(events = listOf(ev("starter-water", "2026-12-01@10:00", "done", at(10, 0, 10))))))

    @Test fun skippedForTheSlotMeansNotAgainForThatSlot() =
        assertEquals(emptyList<Due>(), Engine.due(input(events = listOf(ev("starter-water", "2026-12-01@10:00", "skipped", at(10, 0, 10))))))

    @Test fun snoozedAt1000IsDueAgainAt1010NotAt1009() {
        val events = listOf(
            ev("starter-water", "2026-12-01@10:00", "fired", at(10, 0), SELF),
            ev("starter-water", "2026-12-01@10:00", "snoozed", at(10, 0), SELF),
        )
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(10, 9), events = events)))
        assertEquals(listOf("2026-12-01@10:00"), slots(Engine.due(input(now = at(10, 10), events = events))))
    }

    @Test fun aDevicesListWithoutThisDeviceNeverShowsHere() =
        assertEquals(emptyList<Due>(), Engine.due(input(reminders = listOf(water.copy(devices = listOf("other"))))))

    @Test fun anOffReminderNeverShows() = assertEquals(emptyList<Due>(), Engine.due(input(reminders = listOf(water.copy(on = false)))))

    @Test fun theEndOfTheActiveWindowIsInclusiveWaterFires0900To1900ElevenSlots() {
        val self = Self(SELF, true, at(8, 0))
        val shown = LinkedHashSet<String>()
        var t = at(8, 0)
        while (t <= at(20, 0)) {
            shown += slots(Engine.due(input(now = t, self = self)))
            t += 60_000
        }
        assertEquals(11, shown.size)
        assertEquals("2026-12-01@09:00", shown.first())
        assertEquals("2026-12-01@19:00", shown.last())
    }

    /** Walks `now` minute by minute, recording a fired event for each slot shown (as the host does). */
    private fun walkNight(r: Reminder, from: Long, to: Long, tz: String = "Europe/London"): List<String> {
        val events = ArrayList<EventRec>()
        val shown = ArrayList<String>()
        var t = from
        while (t <= to) {
            for (d in Engine.due(input(now = t, timeZone = tz, reminders = listOf(r), events = events.toList(), self = Self(SELF, true, from)))) {
                shown += d.slot
                events += ev(r.id, d.slot, "fired", t, SELF)
            }
            t += 60_000
        }
        return shown
    }

    @Test fun every30MinAcrossTheSpringGapNoDuplicate0200Fires01xxNever() {
        // London 2027-03-28: 01:00 GMT jumps to 02:00 BST (01:00 UTC).
        val r = water.copy(id = "night", trigger = Reminder.Trigger.Clock(30, emptyList()), from = "00:00", until = "03:00")
        val shown = walkNight(r, utc(2027, 3, 27, 23, 50), utc(2027, 3, 28, 2, 30))
        assertEquals(shown.size, shown.toSet().size)
        assertEquals(listOf("2027-03-28@00:00", "2027-03-28@00:30", "2027-03-28@02:00", "2027-03-28@02:30", "2027-03-28@03:00"), shown)
    }

    @Test fun every60MinAcrossTheAutumnOverlapFires0100Once() {
        // London 2027-10-31: 02:00 BST goes back to 01:00 GMT; 01:00–01:59 happens twice.
        val r = water.copy(id = "night", trigger = Reminder.Trigger.Clock(60, emptyList()), from = "00:00", until = "03:00")
        val shown = walkNight(r, utc(2027, 10, 30, 22, 50), utc(2027, 10, 31, 3, 30))
        assertEquals(listOf("2027-10-31@00:00", "2027-10-31@01:00", "2027-10-31@02:00", "2027-10-31@03:00"), shown)
    }

    @Test fun aFridayOnly2200To0200WindowFiresAt0100OnSaturdayNotOnSaturdayNight() {
        val fri = listOf(false, false, false, false, true, false, false)
        val r = water.copy(id = "late", trigger = Reminder.Trigger.Clock(60, emptyList()), days = fri, from = "22:00", until = "02:00")
        // Dec 4 2026 is a Friday.
        assertEquals(listOf("2026-12-05@01:00"), slots(Engine.due(input(now = at(1, 0, 30, 5), self = Self(SELF, true, at(0, 50, 0, 5)), reminders = listOf(r)))))
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(23, 0, 30, 5), self = Self(SELF, true, at(22, 50, 0, 5)), reminders = listOf(r))))
    }

    @Test fun anOlderSlotIsOverOnceANewerOneHasComeEvenWhenTheNewerOneIsClosed() {
        val r = water.copy(trigger = Reminder.Trigger.Clock(5, emptyList()))
        val events = listOf(ev("starter-water", "2026-12-01@10:05", "done", at(10, 5, 10)))
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(10, 6), events = events, reminders = listOf(r))))
    }

    @Test fun syncOffIgnoresPeersFiredPings() {
        val p = peer(state = "idle", lastInputAt = at(9, 50), fired = "starter-water|2026-12-01@10:00")
        assertEquals(1, Engine.due(input(syncOn = false, peers = listOf(p))).size)
    }

    @Test fun keepsLocalSlotTimesAcrossADstChange() {
        // 10:00 BST is 09:00 UTC that day.
        val d = Engine.due(input(now = utc(2027, 3, 28, 9, 0, 30), self = Self(SELF, true, utc(2027, 3, 28, 8, 50))))
        assertEquals(listOf("2027-03-28@10:00"), slots(d))
    }

    @Test fun usesTheAccountTimeZoneForTheSlot() {
        // 10:00 in Kolkata is 04:30 UTC.
        assertEquals(listOf("2026-12-01@10:00"), slots(Engine.due(input(timeZone = "Asia/Kolkata", now = utc(2026, 12, 1, 4, 30, 30)))))
    }

    // ---- where it shows (web host) ----

    @Test fun aDesktopPeerWithInput30sAgoMoreRecentThanSelfTakesIt() {
        val i = input(self = Self(SELF, true, at(9, 55), lastInputAt = at(9, 59, 30)), peers = listOf(peer(lastInputAt = at(10, 0, 0))))
        assertEquals("desk-1", Engine.deviceInUse(i))
        assertEquals(emptyList<Due>(), Engine.due(i))
    }

    @Test fun selfInUseWithNoPeersShowsItHere() {
        assertEquals(SELF, Engine.deviceInUse(input()))
        assertEquals(1, Engine.due(input()).size)
    }

    @Test fun androidPeersAndStaleOrIdlePeersAreNotTheDeviceInUse() {
        val i = input(
            self = Self(SELF, false, null),
            peers = listOf(peer(deviceId = "ph", kind = "android"), peer(deviceId = "old", lastInputAt = at(9, 58, 0)), peer(deviceId = "idle", state = "idle")),
        )
        assertNull(Engine.deviceInUse(i))
    }

    @Test fun nobodyInUseWithSyncOnClockNotHereScreenNobody() {
        val self = Self(SELF, false, null)
        assertEquals(emptyList<Due>(), Engine.due(input(self = self)))
        assertEquals(emptyList<Due>(), Engine.due(input(self = self, now = at(10, 0), reminders = listOf(brk))))
        assertEquals(0L, Engine.continuousMinutes(input(self = self), 5))
    }

    @Test fun syncOffAnOpenTabThatIsNotInUseStillShowsClockReminders() =
        assertEquals(1, Engine.due(input(syncOn = false, self = Self(SELF, false, null))).size)

    @Test fun syncOffPeersAreIgnoredForRoutingAndForScreenUse() {
        val i = input(syncOn = false, now = at(9, 50), self = Self(SELF, true, at(9, 30)), peers = listOf(peer(lastInputAt = at(9, 50), inUseSince = at(9, 0))), reminders = listOf(brk))
        assertEquals(SELF, Engine.deviceInUse(i))
        assertEquals(20L, Engine.continuousMinutes(i, 5))
        assertEquals(emptyList<Due>(), Engine.due(i))
    }

    // ---- screen-use reminders ----

    private fun selfSince(ms: Long) = Self(SELF, true, ms)

    @Test fun breakInUseSince0910IsDueAt1000NotAt0959() {
        assertEquals(emptyList<Due>(), Engine.due(input(self = selfSince(at(9, 10)), reminders = listOf(brk), now = at(9, 59))))
        assertEquals(listOf("2026-12-01@screen:${at(9, 10)}"), slots(Engine.due(input(self = selfSince(at(9, 10)), reminders = listOf(brk), now = at(10, 0)))))
    }

    @Test fun aDesktopStretchPlusSelfWithA3MinGapReaches50MinAt0950() {
        val p = peer(state = "idle", inUseSince = at(9, 0), lastInputAt = at(9, 27))
        fun i(now: Long) = input(now = now, self = selfSince(at(9, 30)), peers = listOf(p), reminders = listOf(brk))
        assertEquals(49L, Engine.continuousMinutes(i(at(9, 49)), 5))
        assertEquals(emptyList<Due>(), Engine.due(i(at(9, 49))))
        assertEquals(50L, Engine.continuousMinutes(i(at(9, 50)), 5))
        assertEquals(listOf("2026-12-01@screen:${at(9, 0)}"), slots(Engine.due(i(at(9, 50)))))
    }

    @Test fun aSixMinGapResetsTheCount() {
        val p = peer(state = "idle", inUseSince = at(9, 0), lastInputAt = at(9, 24))
        val i = input(now = at(9, 50), self = selfSince(at(9, 30)), peers = listOf(p), reminders = listOf(brk))
        assertEquals(20L, Engine.continuousMinutes(i, 5))
        assertEquals(emptyList<Due>(), Engine.due(i))
    }

    @Test fun phoneSessionsCountTowardsTheStretch() {
        val sessions = listOf(SessionRec("s1", "phone", "x", at(9, 0), at(9, 28), null))
        assertEquals(50L, Engine.continuousMinutes(input(now = at(9, 50), self = selfSince(at(9, 30)), sessions = sessions, reminders = listOf(brk)), 5))
    }

    @Test fun countsAgainFromTheLastEventOfThatReminder() {
        val slot = "2026-12-01@screen:${at(9, 10)}"
        val events = listOf(ev("starter-break", slot, "fired", at(10, 0), SELF), ev("starter-break", slot, "done", at(10, 1), SELF))
        fun i(now: Long) = input(now = now, self = selfSince(at(9, 10)), events = events, reminders = listOf(brk))
        assertEquals(emptyList<Due>(), Engine.due(i(at(10, 2))))
        assertEquals(emptyList<Due>(), Engine.due(i(at(10, 50))))
        assertEquals(listOf("2026-12-01@screen:${at(10, 1)}"), slots(Engine.due(i(at(10, 51)))))
    }

    @Test fun aPeerPingThatFiredTheScreenUseSlotStopsIt() {
        val slot = "2026-12-01@screen:${at(9, 10)}"
        val p = peer(state = "idle", inUseSince = null, lastInputAt = at(9, 0), fired = "starter-break|$slot")
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(10, 0), self = selfSince(at(9, 10)), peers = listOf(p), reminders = listOf(brk))))
    }

    @Test fun aFridayOnlyWindowCountsAt0100OnSaturdayNotOnSaturdayNight() {
        val r = brk.copy(days = listOf(false, false, false, false, true, false, false), from = "22:00", until = "02:00")
        assertEquals(1, Engine.due(input(now = at(1, 0, 0, 5), self = selfSince(at(0, 10, 0, 5)), reminders = listOf(r))).size)
        assertEquals(emptyList<Due>(), Engine.due(input(now = at(23, 50, 0, 5), self = selfSince(at(23, 0, 0, 5)), reminders = listOf(r))))
        assertEquals(r.id to at(1, 0, 0, 5), Engine.nextDue(input(now = at(0, 30, 0, 5), self = selfSince(at(0, 10, 0, 5)), reminders = listOf(r))))
    }

    @Test fun aSnoozedScreenSlotIsDueAgain10MinLaterWithTheSameSlot() {
        val slot = "2026-12-01@screen:${at(9, 10)}"
        val events = listOf(ev("starter-break", slot, "fired", at(10, 0), SELF), ev("starter-break", slot, "snoozed", at(10, 0, 20), SELF))
        fun i(now: Long) = input(now = now, self = selfSince(at(9, 10)), events = events, reminders = listOf(brk))
        assertEquals(emptyList<Due>(), Engine.due(i(at(10, 10))))
        assertEquals(listOf(slot), slots(Engine.due(i(at(10, 10, 20)))))
    }

    // ---- nextDue ----

    @Test fun nextDueIsTheNextClockSlotWithinTheHorizon() =
        assertEquals("starter-water" to at(11, 0), Engine.nextDue(input(now = at(10, 12))))

    @Test fun nextDueIsTheEarliestAcrossRemindersIncludingScreenUse() {
        val i = input(now = at(9, 40), self = Self(SELF, true, at(9, 5)), reminders = listOf(water, brk))
        assertEquals("starter-break" to at(9, 55), Engine.nextDue(i))
    }

    @Test fun nextDueIsNullWhenNothingIsOn() = assertNull(Engine.nextDue(input(reminders = listOf(water.copy(on = false)))))

    @Test fun nextDueSkipsDaysOff() =
        assertEquals("starter-walk" to at(15, 0, 0, 7), Engine.nextDue(input(now = at(16, 0, 0, 4), reminders = listOf(walk)), 4 * 86_400_000L))

    @Test fun nextDueSkipsSlotsInQuietHours() =
        assertEquals("starter-water" to at(14, 0), Engine.nextDue(input(now = at(11, 30), quietHours = QuietHours("12:00", "14:00"))))

    @Test fun nextDueIsNeverBeforeNow() = assertTrue(Engine.nextDue(input())!!.second >= at(10, 0, 30))

    // ---- the phone (spec 5.5, 5.11): Android's own rule ----

    @Test fun phoneNobodyInUseClockRemindersFallBackToThePhone() {
        val i = input(self = Self(SELF, false, null))
        assertEquals(emptyList<Due>(), Engine.due(i)) // a browser would not show it
        assertEquals(listOf("2026-12-01@10:00"), slots(Engine.dueOnPhone(i)))
    }

    @Test fun phoneNobodyInUseScreenUseRemindersFireNowhere() =
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(input(self = Self(SELF, false, null), now = at(10, 0), reminders = listOf(brk))))

    @Test fun phoneADesktopInUseTakesItEvenWithThePhoneScreenOn() {
        // the phone's lastInputAt counts as now, which would beat any peer in the web's rule
        val i = input(peers = listOf(peer(lastInputAt = at(9, 59))))
        assertEquals(SELF, Engine.deviceInUse(i))
        assertEquals("desk-1", Engine.deviceInUseFromPhone(i))
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(i))
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(i.copy(now = at(10, 0), reminders = listOf(brk), self = selfSince(at(9, 0)))))
    }

    @Test fun phoneAStaleOrIdleDesktopDoesNotTakeIt() {
        val i = input(self = Self(SELF, false, null), peers = listOf(peer(lastInputAt = at(9, 58, 0)), peer(deviceId = "idle", state = "idle")))
        assertEquals(1, Engine.dueOnPhone(i).size)
    }

    @Test fun phoneScreenUseFiresWhenThePhoneIsInUse() =
        assertEquals(listOf("2026-12-01@screen:${at(9, 10)}"), slots(Engine.dueOnPhone(input(self = selfSince(at(9, 10)), reminders = listOf(brk), now = at(10, 0)))))

    @Test fun phoneSyncOffClockShowsHereWhateverPeersSay() {
        val i = input(syncOn = false, self = Self(SELF, false, null), peers = listOf(peer(lastInputAt = at(10, 0))))
        assertEquals(1, Engine.dueOnPhone(i).size)
    }

    @Test fun phoneAFiredEventFromAnyDeviceSuppressesTheSlot() {
        val i = input(self = Self(SELF, false, null), events = listOf(ev("starter-water", "2026-12-01@10:00", "fired", at(10, 0, 5), "desk-1")))
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(i))
    }

    @Test fun phoneAPeersFiredPingSuppressesTheSlot() {
        val p = peer(state = "idle", lastInputAt = at(9, 50), fired = "starter-water|2026-12-01@10:00")
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(input(self = Self(SELF, false, null), peers = listOf(p))))
    }

    @Test fun phoneSnoozeComesBackTenMinutesLaterOnlyAndSkipCloses() {
        val slot = "2026-12-01@10:00"
        val snoozed = listOf(ev("starter-water", slot, "fired", at(10, 0), SELF), ev("starter-water", slot, "snoozed", at(10, 1), SELF))
        val off = Self(SELF, false, null)
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(input(self = off, now = at(10, 10, 59), events = snoozed)))
        assertEquals(listOf(slot), slots(Engine.dueOnPhone(input(self = off, now = at(10, 11), events = snoozed))))
        val skipped = listOf(ev("starter-water", slot, "fired", at(10, 0), SELF), ev("starter-water", slot, "skipped", at(10, 1), SELF))
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(input(self = off, now = at(10, 5), events = skipped)))
    }

    @Test fun phoneQuietHoursWin() =
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(input(self = Self(SELF, false, null), quietHours = QuietHours("09:30", "10:30"))))

    @Test fun phoneWokenElevenMinutesLateShowsNothingAndNextDueIsTheNextSlot() {
        val i = input(self = Self(SELF, false, null), now = at(10, 11))
        assertEquals(emptyList<Due>(), Engine.dueOnPhone(i))
        assertEquals("starter-water" to at(11, 0), Engine.nextDue(i))
    }

    @Test fun phoneAnAppSwitchDoesNotResetTheCountOwnSpansChain() {
        // three apps back to back from 09:10, the third in front since 09:40: one stretch
        val spans = listOf(at(9, 10) to at(9, 25), at(9, 25) to at(9, 40))
        val i = input(now = at(10, 0), self = selfSince(at(9, 40)), selfSpans = spans, reminders = listOf(brk))
        assertEquals(50L, Engine.continuousMinutes(i, 5))
        assertEquals(listOf("2026-12-01@screen:${at(9, 10)}"), slots(Engine.dueOnPhone(i)))
        // a 6-minute gap between them still resets it
        val gap = input(now = at(10, 0), self = selfSince(at(9, 40)), selfSpans = listOf(at(9, 10) to at(9, 34)), reminders = listOf(brk))
        assertEquals(20L, Engine.continuousMinutes(gap, 5))
    }

    // ---- schedule: DST in a real zone ----

    @Test fun zonedMovesAGapTimeForwardAndReadsARepeatedHourAsTheWebDoes() {
        // London spring 2027-03-28: 01:30 doesn't exist; it is read with the earlier offset (GMT) = 01:30 UTC = 02:30 BST
        assertEquals(utc(2027, 3, 28, 1, 30), Schedule.zoned("2027-03-28", 90, "Europe/London"))
        // autumn 2027-10-31: 01:30 happens twice; the web's arithmetic lands on the second (GMT) one, 01:30 UTC
        assertEquals(utc(2027, 10, 31, 1, 30), Schedule.zoned("2027-10-31", 90, "Europe/London"))
        assertEquals(utc(2026, 12, 1, 4, 30), Schedule.zoned("2026-12-01", 600, "Asia/Kolkata"))
    }
}
