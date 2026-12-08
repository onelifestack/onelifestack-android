package com.onelifestack.wellbeing.sync

import com.onelifestack.core.net.ApiError
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * The app's side of everyday sync (FakeEverydayServer): turning it on (register, the server's switch, a first push, in
 * that order; any failure leaves it off), the job's round, a phone removed from the account (registered again, its
 * rows re-keyed, sync off and Settings told), presence in each round, and a server that never answers.
 */
class EverydayRunnerTest {
    private val utc = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli()
    private val hour = Instant.parse("2026-12-05T09:00:00Z").toEpochMilli()
    private val server = FakeEverydayServer { now }
    private val db = MemoryLocalStore()
    private val store = NoOutbox(db)
    private val api = server.client("phone")
    private var ping: Ping? = null
    private var pingFails = false

    private fun runner() = EverydayRunner({ store }, api, { "Pixel" }, { now }, { utc }, ping = {
        check(!pingFails) { "tracker unreadable" }
        ping
    })

    /** Some screen time kept before any account (queued only once the phone has a device). */
    private fun history() {
        LocalDevice.id(store)
        store.tx { Own.hour(store, LocalDevice.id(store), "com.a", hour, 600, now) }
    }

    private suspend fun failsWith(status: Int, block: suspend () -> Unit): ApiError {
        try {
            block()
        } catch (e: ApiError) {
            assertEquals(status, e.status)
            return e
        }
        fail("expected ApiError $status")
        throw AssertionError()
    }

    private fun before(log: List<String>, a: String, b: String) {
        val i = log.indexOf(a)
        val j = log.indexOf(b)
        assertTrue("$a in $log", i >= 0)
        assertTrue("$b in $log", j >= 0)
        assertTrue("$a before $b in $log", i < j)
    }

    // ---- turning sync on ----

    @Test fun turningSyncOnRegistersThenSwitchesTheServerOnThenPushes() = runTest {
        history()
        runner().turnOn()

        val log = server.callLog
        before(log, "register", "setSync:on")
        before(log, "setSync:on", "push")
        assertEquals(1, log.count { it == "register" })
        assertTrue(Everyday.syncChoice(db))
        val id = db.kv(Everyday.DEVICE)!!
        assertTrue(server.dev(id).sync)
        assertTrue("the history reached the server", server.log.any { it.change.t == "usage_hour" && it.deviceId == id })
        assertTrue(db.outboxRows.isEmpty())
    }

    @Test fun aFailedFirstPushLeavesSyncOff() = runTest {
        history()
        server.beforePush = { throw ApiError(0, ApiError.NETWORK, "no answer") }
        failsWith(0) { runner().turnOn() }
        assertFalse("the choice goes back to off", Everyday.syncChoice(db))
        assertTrue("nothing lost: the history stays queued", db.outboxRows.isNotEmpty())
        val id = db.kv(Everyday.DEVICE)!!
        assertFalse("the server's switch matches the phone's choice", server.dev(id).sync)
        assertEquals("setSync:off", server.callLog.last())
    }

    @Test fun aServerThatCantBeSwitchedBackOffStillLeavesThePhoneOff() = runTest {
        history()
        server.beforePush = {
            server.hang = true // the push and everything after it never answer
            throw ApiError(0, ApiError.NETWORK, "no answer")
        }
        val start = currentTime
        failsWith(0) { runner().turnOn() }
        assertFalse(Everyday.syncChoice(db))
        assertEquals("the switch-off is bounded too", Everyday.TIMEOUT_MS, currentTime - start)
        server.hang = false
    }

    @Test fun aHungSwitchEndsTurningOn() = runTest {
        history()
        server.hangOnly = "setSync:on" // registered, then the switch never answers
        val start = currentTime
        val e = failsWith(0) { runner().turnOn() }
        assertEquals(Everyday.TIMEOUT, e.code)
        assertEquals(Everyday.TIMEOUT_MS, currentTime - start)
        assertFalse(Everyday.syncChoice(db))
        assertFalse("no push after a switch that never answered", server.callLog.contains("push"))
    }

