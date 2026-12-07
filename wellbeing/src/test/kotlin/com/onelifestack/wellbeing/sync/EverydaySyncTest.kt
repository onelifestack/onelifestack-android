package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.net.ApiError
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.wellbeing.usage.MemoryLocalStore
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

/** Everyday sync against the server's rules (FakeEverydayServer): the round, the device, the wipe, retention. */
class EverydaySyncTest {
    private val utc = ZoneId.of("UTC")
    private var now = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli()
    private var serverNow = now
    private val server = FakeEverydayServer { serverNow }
    private val hour = Instant.parse("2026-12-05T09:00:00Z").toEpochMilli()
    private val day = 24 * 3_600_000L

    /** A phone with this app: its store as the app wraps it, signed in as [session]. */
    private inner class Phone(session: String) {
        val db = MemoryLocalStore()
        val store = NoOutbox(db)
        val api = server.client(session)
        val local: String = LocalDevice.id(db)

        suspend fun join(sync: Boolean = true): String {
            db.setKv(Everyday.SYNC, if (sync) "on" else "off")
            return Everyday.ensureDevice(db, api, "Pixel", { now }, utc)
        }

        val id get() = LocalDevice.id(db)

        fun sync() = EverydaySync(db, api, id, { now }, { utc })

        suspend fun round() = sync().round()

        fun hour(app: String, at: Long = hour, seconds: Int = 60) = store.tx { Own.hour(store, id, app, at, seconds, now) }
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

    @Test fun pushesInBatchesAndResumes() = runTest {
        val a = Phone("a")
        a.join()
        a.store.tx { repeat(1200) { Own.hour(a.store, a.id, "com.app$it", hour, 60, now) } }
        assertEquals(1200, a.db.outboxRows.size)
        server.beforePush = { n -> if (n == 2) throw ApiError(0, ApiError.NETWORK, "no answer") }
        failsWith(0) { a.round() }
        assertEquals(listOf(500), server.batches)
        assertEquals("batches 2 and 3 stay queued", 700, a.db.outboxRows.size)

        server.beforePush = null
        val r = a.round()
        assertEquals(listOf(500, 500, 200), server.batches)
        assertEquals(700, r.pushed)
        assertEquals("batch 1 is not sent again", 0, r.skipped)
        assertEquals(1200, server.log.size)
        assertTrue(a.db.outboxRows.isEmpty())
    }

    @Test fun pullsAndMerges() = runTest {
        val b = Phone("b")
        b.join()
        b.hour("com.b", seconds = 300)
        b.store.tx { Own.reminder(b.store, b.id, "r1", mapOf("title" to JsonString("Stretch")), now) }
        assertEquals(2, b.round().pushed)

        server.pageSize = 1 // every page but the last says there is more
        val a = Phone("a")
        a.join()
        val r = a.round()
        assertEquals(2, r.pulled)
        assertTrue(r.changed)
        assertEquals(300, a.db.hour(b.id, "com.b", hour)!!.seconds)
        assertEquals(JsonString("Stretch"), a.db.reminders.getValue("r1").getValue("title").v)
        assertEquals(server.log.last().seq.toString(), a.db.kv(Everyday.CURSOR))
        // the clock moved up to what came in: an edit here stamps after it
        val theirs = a.db.reminders.getValue("r1").getValue("title").h
        assertTrue(a.db.kv(Own.HLC_KEY)!! >= theirs)
        a.store.tx { Own.reminder(a.store, a.id, "r1", mapOf("title" to JsonString("Walk")), now - 60_000) }
        assertTrue(a.db.reminders.getValue("r1").getValue("title").h > theirs)

        val again = a.round()
        assertEquals(1, again.pushed) // its own edit; its pull then sees only it
        val third = a.round()
        assertEquals(1, third.pulled)
        assertFalse(third.changed)
    }

    @Test fun syncOffNoCalls() = runTest {
        val a = Phone("a")
        a.join(sync = false)
        a.hour("com.a")
        val before = server.calls
        val r = a.round()
        assertTrue(r.paused)
        assertEquals("no api call at all", before, server.calls)
        assertEquals("kept for when it is switched on", 1, a.db.outboxRows.size)
        assertTrue("ensureDevice never switches a device off on its own", server.dev(a.id).sync)
    }

    @Test fun pausedOnTheServerSendsNothing() = runTest {
        val a = Phone("a")
        a.join()
        server.dev(a.id).sync = false // switched off from another device
        a.hour("com.a")
        assertTrue(a.round().paused)
        assertEquals(0, server.pushCalls)
        assertEquals(1, a.db.outboxRows.size)
        // switched off between the list and the push: 409, the outbox is kept
        server.dev(a.id).sync = true
        server.afterList = { server.dev(a.id).sync = false }
        assertTrue(a.round().paused)
        assertEquals(1, a.db.outboxRows.size)
    }

    @Test fun afterServerWipeStalePushSkippedAndLocalKeepsNew() = runTest {
        val a = Phone("a")
        a.join()
        a.hour("com.old")
        a.round()
        a.hour("com.stale") // made offline, before the wipe: never sent
        a.db.putPickups("2026-12-05", 5)
        // another device deletes everything; the server's clock is a minute ahead of this phone's
        serverNow = now + 60_000
        val wipedAt = Everyday.deleteEverything(Phone("b").also { it.join() }.db, server.client("b"))
        // this phone's clock jumps past the wipe point (or a new change was made after it): that one stays
        now += 120_000
        a.hour("com.new")

        val r = a.round()
        assertEquals(wipedAt, a.db.kv(Everyday.WIPED))
        assertNull("stamped before the wipe: gone here too", a.db.hour(a.id, "com.old", hour))
        assertNull(a.db.hour(a.id, "com.stale", hour))
        assertNotNull("stamped after it: kept", a.db.hour(a.id, "com.new", hour))
        assertTrue("this phone's pickups go with everything else", a.db.pickupRows.isEmpty())
        assertEquals("only the new change is sent", 1, r.pushed)
        assertEquals(listOf("com.new"), server.log.map { ((it.change.body as JsonObject)["appId"] as JsonString).value })

        // a stale change the server still gets is skipped there
        val stale = Change("usage_hour", "${a.id}|com.x|$hour", "${(now - 600_000).toString().padStart(13, '0')}-0000-${a.id}", JsonObject.of())
        assertEquals(PushResult(0, 1), a.api.push(a.id, listOf(stale)))

        // a later change is stamped after the wipe point and sent (the fold itself: deleteEverything…, wipedAtFolded…)
        now -= 120_000
        a.hour("com.later")
        assertTrue(a.db.hour(a.id, "com.later", hour)!!.hlc!! > wipedAt)
        assertEquals(1, a.round().pushed)
    }

    @Test fun olderThan13MonthsNotUploadedAndPruned() = runTest {
        val a = Phone("a")
        val old = hour - 400 * day
        val recent = hour - 10 * day
        a.store.tx {
            for (at in listOf(old, recent)) {
                Own.hour(a.store, a.local, "com.a", at, 60, now)
                Own.session(a.store, SessionRec("${a.local}|com.a|$at", a.local, "com.a", at, at + 60_000, null), now)
                Own.event(a.store, a.local, "r1", "slot-$at", "done", at, now)
            }
        }
        assertTrue("nothing queued before there is an account device", a.db.outboxRows.isEmpty())
        val id = a.join()
        val sent = a.db.outboxRows.values.filter { it.t in setOf("usage_hour", "session", "reminder_event") }
        assertEquals(3, sent.size)
        assertTrue(sent.all { it.id.contains(recent.toString()) })
        a.round()
        assertTrue(server.log.none { it.change.id.contains(old.toString()) })
        assertEquals(listOf(recent), a.db.hours.values.map { it.hourStart })
        assertEquals(listOf(recent), a.db.sessions.values.map { it.start })
        assertEquals(listOf(recent), a.db.events.values.map { it.at })
        assertTrue(a.db.hours.values.all { it.deviceId == id })
    }

    @Test fun firstJoinQueuesTheHistoryUnderTheServerId() = runTest {
        val a = Phone("a")
        a.store.tx {
            Own.hour(a.store, a.local, "com.a", hour, 120, now)
            Own.madeUpApp(a.store, a.local, "com.a", "A")
            Own.deviceMeta(a.store, a.local, "Pixel", "ok", now, mapOf("2026-12-05" to 2L), now)
            Own.reminder(a.store, a.local, "r1", mapOf("title" to JsonString("Water"), "on" to com.onelifestack.core.contract.JsonBool(true)), now)
            Own.reminder(a.store, null, "r2", mapOf("title" to JsonString("Pending")), now) // kept with no stamp
            Own.settings(a.store, a.local, mapOf("timezone" to JsonString("UTC")), now, madeUp = true)
        }
        val id = a.join()
        assertNotEquals(a.local, id)
        val out = a.db.outboxRows.values.toList()
        assertEquals(setOf("usage_hour", "app_meta", "device_meta", "reminder", "settings"), out.map { it.t }.toSet())
        assertTrue(out.all { it.hlc.endsWith("-$id") })
        assertEquals(2, out.count { it.t == "reminder" }) // r1 as stored, r2 stamped now
        val r = a.round()
        assertEquals(out.size, r.pushed)
        assertEquals(0, r.skipped)
        // writes go on being queued now that there is a server device
        a.hour("com.b")
        assertEquals(1, a.db.outboxRows.size)
    }

    @Test fun unlinked404RegistersAgainAndReKeys() = runTest {
        val a = Phone("a")
        val first = a.join()
        a.hour("com.a")
        a.round()
        a.hour("com.b")
        // unlinked from another device between the list and the push: the push answers 404
        server.afterList = { server.unlink(first) }
        val r = a.round()
        assertTrue(r.unlinked)
        assertEquals(1, a.db.outboxRows.size)

        val second = a.join(sync = true).also { assertEquals(it, a.id) }
        assertNotEquals(first, second)
        assertEquals("a lost phone comes back paused", "off", a.db.kv(Everyday.SYNC))
        assertTrue("never switched off by ensureDevice", server.dev(second).sync)
        assertTrue(a.db.hours.values.all { it.deviceId == second && it.hlc!!.endsWith("-$second") })
        assertTrue(a.db.outboxRows.values.all { it.hlc.endsWith("-$second") && !it.id.contains(first) })
        assertTrue(a.round().paused)

        Everyday.setSync(a.db, a.api, second, true)
        assertEquals("on", a.db.kv(Everyday.SYNC))
        val after = a.round()
        assertTrue(after.pushed > 0)
        assertTrue(server.log.filter { it.deviceId == second }.all { !it.change.id.contains(first) })
    }

    @Test fun reRegistrationDoesNotUploadTheHistoryAgain() = runTest {
        val a = Phone("a")
        val first = a.join()
        a.hour("com.a")
        a.hour("com.b")
        assertEquals(2, a.round().pushed)
        a.hour("com.c") // still pending when the phone is unlinked
        server.unlink(first)
        assertTrue(a.round().unlinked)

        val second = a.join()
        assertNotEquals(first, second)
        assertEquals("only the pending change, re-keyed", 1, a.db.outboxRows.size)
        assertEquals("$second|com.c|$hour", a.db.outboxRows.values.single().id)
        assertEquals(first, a.db.kv(Everyday.FORMER_IDS))
        Everyday.setSync(a.db, a.api, second, true)
        val r = a.round()
        assertEquals(1, r.pushed)
        assertEquals(listOf("$second|com.c|$hour"), server.log.filter { it.deviceId == second }.map { it.change.id })
    }

    @Test fun ownChangesUnderAFormerIdAreNotStoredTwice() = runTest {
        val a = Phone("a")
        val first = a.join()
        a.hour("com.a", seconds = 120)
        a.store.tx { Own.event(a.store, a.id, "r1", "s1", "done", hour, now) }
        a.store.tx { Own.deviceMeta(a.store, a.id, "Pixel", "ok", now, null, now) }
        a.round() // pushed under the first id; this phone has not pulled them back yet
        server.unlink(first)
        val second = a.join()
        Everyday.setSync(a.db, a.api, second, true)
        val r = a.round()
        assertTrue(r.pulled >= 3)
        assertTrue(a.db.hours.values.none { it.deviceId == first })
        assertTrue(a.db.events.values.none { it.deviceId == first })
        assertNull(a.db.device(first))
        assertEquals(120, a.db.hour(second, "com.a", hour)!!.seconds)
        assertEquals(1, a.db.events.size)
        assertEquals(1, a.db.devices.size)
        assertEquals("the log is read past them", server.log.last().seq.toString(), a.db.kv(Everyday.CURSOR))
    }

    @Test fun firstJoinAfterAnOldWipeKeepsAndUploadsLocalHistory() = runTest {
        // the account was wiped earlier (from another device); this phone has three months of local-only history
        val b = Phone("b")
        b.join()
        val wipedAt = Everyday.deleteEverything(b.db, b.api)
        val a = Phone("a")
        val t0 = now
        for (d in 90 downTo 1) a.store.tx { Own.hour(a.store, a.local, "com.a", hour - d * day, 60, t0 - d * day) }
        a.store.tx {
            Own.session(a.store, SessionRec("${a.local}|com.a|${hour - day}", a.local, "com.a", hour - day, hour - day + 60_000, null), t0 - day)
            Own.event(a.store, a.local, "r1", "s1", "done", hour - day, t0 - day)
            Own.madeUpApp(a.store, a.local, "com.a", "A")
            Own.deviceMeta(a.store, a.local, "Pixel", "ok", t0 - day, null, t0 - day)
            Own.reminder(a.store, a.local, "r1", mapOf("title" to JsonString("Water")), t0 - day)
            Own.reminder(a.store, null, "r2", mapOf("title" to JsonString("Pending")), t0 - day)
        }
        assertTrue(a.db.hours.values.all { it.hlc!! < wipedAt })
        now -= 10 * 60_000 // this phone's clock a little behind the server's

        val id = a.join()
        assertEquals(wipedAt, a.db.kv(Everyday.WIPED))
        assertTrue("every queued change stamps after the wipe", a.db.outboxRows.values.all { it.hlc > wipedAt })
        assertTrue("and so does every row", a.db.hours.values.all { it.hlc!! > wipedAt })
        val queued = a.db.outboxRows.size
        val r = a.round()
        assertEquals(queued, r.pushed)
        assertEquals("accepted, not skipped", 0, r.skipped)
        assertEquals("nothing local deleted", 90, a.db.hours.size)
        assertEquals(1, a.db.sessions.size)
        assertEquals(1, a.db.events.size)
        assertNotNull(a.db.device(id))
        assertNotNull(a.db.app("com.a"))
        assertEquals(2, a.db.reminders.size)
        assertEquals(90, server.log.count { it.change.t == "usage_hour" && it.deviceId == id })
    }

    @Test fun unlinkedWhenTheListNoLongerHasIt() = runTest {
        val a = Phone("a")
        val id = a.join()
        server.unlink(id)
        assertTrue(a.round().unlinked)
        assertEquals(0, server.pushCalls)
    }

    @Test fun borrowedSessionTakesTheCurrentDevice() = runTest {
        // the main app registered this sign-in's device while this app was starting: register answers 409
        val a = Phone("main")
        var main = ""
        server.beforeRegister = { main = server.addDevice("main") }
        val id = a.join()
        assertEquals(main, id)
        assertEquals(1, server.devs.size)
        assertEquals(main, a.db.kv(Everyday.DEVICE))

        // already listed as current: taken without registering
        val b = Phone("main")
        val before = server.registerCalls
        assertEquals(main, b.join())
        assertEquals(before, server.registerCalls)
    }

    @Test fun deleteEverythingEmptiesLocalAndFoldsWipedAt() = runTest {
        val a = Phone("a")
        a.join()
        a.hour("com.a")
        a.store.tx { Own.reminder(a.store, a.id, "r1", mapOf("title" to JsonString("Water")), now) }
        a.round()
        a.hour("com.b") // unsent
        a.db.putPickups("2026-12-05", 3)
        serverNow = now + 3 * day // the server's clock far ahead of this phone's
        val wipedAt = Everyday.deleteEverything(a.db, a.api)
        assertTrue(wipedAt.endsWith("-server"))
        assertTrue(server.log.isEmpty())
        for (m in listOf(a.db.hours, a.db.sessions, a.db.apps, a.db.devices, a.db.events, a.db.reminders, a.db.settings, a.db.outboxRows, a.db.pickupRows)) {
            assertTrue(m.toString(), m.isEmpty())
        }
        assertNull(a.db.kv(Everyday.CURSOR))
        // folded and kept (review of #36, 3): the next pull doesn't forget again what this phone wrote since
        assertEquals(wipedAt, a.db.kv(Everyday.WIPED))
        assertEquals("the device and the choice stay", "on", a.db.kv(Everyday.SYNC))
        assertNotNull(a.db.kv(Everyday.DEVICE))
        assertEquals(wipedAt, a.db.kv(Own.HLC_KEY))

        a.hour("com.c")
        val stamp = a.db.hour(a.id, "com.c", hour)!!.hlc!!
        assertTrue("$stamp after $wipedAt", stamp > wipedAt)
        val r = a.round()
        assertEquals(1, r.pushed)
        assertEquals(0, r.skipped)
        assertNotNull("the next pull's wipe keeps it", a.db.hour(a.id, "com.c", hour))
    }

    @Test fun unsendableChangesAreDroppedNotJammed() = runTest {
        val a = Phone("a")
        a.join()
        val good = { app: String -> Own.hourChange(com.onelifestack.core.sync.UsageHourRec(a.id, app, hour, 60, null), Own.nextHlc(a.db, a.id, now)) }
        a.db.tx {
            a.db.queue(good("com.1"))
            a.db.queue(good("com.nul").let { it.copy(body = JsonObject.of("appId" to JsonString("a\u0000b"))) })
            a.db.queue(good("com.hlc").copy(hlc = "12-0000-${a.id}"))
            a.db.queue(good("com.big").copy(body = JsonObject.of("appId" to JsonString("x".repeat(950 * 1024)))))
            a.db.queue(good("com.type").copy(t = "bogus"))
            a.db.queue(good("com.key").copy(body = JsonObject.of("a\u0000" to JsonString("x"))))
            a.db.queue(good("com.2"))
            a.db.queue(good("com.id").copy(id = ""))
        }
        val r = a.round()
        assertEquals(2, r.pushed)
        assertEquals(6, r.skipped)
        assertTrue(a.db.outboxRows.isEmpty())
        assertEquals(listOf(2), server.batches)
        assertEquals(0, a.round().pushed)
    }

    @Test fun wipedAtFoldedEvenWhenAhead() = runTest {
        val a = Phone("a")
        a.join()
        a.round()
        // a device whose clock is five days ahead pushed a change; then "delete everything" with the server three days ahead
        val b = Phone("b")
        b.join()
        val ahead = Change("usage_hour", "${b.id}|com.f|$hour", "${(now + 5 * day)}-0000-${b.id}",
            JsonObject.of("deviceId" to JsonString(b.id), "appId" to JsonString("com.f"), "hourStart" to com.onelifestack.core.contract.JsonNumber(hour), "seconds" to com.onelifestack.core.contract.JsonNumber(60)))
        serverNow = now + 3 * day
        val wipedAt = Everyday.deleteEverything(b.db, b.api)
        b.api.push(b.id, listOf(ahead))

        a.round()
        assertNotNull(a.db.hour(b.id, "com.f", hour))
        assertEquals("the wipe point is followed, a peer's stamp five days ahead is not", wipedAt, a.db.kv(Own.HLC_KEY))
        a.hour("com.a")
        assertTrue(a.db.hour(a.id, "com.a", hour)!!.hlc!! > wipedAt)
        assertEquals(1, a.round().pushed)
    }

    @Test fun noOutboxQueuesOnlyOnceThereIsAServerDevice() {
        val db = MemoryLocalStore()
        val store = NoOutbox(db)
        val me = LocalDevice.id(db)
        store.tx { Own.hour(store, me, "com.a", hour, 60, now) }
        assertTrue(db.outboxRows.isEmpty())
        db.setKv(Everyday.DEVICE, "7c9e6679-7425-40de-944b-e07fc1f90ae7")
        db.setKv(Everyday.SYNC, "off") // paused: still queued, just not sent
        store.tx { Own.hour(store, me, "com.b", hour, 60, now) }
        assertEquals(1, db.outboxRows.size)
    }

    @Test fun presenceIsPartOfTheApi() = runTest {
        val a = Phone("a")
        val id = a.join()
        a.api.putPresence(id, now, now - 60_000, "r1|slot")
        assertEquals(listOf(PresenceView(id, now, now - 60_000, "r1|slot", serverNow)), a.api.presence())
    }
}
