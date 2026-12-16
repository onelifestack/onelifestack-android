package com.onelifestack.wellbeing.usage

import com.onelifestack.core.contract.Categories
import com.onelifestack.wellbeing.usage.UsageEvent.Type.PAUSED
import com.onelifestack.wellbeing.usage.UsageEvent.Type.RESUMED
import com.onelifestack.wellbeing.usage.UsageEvent.Type.SCREEN_OFF
import com.onelifestack.wellbeing.usage.UsageEvent.Type.SCREEN_ON
import com.onelifestack.wellbeing.usage.UsageEvent.Type.SHUTDOWN
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/** Recorded UsageEvents sequences → sessions, hours and days (plan 4 phase 3 "Done when"). */
class UsageReaderTest {
    private fun t(iso: String) = Instant.parse(iso).toEpochMilli()

    /** The system's event history: kept whatever the access, answered only with access (or empty, as some do). */
    private class FakeSource(var screen: Boolean = true) : UsageSource {
        val history = mutableListOf<UsageEvent>()
        var access = true
        var accessAfterRead: Boolean? = null
        val asked = mutableListOf<Pair<Long, Long>>()
        override fun hasAccess() = access
        override val screenEvents get() = screen
        override fun events(from: Long, to: Long): List<UsageEvent> {
            asked += from to to
            accessAfterRead?.let { access = it }
            return if (!access) emptyList() else history.filter { it.time in from until to }.sortedBy { it.time }
        }
    }

    private val source = FakeSource()
    private val store = MemoryUsageStore()
    private var now = 0L
    private var boot = 0L
    private var zone = "UTC"
    private var device: String? = "dev-1"
    private val launcher = "com.android.launcher3"

    private fun reader(s: UsageStore = store) = UsageReader(
        source, s, { device }, { now }, { boot }, { zone }, { if (it == "com.a") "App A" else null }, { setOf(launcher) },
    )

    private val r = reader()

    private fun ev(iso: String, type: UsageEvent.Type, pkg: String = "", cls: String = "") {
        source.history += UsageEvent(t(iso), type, pkg, cls)
    }

    private fun readAt(iso: String): UsageReader.Outcome {
        now = t(iso)
        return runBlocking { r.read() }
    }

    private fun spans() = store.sessionRows.values.map { Triple(it.appId, it.start, it.end) }

    // ---- the plan's cases ----