    @Test fun aHungSwitchEndsTurningOff() = runTest {
        history()
        val r = runner()
        r.turnOn()
        server.hangOnly = "setSync:off"
        val start = currentTime
        r.turnOff() // the server's switch never answers: off here anyway, no error
        assertEquals(Everyday.TIMEOUT_MS, currentTime - start)
        assertFalse(Everyday.syncChoice(db))
    }

    @Test fun aFailedRegisterLeavesSyncOff() = runTest {
        server.beforeRegister = { throw ApiError(503, "error", "down") }
        failsWith(503) { runner().turnOn() }
        assertFalse(Everyday.syncChoice(db))
        assertNull(db.kv(Everyday.DEVICE))
        assertFalse("never switched on without a device", server.callLog.contains("setSync:on"))
    }

    @Test fun turningSyncOffStopsRoundsAndSwitchesTheServerOff() = runTest {
        history()
        val r = runner()
        r.turnOn()
        val id = db.kv(Everyday.DEVICE)!!
        r.turnOff()
        assertFalse(Everyday.syncChoice(db))
        assertFalse(server.dev(id).sync)
        val calls = server.calls
        assertEquals(RoundResult(paused = true), r.round())
        assertEquals("sync off: not even a call", calls, server.calls)
    }

    // ---- the job's round ----

    @Test fun noRoundBeforeThePhoneHasADevice() = runTest {
        db.setKv(Everyday.SYNC, "on") // chosen, but turning on hasn't registered yet
        assertNull(runner().round())
        assertEquals(0, server.calls)
        assertNull("not a removal", Everyday.notice(db))
    }

    @Test fun eachRoundTellsThePhonesPresence() = runTest {
        history()
        val r = runner()
        r.turnOn()
        val id = db.kv(Everyday.DEVICE)!!
        ping = Ping(usageUntil = now - 1_000, inUseSince = now - 600_000)
        r.round()
        val p = server.presence.getValue(id)
        assertEquals(now - 1_000, p.usageUntil)
        assertEquals(now - 600_000, p.inUseSince)
    }

    @Test fun anUnreadablePresenceNeverFailsTheRound() = runTest {
        history()
        val r = runner()
        r.turnOn()
        store.tx { Own.hour(store, db.kv(Everyday.DEVICE)!!, "com.b", hour, 60, now) }
        pingFails = true
        val res = r.round()!!
        assertEquals(1, res.pushed)
        assertFalse(server.callLog.contains("putPresence"))
    }

    @Test fun aPausedPresenceIsNotAnError() = runTest {
        history()
        val r = runner()
        r.turnOn()
        val id = db.kv(Everyday.DEVICE)!!
        ping = Ping(now, now)
        server.afterList = { server.dev(id).sync = false } // switched off elsewhere after the list
        val res = r.round()!!
        assertTrue("409 sync_paused on the ping: paused, not thrown", res.paused)
    }

    @Test fun presenceIsClampedToWhatTheServerTakes() {
        val min = Instant.parse("2000-01-01T00:00:00Z").toEpochMilli()
        val year = 366 * 86_400_000L
        assertEquals(Ping(now, now - 5), Ping.of(inUse = true, openStart = now - 5, now = now))
        assertEquals("idle: both null", Ping(null, null), Ping.of(inUse = false, openStart = now - 5, now = now))
        assertEquals("in use with nothing open counts from now", Ping(now, now), Ping.of(true, null, now))
        assertEquals(Ping(now, null), Ping.of(true, min - 1, now))
        assertEquals(Ping(now, null), Ping.of(true, now + year + 1, now))
        assertEquals(Ping(null, null), Ping.of(true, null, min - 1))
    }

    // ---- removed from the account ----

    @Test fun aPhoneRemovedFromTheAccountRegistersAgainWithSyncOffAndIsTold() = runTest {
        history()
        val r = runner()
        r.turnOn()
        val old = db.kv(Everyday.DEVICE)!!
        store.tx { Own.hour(store, old, "com.b", hour, 60, now) } // queued, not yet sent
        server.afterList = { server.unlink(old) } // removed between the list and the push: 404 on the push
        val before = server.registerCalls

        val res = r.round()!!

        assertTrue(res.unlinked)
        assertEquals("registered again", before + 1, server.registerCalls)
        val new = db.kv(Everyday.DEVICE)!!
        assertNotEquals(old, new)
        assertTrue("the outbox is re-keyed to the new id", db.outboxRows.values.any { it.id.startsWith("$new|") })
        assertTrue("nothing left under the old id", db.outboxRows.values.none { it.id.contains(old) })
        assertTrue("rows re-keyed", db.hours.values.all { it.deviceId == new })
        assertFalse("sync is off until the person turns it on again", Everyday.syncChoice(db))
        assertEquals(EverydayRunner.REMOVED, Everyday.notice(db))

        r.turnOn() // turned on again: the notice goes
        assertNull(Everyday.notice(db))
        assertTrue(Everyday.syncChoice(db))
        assertTrue(server.dev(new).sync)
    }

    /**
     * A bare 404 `not_found` on a push may be a route this server doesn't have (an older server), not a removed
     * device: the device list says which. Still listed: the round fails, nothing is re-registered, the outbox stays.
     */
    @Test fun aBare404OnAPushIsCheckedAgainstTheDeviceListFirst() = runTest {
        history()
        val r = runner()
        r.turnOn()
        val id = db.kv(Everyday.DEVICE)!!
        store.tx { Own.hour(store, id, "com.b", hour, 60, now) }
        server.refuse = { if (it == "push") ApiError(404, "not_found", "Not found") else null }
        val registered = server.registerCalls
        server.callLog.clear()

        failsWith(404) { r.round() }

        assertEquals(listOf("devices", "pull", "push", "devices"), server.callLog)
        assertEquals("not registered again", registered, server.registerCalls)
        assertEquals(id, db.kv(Everyday.DEVICE))
        assertTrue(Everyday.syncChoice(db))
        assertNull(Everyday.notice(db))
        assertEquals("the outbox stays for the next round", 1, db.outboxRows.size)
    }

    // ---- unlinked from another device: 401 device_unlinked ----

    private suspend fun syncedWithData(r: EverydayRunner): String {
        history()
        r.turnOn()
        val id = db.kv(Everyday.DEVICE)!!
        store.tx {
            Own.hour(store, id, "com.b", hour, 60, now) // queued, not sent
            Own.settings(store, id, mapOf("displayName" to com.onelifestack.core.contract.JsonString("Me")), now)
        }
        return id
    }

    private fun assertErased() {
        assertTrue("usage gone", db.hours.isEmpty() && db.sessions.isEmpty())
        assertTrue(
            "settings and reminders gone (the zone is the phone's and stays)",
            db.allFields(com.onelifestack.core.sync.FieldTable.SETTINGS).all { it.second.keys == setOf("timezone") } &&
                db.allFields(com.onelifestack.core.sync.FieldTable.REMINDER).isEmpty(),
        )
        assertTrue("outbox gone", db.outboxRows.isEmpty())
        assertNull("no device id", db.kv(Everyday.DEVICE))
        assertNull(db.kv(Everyday.CURSOR))
        assertNull(db.kv(Everyday.WIPED))
        assertNull(db.kv(Everyday.FORMER_IDS))
        assertFalse("sync off", Everyday.syncChoice(db))
        assertEquals(EverydayRunner.UNLINKED, Everyday.notice(db))
    }

    @Test fun deviceUnlinkedOnAPullErasesThisPhonesEverydayData() = runTest {
        val r = runner()
        syncedWithData(r)
        server.refuse = { if (it == "pull") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }
        val registered = server.registerCalls

        failsWith(401) { r.round() }

        assertErased()
        assertEquals("not registered again", registered, server.registerCalls)
        server.refuse = { null }
        val calls = server.calls
        assertNull("no more rounds: the phone has no device", r.round())
        assertEquals("nothing sent after the erase", calls, server.calls)
    }