    @Test fun anAppSwitchEndsOneSessionAndStartsTheNext() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", SCREEN_ON)
        ev("2026-12-01T10:00:10Z", RESUMED, "com.a")
        ev("2026-12-01T10:10:00Z", PAUSED, "com.a")
        ev("2026-12-01T10:10:01Z", RESUMED, "com.b")
        ev("2026-12-01T10:10:02Z", PAUSED, "com.a") // A's late STOPPED, after B is in front: noise
        ev("2026-12-01T10:20:00Z", PAUSED, "com.b")
        ev("2026-12-01T10:20:01Z", RESUMED, launcher)
        assertEquals(UsageReader.Outcome.Read(2), readAt("2026-12-01T10:30:00Z"))
        assertEquals(
            listOf(
                Triple("com.a", t("2026-12-01T10:00:10Z"), t("2026-12-01T10:10:00Z")),
                Triple("com.b", t("2026-12-01T10:10:01Z"), t("2026-12-01T10:20:00Z")),
            ),
            spans(),
        )
        assertEquals(590, store.hours[Triple("dev-1", "com.a", t("2026-12-01T10:00:00Z"))])
        assertEquals(599, store.hours[Triple("dev-1", "com.b", t("2026-12-01T10:00:00Z"))])
        assertEquals("dev-1|com.a|${t("2026-12-01T10:00:10Z")}", store.sessionRows.values.first().id)
        val today = r.today()
        assertEquals(1189L, today.totalSeconds)
        assertEquals(listOf("com.b", "com.a"), today.apps.map { it.appId })
        assertEquals("App A", today.apps[1].name)
        assertEquals(AppMeta("com.b", "com.b", "Other"), store.appRows["com.b"]) // no label: the package; unknown: Other
        assertEquals(1, today.pickups)
    }

    @Test fun theScreenTurningOffMidAppEndsTheSessionAndALockScreenGlanceCountsNothing() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:05:00Z", SCREEN_OFF) // locked with A in front; A's pause comes after
        ev("2026-12-01T10:05:01Z", PAUSED, "com.a")
        ev("2026-12-01T10:30:00Z", SCREEN_ON)
        ev("2026-12-01T10:30:30Z", SCREEN_OFF) // a glance at the clock: no app came to the front
        ev("2026-12-01T10:31:00Z", SCREEN_ON)
        ev("2026-12-01T10:31:05Z", RESUMED, "com.a")
        readAt("2026-12-01T10:40:00Z")
        assertEquals(listOf(Triple("com.a", t("2026-12-01T10:00:00Z"), t("2026-12-01T10:05:00Z"))), spans())
        val today = r.today()
        assertEquals(300L + 535L, today.totalSeconds) // + the session still open since 10:31:05
        assertEquals(2, today.pickups)
    }

    /**
     * As an Android 16 TV reported a start (15 Dec 2026): the screen on, then the last run's shutdown, then the start,
     * in one second. The shutdown isn't now: with the screen staying on, nothing was counted until it went off and on.
     */
    @Test fun aShutdownReportedAfterTheStartDoesNotStopTheCounting() {
        boot = t("2026-12-01T10:00:00Z")
        ev("2026-12-01T10:00:20Z", SCREEN_ON)
        ev("2026-12-01T10:00:20Z", UsageEvent.Type.SHUTDOWN)
        ev("2026-12-01T10:00:20Z", UsageEventCodes.of(27)!!)
        ev("2026-12-01T10:01:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:06:00Z", RESUMED, "com.b")
        readAt("2026-12-01T10:08:00Z")
        assertEquals(300L + 120L, r.today().totalSeconds)
    }

    /** A TV left alone: the screensaver is an app's activity in front, all night if need be, with the screen on or off. */
    @Test fun theScreensaverEndsTheAppAndCountsNothing() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a", "Main")
        ev("2026-12-01T10:05:00Z", RESUMED, "com.saver", "android.service.dreams.DreamActivity") // the screen still on
        ev("2026-12-01T18:00:00Z", PAUSED, "com.saver", "android.service.dreams.DreamActivity")
        ev("2026-12-01T18:00:01Z", RESUMED, "com.a", "Main")
        readAt("2026-12-01T18:10:01Z")
        assertEquals(listOf(Triple("com.a", t("2026-12-01T10:00:00Z"), t("2026-12-01T10:05:00Z"))), spans())
        assertEquals(300L + 600L, r.today().totalSeconds)
    }

    @Test fun aSessionAcrossMidnightSplitsIntoTwoDaysWhileItsHourStaysUtc() {
        zone = "Asia/Kolkata" // UTC+5:30: local midnight falls mid UTC hour
        boot = t("2026-11-30T00:00:00Z")
        readAt("2026-11-30T12:00:00Z") // a read earlier on the 30th: counting started at its local midnight
        ev("2026-11-30T18:00:00Z", RESUMED, "com.a")
        ev("2026-11-30T18:20:00Z", PAUSED, "com.a") // 23:50 IST
        ev("2026-11-30T18:20:01Z", RESUMED, "com.b")
        ev("2026-11-30T18:40:00Z", PAUSED, "com.b") // 00:10 IST
        now = t("2026-11-30T18:50:00Z") // 00:20 IST on 1 Dec
        runBlocking { r.read() }
        val b = store.sessionRows.values.single { it.appId == "com.b" }
        val days = store.st!!.zones.splitDays(b.start, b.end)
        assertEquals(mapOf(LocalDate.parse("2026-11-30") to 599_000L, LocalDate.parse("2026-12-01") to 600_000L), days)
        assertEquals(1199, store.hours[Triple("dev-1", "com.b", t("2026-11-30T18:00:00Z"))]) // one UTC hour
        val today = r.today()
        assertEquals(LocalDate.parse("2026-12-01"), today.day)
        assertEquals(listOf(AppToday("com.b", "com.b", "Other", 600)), today.apps)
    }

    @Test fun aSessionAcrossAnHourSplitsIntoTwoRows() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:50:00Z", RESUMED, "com.a")
        ev("2026-12-01T11:10:00Z", PAUSED, "com.a")
        readAt("2026-12-01T11:20:00Z")
        assertEquals(600, store.hours[Triple("dev-1", "com.a", t("2026-12-01T10:00:00Z"))])
        assertEquals(600, store.hours[Triple("dev-1", "com.a", t("2026-12-01T11:00:00Z"))])
        assertEquals(2, store.hours.size)
    }

    /**
     * London → India mid-session (a flight lands; the phone takes the new zone between two reads). Each minute goes to
     * the day it was in the zone in force then: not all London (30 min on the 1st), not all India (10 + 20).
     */
    @Test fun aTimeZoneChangeMidSessionSplitsTheDaysWhereThePersonsDayDid() {
        zone = "Europe/London"
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T18:20:00Z", RESUMED, "com.a")
        readAt("2026-12-01T18:45:00Z") // still in front
        zone = "Asia/Kolkata"
        ev("2026-12-01T18:50:00Z", PAUSED, "com.a") // 00:20 IST on the 2nd
        readAt("2026-12-01T18:55:00Z")
        val s = store.sessionRows.values.single()
        assertEquals(t("2026-12-01T18:20:00Z") to t("2026-12-01T18:50:00Z"), s.start to s.end) // not cut, not doubled
        assertEquals(
            mapOf(LocalDate.parse("2026-12-01") to 25 * 60_000L, LocalDate.parse("2026-12-02") to 5 * 60_000L),
            store.st!!.zones.splitDays(s.start, s.end),
        )
        assertEquals(1800, store.hours[Triple("dev-1", "com.a", t("2026-12-01T18:00:00Z"))]) // UTC hours don't move
        val today = r.today()
        assertEquals(LocalDate.parse("2026-12-02"), today.day)
        assertEquals(300L, today.totalSeconds)
    }

    @Test fun anAppStillInFrontAtReadTimeIsShownLiveAndStoredOnceItEnds() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        assertEquals(UsageReader.Outcome.Read(0), readAt("2026-12-01T10:30:00Z"))
        assertTrue(store.hours.isEmpty())
        assertEquals(1800L, r.today().totalSeconds)
        ev("2026-12-01T10:45:00Z", PAUSED, "com.a")
        readAt("2026-12-01T11:00:00Z")
        assertEquals(2700, store.secondsOf("com.a"))
        assertEquals(2700L, r.today().totalSeconds) // not 1800 + 2700
        readAt("2026-12-01T11:15:00Z") // nothing new
        assertEquals(2700, store.secondsOf("com.a"))
        assertEquals(1, store.sessionRows.size)
    }

    @Test fun withUsageAccessRevokedNothingIsWrittenAndTheTimeIsCaughtUpOnceItIsBack() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T09:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T09:10:00Z", PAUSED, "com.a")
        readAt("2026-12-01T09:15:00Z")
        val before = store.st!!
        source.access = false
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        assertEquals(UsageReader.Outcome.NoAccess, readAt("2026-12-01T11:00:00Z"))
        assertEquals(600, store.secondsOf("com.a")) // no zero rows, no rows at all
        assertEquals(Tracking.NO_ACCESS, store.st!!.tracking)
        assertEquals(before.eventsFrom to before.readUntil, store.st!!.eventsFrom to store.st!!.readUntil)
        val today = r.today()
        assertEquals(Tracking.NO_ACCESS, today.tracking)
        assertEquals(t("2026-12-01T09:15:00Z"), today.usageUntil) // counted up to here, no further
        assertEquals(600L, today.totalSeconds)

        source.access = true // turned back on: the system kept its history meanwhile
        readAt("2026-12-01T11:05:00Z")
        assertEquals(600 + 1200, store.secondsOf("com.a"))
        assertEquals(Tracking.OK, store.st!!.tracking)
    }

    @Test fun anAppInFrontWhenAccessWentOffIsNotCountedOnAndOn() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T09:50:00Z", RESUMED, "com.a")
        readAt("2026-12-01T10:00:00Z")
        source.access = false
        readAt("2026-12-01T12:00:00Z")
        assertEquals(600L, r.today().totalSeconds) // up to the last read with access, not until 12:00
    }

    /** Some Android versions answer a read with nothing once access is gone: that empty answer is not "no use". */
    @Test fun accessRevokedDuringTheReadCountsNothing() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        source.accessAfterRead = false
        assertEquals(UsageReader.Outcome.NoAccess, readAt("2026-12-01T10:30:00Z"))
        assertTrue(store.sessionRows.isEmpty())
        assertNull(store.st!!.readUntil)
        source.accessAfterRead = null
        source.access = true
        readAt("2026-12-01T10:35:00Z")
        assertEquals(1200, store.secondsOf("com.a"))
    }

    @Test fun aJobRunningLateCatchesUpFromWhereTheLastReadStopped() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T08:50:00Z", RESUMED, "com.a")
        ev("2026-12-01T08:55:00Z", PAUSED, "com.a")
        readAt("2026-12-01T09:00:00Z")
        // Doze: the 15-minute job doesn't run for four hours
        ev("2026-12-01T09:10:00Z", RESUMED, "com.a")
        ev("2026-12-01T09:40:00Z", PAUSED, "com.a")
        ev("2026-12-01T11:00:00Z", RESUMED, "com.b")
        ev("2026-12-01T12:50:00Z", PAUSED, "com.b")
        readAt("2026-12-01T13:00:00Z")
        assertEquals(t("2026-12-01T08:55:00Z") + 1, source.asked.last().first) // from just after the last event
        assertEquals(300 + 1800, store.secondsOf("com.a"))
        assertEquals(6600, store.secondsOf("com.b"))
        assertEquals(3600, store.hours[Triple("dev-1", "com.b", t("2026-12-01T11:00:00Z"))])
        assertEquals(3000, store.hours[Triple("dev-1", "com.b", t("2026-12-01T12:00:00Z"))])
    }

    // ---- the reviewer's edges ----

    @Test fun aRestartEndsTheOpenSessionAtTheLastKnownMomentNotAtTheNextEvent() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T09:50:00Z", RESUMED, "com.a")
        readAt("2026-12-01T10:00:00Z") // A in front
        boot = t("2026-12-01T11:00:00Z") // the battery died; the phone started again at 11:00
        ev("2026-12-01T11:00:05Z", SCREEN_ON)
        ev("2026-12-01T11:01:00Z", RESUMED, "com.b")
        ev("2026-12-01T11:05:00Z", PAUSED, "com.b")
        readAt("2026-12-01T11:10:00Z")
        assertEquals(600, store.secondsOf("com.a")) // 09:50–10:00, not until 11:01
        assertEquals(240, store.secondsOf("com.b"))
    }

    @Test fun aShutdownEndsTheSession() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T09:50:00Z", RESUMED, "com.a")
        ev("2026-12-01T09:55:00Z", SHUTDOWN)
        boot = t("2026-12-01T10:30:00Z")
        readAt("2026-12-01T10:40:00Z")
        assertEquals(300, store.secondsOf("com.a"))
    }

    @Test fun movingBetweenScreensOfOneAppIsOneSession() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:05:00Z", PAUSED, "com.a")
        ev("2026-12-01T10:05:00.300Z", RESUMED, "com.a") // its next screen
        ev("2026-12-01T10:10:00Z", PAUSED, "com.a")
        ev("2026-12-01T10:10:30Z", RESUMED, "com.a") // back half a minute later: a new session
        ev("2026-12-01T10:12:00Z", PAUSED, "com.a")
        readAt("2026-12-01T10:20:00Z")
        assertEquals(2, store.sessionRows.size)
        assertEquals(600 + 90, store.secondsOf("com.a"))
    }

    /**
     * Review H1: Android 10+ reports the first screen's STOPPED a moment after the second screen of the same app
     * RESUMED. That late event is about a screen no longer in front: the session goes on.
     */
    @Test fun theLateStopOfAnAppsPreviousScreenDoesNotEndItsSession() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a", "a.ChatList")
        ev("2026-12-01T10:00:10Z", PAUSED, "com.a", "a.ChatList")
        ev("2026-12-01T10:00:10.050Z", RESUMED, "com.a", "a.Chat")
        ev("2026-12-01T10:00:10.400Z", PAUSED, "com.a", "a.ChatList") // ACTIVITY_STOPPED of the chat list
        ev("2026-12-01T10:10:00Z", PAUSED, "com.a", "a.Chat")
        readAt("2026-12-01T10:15:00Z")
        assertEquals(listOf(Triple("com.a", t("2026-12-01T10:00:00Z"), t("2026-12-01T10:10:00Z"))), spans())
    }

    /**
     * Advisor, after review H1: two screens of the same class (a detail page opening another) report X PAUSED,
     * X RESUMED, X STOPPED. The class can't tell them apart, so STOPPED is not read at all: an activity leaving the
     * front always reports PAUSED first.
     */
    @Test fun stoppedEventsAreNotReadSoAScreenOfTheSameClassKeepsTheSession() {
        assertNull(UsageEventCodes.of(23)) // ACTIVITY_STOPPED
        assertEquals(UsageEvent.Type.RESUMED, UsageEventCodes.of(1))
        assertEquals(UsageEvent.Type.PAUSED, UsageEventCodes.of(2))
        assertEquals(UsageEvent.Type.SCREEN_ON, UsageEventCodes.of(15))
        assertEquals(UsageEvent.Type.SCREEN_OFF, UsageEventCodes.of(16))
        assertEquals(UsageEvent.Type.SHUTDOWN, UsageEventCodes.of(26))
        boot = t("2026-12-01T00:00:00Z")
        val raw = listOf(
            Triple("2026-12-01T10:00:00Z", 1, "a.Detail"),
            Triple("2026-12-01T10:00:10Z", 2, "a.Detail"),
            Triple("2026-12-01T10:00:10.050Z", 1, "a.Detail"), // the next detail page, same class
            Triple("2026-12-01T10:00:10.400Z", 23, "a.Detail"), // the first one's STOPPED
            Triple("2026-12-01T10:10:00Z", 2, "a.Detail"),
        )
        for ((iso, code, cls) in raw) UsageEventCodes.of(code)?.let { ev(iso, it, "com.a", cls) }
        readAt("2026-12-01T10:15:00Z")
        assertEquals(listOf(Triple("com.a", t("2026-12-01T10:00:00Z"), t("2026-12-01T10:10:00Z"))), spans())
    }

    /** Review L6: an app resumed a moment before the screen reports on (no lock screen) still opens a session. */
    @Test fun anAppResumedJustBeforeTheScreenTurnsOnCounts() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T09:00:00Z", SCREEN_OFF)
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:00:00.020Z", SCREEN_ON)
        ev("2026-12-01T10:10:00Z", PAUSED, "com.a")
        readAt("2026-12-01T10:15:00Z")
        assertEquals(listOf(Triple("com.a", t("2026-12-01T10:00:00.020Z"), t("2026-12-01T10:10:00Z"))), spans())
    }

    @Test fun aPauseRightAtReadTimeWaitsForTheNextReadToSettle() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:09:58Z", PAUSED, "com.a")
        readAt("2026-12-01T10:10:00Z") // 2 s after the pause: it may still resume
        assertTrue(store.sessionRows.isEmpty())
        assertEquals(598L, r.today().totalSeconds) // shown up to the pause
        ev("2026-12-01T10:10:01Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        readAt("2026-12-01T10:30:00Z")
        assertEquals(1200, store.secondsOf("com.a"))
        assertEquals(1, store.sessionRows.size)
    }

    @Test fun twoReadersAtOnceDoNotCountTheSameMinutesTwice() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        now = t("2026-12-01T10:30:00Z")
        val other = reader() // the job's reader in another process, same store
        store.beforeApply = { runBlocking { other.read() } } // it stores first, while this one is about to
        runBlocking { r.read() }
        assertEquals(1200, store.secondsOf("com.a"))
        assertEquals(1, store.sessionRows.size)
        assertEquals(2, store.applies) // the other read, then this one's retry with nothing new
    }

    /**
     * Review follow-up 4 (PR #13): a read over events whose sessions are already stored (here the reader's state was
     * lost, so it starts again from midnight) adds no hours for them: the session and its hours are one write.
     */
    @Test fun aSessionSeenAgainDoesNotAddItsHoursAgain() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        readAt("2026-12-01T10:30:00Z")
        assertEquals(1200, store.secondsOf("com.a"))
        store.st = null
        ev("2026-12-01T10:40:00Z", RESUMED, "com.b")
        ev("2026-12-01T10:50:00Z", PAUSED, "com.b")
        readAt("2026-12-01T11:00:00Z")
        assertEquals(1, store.sessionRows.values.count { it.appId == "com.a" })
        assertEquals(1200, store.secondsOf("com.a"))
        assertEquals(600, store.secondsOf("com.b")) // a new session in the same read still counts
    }

    /** Phase 4 review (low): a read queues one usage_hour change per hour it touched, not one per session in it. */
    @Test fun aReadQueuesOneUsageHourChangePerHour() {
        boot = t("2026-12-01T00:00:00Z")
        for (m in listOf(0, 10, 20, 30)) {
            ev("2026-12-01T10:%02d:00Z".format(m), RESUMED, "com.a")
            ev("2026-12-01T10:%02d:00Z".format(m + 5), PAUSED, "com.a")
            ev("2026-12-01T10:%02d:30Z".format(m + 5), RESUMED, launcher)
        }
        readAt("2026-12-01T11:00:00Z")
        assertEquals(4, store.sessionRows.size)
        val hours = store.db.outboxRows.values.filter { it.t == "usage_hour" }
        assertEquals(1, hours.size)
        assertEquals(1200L, ((hours.single().body as com.onelifestack.core.contract.JsonObject)["seconds"] as com.onelifestack.core.contract.JsonNumber).value)
        assertEquals(4, store.db.outboxRows.values.count { it.t == "session" })
    }

    @Test fun withNoDeviceIdYetNothingIsReadAndNothingIsLost() {
        boot = t("2026-12-01T00:00:00Z")
        device = null
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        assertEquals(UsageReader.Outcome.NotRegistered, readAt("2026-12-01T10:30:00Z"))
        assertNull(store.st)
        device = "dev-1"
        readAt("2026-12-01T10:40:00Z")
        assertEquals(1200, store.secondsOf("com.a"))
    }

    @Test fun belowAndroid9PickupsAreUnknownNotZero() {
        source.screen = false
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:20:00Z", PAUSED, "com.a")
        readAt("2026-12-01T10:30:00Z")
        assertNull(r.today().pickups)
        assertTrue(store.pickupRows.isEmpty())
    }

    @Test fun theFirstReadStartsAtTheLocalMidnight() {
        zone = "Asia/Kolkata"
        boot = t("2026-11-30T00:00:00Z")
        readAt("2026-12-01T06:00:00Z")
        assertEquals(t("2026-11-30T18:30:00Z"), source.asked.single().first) // 00:00 IST on 1 Dec
    }

    @Test fun sessionsOlderThan30DaysAreDroppedButTheirHoursStay() {
        boot = t("2026-10-01T00:00:00Z")
        ev("2026-10-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-10-01T10:10:00Z", PAUSED, "com.a")
        readAt("2026-10-01T10:30:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.b")
        ev("2026-12-01T10:10:00Z", PAUSED, "com.b")
        readAt("2026-12-01T10:30:00Z")
        assertEquals(listOf("com.b"), store.sessionRows.values.map { it.appId })
        assertEquals(600, store.secondsOf("com.a"))
    }

    /** Review L11: an app stored under its package name gets its label once the phone can show it. */
    @Test fun aPackageNameStoredForLackOfALabelIsReplacedLater() {
        boot = t("2026-12-01T00:00:00Z")
        var label: String? = null
        val r2 = UsageReader(source, store, { device }, { now }, { boot }, { zone }, { label }, { setOf(launcher) })
        ev("2026-12-01T10:00:00Z", RESUMED, "com.b")
        ev("2026-12-01T10:10:00Z", PAUSED, "com.b")
        now = t("2026-12-01T10:15:00Z")
        runBlocking { r2.read() }
        assertEquals("com.b", store.appRows["com.b"]!!.name)
        label = "Bee"
        ev("2026-12-01T11:00:00Z", RESUMED, "com.b")
        ev("2026-12-01T11:10:00Z", PAUSED, "com.b")
        now = t("2026-12-01T11:15:00Z")
        runBlocking { r2.read() }
        assertEquals(AppMeta("com.b", "Bee", "Other"), store.appRows["com.b"])
    }

    // ---- the pure pieces ----

    @Test fun hourPiecesAddUpExactlyAndAnHourNeverPasses3600() {
        val s = t("2026-12-01T10:59:59.700Z")
        val e = t("2026-12-01T12:00:00.400Z")
        val split = Hours.split(s, e)
        assertEquals((e / 1000 - s / 1000).toInt(), split.values.sum())
        assertEquals(listOf(1, 3600, 0).filter { it > 0 }, split.values.toList())
        // back-to-back sessions filling an hour, at odd milliseconds
        val h = t("2026-12-01T10:00:00Z")
        val cuts = listOf(h, h + 1_234, h + 999_999, h + 1_800_001, h + 3_600_000)
        val sum = cuts.zipWithNext().sumOf { (a, b) -> Hours.split(a, b).values.sum() }
        assertEquals(3600, sum)
    }

    @Test fun theLongestStretchIgnoresPausesUnderFiveMinutes() {
        val m = 60_000L
        assertEquals(40 * m, Stretch.longest(listOf(0L to 10 * m, 14 * m to 30 * m, 30 * m + 1 to 40 * m, 46 * m to 50 * m)))
    }

    /** #40 item 16: a stretch spans pauses under five minutes, so it could read longer than the day's total; it never does. */
    @Test fun todaysLongestStretchIsNeverLongerThanTodaysTotal() {
        boot = t("2026-12-01T00:00:00Z")
        ev("2026-12-01T10:00:00Z", RESUMED, "com.a")
        ev("2026-12-01T10:30:00Z", PAUSED, "com.a")
        ev("2026-12-01T10:33:00Z", RESUMED, "com.a")
        ev("2026-12-01T11:00:00Z", PAUSED, "com.a")
        readAt("2026-12-01T11:10:00Z")
        val today = r.today()
        assertEquals(57 * 60L, today.totalSeconds)
        assertEquals(57 * 60_000L, today.longestStretchMs)
    }

    @Test fun unknownAppsAreOther() {
        assertEquals("Video", Categories.of("com.google.android.youtube"))
        assertEquals("Social", Categories.of("com.whatsapp"))
        assertEquals("Other", Categories.of("com.example.unknown"))
        assertTrue(Categories.ALL.containsAll(listOf("Social", "Video", "Work", "Games", "Browsing", "Music", "Travel", "Other")))
    }
}