    /**
     * PR #31 review 1: hours kept only on this phone (no device ever) survive an unlinked sign-in at turn-on: sync stays
     * off, the sign-in goes (Settings offers Sign in again), and nothing says data was erased.
     */
    @Test fun neverSyncedHistorySurvivesDeviceUnlinkedWhileTurningOn() = runTest {
        history()
        val kept = db.hours.toMap()
        var forgot = 0
        var erasedCalls = 0
        val r = EverydayRunner({ store }, api, { "Pixel" }, { now }, { utc }, forgetSignIn = { forgot++ }, erased = { erasedCalls++ })
        server.refuse = { if (it == "devices") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }

        failsWith(401) { r.turnOn() }

        assertEquals("the local history stays", kept, db.hours.toMap())
        assertFalse(Everyday.syncChoice(db))
        assertNull("no unlinked notice: nothing was erased", Everyday.notice(db))
        assertNull(db.kv(Everyday.DEVICE))
        assertEquals("the sign-in goes", 1, forgot)
        assertEquals(0, erasedCalls)
    }

    /**
     * Review of the fixes, 9: never synced, the first push fails, and switching the server back off is answered
     * unlinked: the history still stays (the snapshot taken before turning on decides, not the device just made).
     */
    @Test fun neverSyncedHistorySurvivesAnUnlinkedSwitchOffAfterAFailedFirstPush() = runTest {
        history()
        val kept = db.hours.values.map { it.seconds }
        server.beforePush = { throw ApiError(0, ApiError.NETWORK, "no answer") }
        server.refuse = { if (it == "setSync:off") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(0) { runner().turnOn() }
        // re-keyed to the server's id by the first join, but every hour is still here
        assertEquals("the local history stays", kept, db.hours.values.map { it.seconds })
        assertFalse(Everyday.syncChoice(db))
        assertNull(Everyday.notice(db))
    }

    /**
     * Review of the #33 fixes: after that failed first push the phone keeps its server device id and queued outbox, but
     * nothing ever reached the server; a second turn-on answered unlinked on the device list still keeps the hours.
     */
    @Test fun aSecondTurnOnAfterAFailedFirstPushStillKeepsNeverSyncedHistory() = runTest {
        history()
        val kept = db.hours.values.map { it.seconds }
        var erasedCalls = 0
        val r = EverydayRunner({ store }, api, { "Pixel" }, { now }, { utc }, erased = { erasedCalls++ })
        server.beforePush = { throw ApiError(0, ApiError.NETWORK, "no answer") }
        server.refuse = { if (it == "setSync:off") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(0) { r.turnOn() }
        assertNotNull("the device id is still kept", db.kv(Everyday.DEVICE))

        server.beforePush = null
        server.refuse = { if (it == "devices") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(401) { r.turnOn() }

        assertEquals("nothing reached the server: the history stays", kept, db.hours.values.map { it.seconds })
        assertFalse(Everyday.syncChoice(db))
        assertNull("no unlinked notice: nothing was erased", Everyday.notice(db))
        assertEquals(0, erasedCalls)
    }

    /** A phone that did sync before still erases when turning on again finds it unlinked. */
    @Test fun aPhoneThatSyncedBeforeStillErasesWhenTurningOnFindsItUnlinked() = runTest {
        var erasedCalls = 0
        val r = EverydayRunner({ store }, api, { "Pixel" }, { now }, { utc }, erased = { erasedCalls++ })
        syncedWithData(r)
        r.turnOff()
        server.refuse = { if (it == "devices") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }

        failsWith(401) { r.turnOn() }

        assertErased()
        assertEquals("the reminders went: the alarm is set again", 1, erasedCalls)
    }

    /** Review 6: a background erase (the job's round) sets the reminder alarm again; an answer that erases nothing doesn't. */
    @Test fun anUnlinkedEraseInTheRoundAsksForAReminderCheckOnce() = runTest {
        var erasedCalls = 0
        val r = EverydayRunner({ store }, api, { "Pixel" }, { now }, { utc }, erased = { erasedCalls++ })
        syncedWithData(r)
        server.refuse = { if (it == "pull" || it == "deleteAll") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(401) { r.round() }
        assertEquals(1, erasedCalls)
        runCatching { r.deleteEverything() } // a second unlinked answer erases nothing more
        assertEquals(1, erasedCalls)
    }

    /** Review 7: the notice is kept as its kind, so the copy can change; one stored as copy by an earlier build still reads. */
    @Test fun theNoticeIsStoredAsAKindAndAnOldCopyStillReads() = runTest {
        val r = runner()
        syncedWithData(r)
        server.refuse = { if (it == "pull") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(401) { r.round() }
        assertEquals(Everyday.NOTICE_UNLINKED, db.kv(Everyday.NOTICE))

        db.setKv(
            Everyday.NOTICE,
            "This phone was unlinked from your account on another device, so its screen time and reminders were erased here and sync is off. Sign in again to turn sync back on.",
        )
        assertEquals(Everyday.NOTICE_UNLINKED, Everyday.noticeKind(db))
        assertEquals("rewritten as its kind", Everyday.NOTICE_UNLINKED, db.kv(Everyday.NOTICE))
        assertTrue(UnlinkedNotice { store }.pending())

        db.setKv(Everyday.NOTICE, "This phone was removed from your account. Sync is off; turn it on again.")
        assertEquals(EverydayRunner.REMOVED, Everyday.notice(db))
        assertEquals(Everyday.NOTICE_REMOVED, db.kv(Everyday.NOTICE))
    }

    @Test fun deviceUnlinkedOnTheSwitchOffErases() = runTest {
        val r = runner()
        syncedWithData(r)
        server.refuse = { if (it == "setSync:off") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        r.turnOff() // no error for the person: off here either way
        assertErased()
    }

    @Test fun deviceUnlinkedOnThePresencePingErases() = runTest {
        val r = runner()
        syncedWithData(r)
        ping = Ping(now, now)
        server.refuse = { if (it == "putPresence") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(401) { r.round() }
        assertErased()
    }

    @Test fun aPlain401MeansSignInAgainAndErasesNothing() = runTest {
        val r = runner()
        val id = syncedWithData(r)
        server.refuse = { if (it == "pull") ApiError(401, "unauthorized", "You're signed out. Sign in again.") else null }

        failsWith(401) { r.round() }

        assertEquals(id, db.kv(Everyday.DEVICE))
        assertTrue(Everyday.syncChoice(db))
        assertTrue(db.hours.isNotEmpty())
        assertEquals(1, db.outboxRows.values.count { it.t == "usage_hour" })
        assertNull(Everyday.notice(db))
    }

    /**
     * #40 item 5: a reminder notification that had fired stayed in the shade after Delete everything and after the
     * on-phone delete. Both now tell the app the data went ([EverydayRunner] `erased`: it clears the reminder
     * notifications and sets the alarm again), as the unlinked erase already did; a delete that failed doesn't.
     */
    @Test fun bothDeletesTellTheAppTheDataWentSoItsNotificationsGo() = runTest {
        var erasedCalls = 0
        val r = EverydayRunner({ store }, api, { "Pixel" }, { now }, { utc }, erased = { erasedCalls++ })
        syncedWithData(r)
        r.deleteEverything()
        assertEquals(1, erasedCalls)
        r.deleteLocal()
        assertEquals(2, erasedCalls)
        server.refuse = { if (it == "deleteAll") ApiError(500, "server", "no") else null }
        failsWith(500) { r.deleteEverything() }
        assertEquals("nothing deleted: the notifications stay", 2, erasedCalls)
    }

    // ---- the reminder zone survives erases (device pass finding 2) ----

    private fun zone(): String? =
        (db.fields(com.onelifestack.core.sync.FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone")?.v as? com.onelifestack.core.contract.JsonString)?.value

    private fun setZone(id: String, z: String) =
        store.tx { Own.settings(store, id, mapOf("timezone" to com.onelifestack.core.contract.JsonString(z)), now) }

    @Test fun deleteEverythingKeepsThisPhonesZoneAndItSurvivesTheNextRound() = runTest {
        val r = runner()
        val id = syncedWithData(r)
        setZone(id, "Asia/Kolkata")
        r.round()
        r.deleteEverything()
        assertEquals("Asia/Kolkata", zone())
        assertTrue("other settings went", db.fields(com.onelifestack.core.sync.FieldTable.SETTINGS, Own.SETTINGS_ID)!!.keys == setOf("timezone"))
        r.round() // the pull sees the wipe point: the kept zone is stamped after it
        assertEquals("Asia/Kolkata", zone())
        assertTrue("the zone went back up", server.log.any { it.change.t == "settings" && "timezone" in it.change.body.toString() && "Asia/Kolkata" in it.change.body.toString() })
    }

    @Test fun anUnlinkEraseKeepsThisPhonesZone() = runTest {
        val r = runner()
        val id = syncedWithData(r)
        setZone(id, "Asia/Kolkata")
        server.refuse = { if (it == "pull") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        failsWith(401) { r.round() }
        assertErased()
        assertEquals("Asia/Kolkata", zone())
    }

    @Test fun theOnPhoneDeleteKeepsThisPhonesZone() = runTest {
        history()
        setZone(LocalDevice.id(store), "Asia/Kolkata")
        runner().deleteLocal()
        assertTrue(db.hours.isEmpty())
        assertEquals("Asia/Kolkata", zone())
    }

    /** No zone stored before the erase: the phone's zone is guessed even signed in with sync on (#16/#20 rule). */
    @Test fun anEraseWithNoZoneGuessesThePhonesZoneEvenWithSyncOn() = runTest {
        val tokyo = ZoneId.of("Asia/Tokyo")
        val r = EverydayRunner({ store }, api, { "Pixel" }, { now }, { tokyo })
        val id = syncedWithData(r)
        assertNull(zone())
        r.deleteEverything()
        assertEquals("Asia/Tokyo", zone())
        // a guess (review of #36, 3): the lowest stamp, so a zone the account gets from any device wins
        val field = db.fields(com.onelifestack.core.sync.FieldTable.SETTINGS, Own.SETTINGS_ID)!!.getValue("timezone")
        assertEquals(Own.madeUpHlc(id), field.h)
        r.round() // the pull sees the wipe point this delete already folded: the guess isn't forgotten
        assertEquals("Asia/Tokyo", zone())

        server.refuse = { if (it == "pull") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        store.tx { db.deleteFields(com.onelifestack.core.sync.FieldTable.SETTINGS, Own.SETTINGS_ID) }
        failsWith(401) { r.round() }
        assertEquals("Asia/Tokyo", zone())
    }

    // ---- a server that never answers ----

    @Test fun aHungServerEndsTheRoundAndDeleteEverythingStillRuns() = runTest {
        history()
        val r = runner()
        r.turnOn()
        server.hang = true
        val start = currentTime
        val e = failsWith(0) { r.round() }
        assertEquals(Everyday.TIMEOUT, e.code)
        assertEquals("bounded by the round's limit", Everyday.TIMEOUT_MS, currentTime - start)
        server.hang = false
        // the lock was let go: delete everything goes through
        val wiped = Everyday.deleteEverything(db, api)
        assertTrue(Everyday.SERVER_HLC.matches(wiped))
    }

    @Test fun aHungServerEndsTurningOnWithSyncOff() = runTest {
        history()
        server.hang = true
        val e = failsWith(0) { runner().turnOn() }
        assertEquals(Everyday.TIMEOUT, e.code)
        assertFalse(Everyday.syncChoice(db))
        server.hang = false
        Everyday.deleteEverything(db, api) // nothing is left holding the lock
    }
}
