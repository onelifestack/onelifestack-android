package com.onelifestack.android.sync

import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.DataKey
import com.onelifestack.core.contract.DeviceKeys
import com.onelifestack.core.contract.Envelope
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonString
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.usage.MemoryLocalStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Plan 4 phase 4: the sync engine on the fake relay, case for case with the web's `sync/engine.test.ts`. */
class SyncEngineTest {
    private val a = "aaaaaaaa-0000-4000-8000-000000000001"
    private val b = "bbbbbbbb-0000-4000-8000-000000000002"
    private val c = "cccccccc-0000-4000-8000-000000000003"
    private val x = "dddddddd-0000-4000-8000-000000000004"

    private val water = Reminder(
        "r1", "Drink water", "A glass now", "droplet", Reminder.Trigger.Clock(60, emptyList()), List(7) { true },
        "09:00", "19:00", null, false, true,
    )

    private val dataKey = DataKey.derive(ByteArray(16) { 7 })
    private val relay = FakeRelay(3) // small pages, so paging runs
    private var clock = 1_800_000_000_000L
    private fun now() = ++clock
    private val logs = mutableListOf<String>()

    inner class Dev(val id: String, join: Boolean = true, val skew: Long = 0) {
        val db = MemoryLocalStore()
        val keys = DeviceKeys.generate()
        var transport: Transport = relay.transportFor(id)
        val engine get() = SyncEngine(db, transport, dataKey, id, keys, { now() + skew }, { logs += it })
        val reminders = SyncedReminders({ db }, { id }, { now() + skew })

        init {
            if (join) relay.addDevice(id, keys.signPub)
        }

        fun round() = runBlocking { engine.round() }
        fun titles() = reminders.all().map { it.title }
        fun ids() = reminders.all().map { it.id }
    }

    @Test fun aReminderSavedOnAReachesB() {
        val da = Dev(a)
        val db = Dev(b)
        da.reminders.put(listOf(water))
        val ra = da.round()
        assertFalse(ra.paused || ra.unlinked)
        assertEquals(0, ra.skipped)
        assertTrue(ra.pushed > 0)
        assertTrue(da.db.outboxRows.isEmpty())
        val rb = db.round()
        assertTrue(rb.changed)
        assertTrue(rb.pulled > 0)
        assertEquals(listOf("Drink water"), db.titles())
        assertTrue(relay.mailbox(b).isEmpty()) // acked
        val quiet = db.round()
        assertEquals(0, quiet.pulled)
        assertFalse(quiet.changed)
    }

    /** A joined phone's zone guess waits for a pull that read everything (JobZoneTest): the round says so. */
    @Test fun aRoundThatReadEverythingMarksTheAccountRead() {
        val da = Dev(a)
        assertFalse(da.reminders.accountRead())
        da.round()
        assertTrue(da.reminders.accountRead())
    }

    @Test fun twoDevicesExchangeRecordsBothWays() {
        val phone = Dev(a)
        val laptop = Dev(b)
        phone.db.tx {
            Own.session(phone.db, SessionRec("$a|com.a|0", a, "com.a", 0, 600_000, null), now())
            Own.hour(phone.db, a, "com.a", 0, 600, now())
            Own.madeUpApp(phone.db, a, "com.a", "App A")
            Own.deviceMeta(phone.db, a, "Pixel", "ok", 600_000, mapOf("2026-12-01" to 3L), now())
        }
        laptop.reminders.put(listOf(water))
        laptop.db.tx { Own.event(laptop.db, b, "r1", "2026-12-01@09:00", "done", 5, now()) }
        phone.round()
        laptop.round()
        phone.round()
        assertEquals(600, laptop.db.hour(a, "com.a", 0)!!.seconds)
        assertEquals(a, laptop.db.session("$a|com.a|0")!!.deviceId)
        assertEquals("App A", laptop.db.app("com.a")!!.name)
        assertEquals(DeviceRec(a, "Pixel", "android", 600_000, "ok", mapOf("2026-12-01" to 3L), phone.db.device(a)!!.hlc), laptop.db.device(a))
        assertEquals(listOf("Drink water"), phone.titles())
        assertEquals(1, phone.db.events.size)
        // received records keep the sender's stamps
        assertEquals(phone.db.hour(a, "com.a", 0)!!.hlc, laptop.db.hour(a, "com.a", 0)!!.hlc)
        assertTrue(laptop.db.outboxRows.isEmpty() && phone.db.outboxRows.isEmpty())
        assertFalse("the relay never saw plaintext", relay.plaintextSeen("Drink water") || relay.plaintextSeen("com.a"))
    }

    @Test fun aMadeUpAppMetaNeverBeatsARealOneAndAPickedCategoryWinsEverywhere() {
        val phone = Dev(a)
        val laptop = Dev(b)
        laptop.db.tx { Own.setCategory(laptop.db, b, "com.a", "Work", now()) } // real, from the laptop
        phone.db.tx { Own.madeUpApp(phone.db, a, "com.a", "App A") } // made up later on the phone, before it heard
        phone.round()
        laptop.round()
        phone.round()
        assertEquals("Work", laptop.db.app("com.a")!!.category)
        assertEquals("Work", phone.db.app("com.a")!!.category)
        phone.db.tx { Own.setCategory(phone.db, a, "com.a", "Games", now()) } // the person picks on the phone
        phone.round()
        laptop.round()
        assertEquals("Games", laptop.db.app("com.a")!!.category)
    }

    @Test fun aRedeliveredBatchAddsNothing() {
        val da = Dev(a)
        val db = Dev(b)
        da.reminders.put(listOf(water))
        da.db.tx { Own.hour(da.db, a, "com.a", 0, 900, now()) }
        da.round()
        val sent = relay.sends.last { it.from == a && it.to == null }.envelope
        assertTrue(db.round().changed)
        val before = Triple(db.db.hours.toMap(), db.db.reminders.toMap(), db.db.kvs[Own.HLC_KEY])
        relay.inject(b, a, sent) // the relay hands the same batch over again
        val again = db.round()
        assertEquals(1, again.pulled)
        assertFalse(again.changed)
        assertEquals(before, Triple(db.db.hours.toMap(), db.db.reminders.toMap(), db.db.kvs[Own.HLC_KEY]))
    }

    @Test fun aPausedDevicePullsAndSendsNothingThenGetsWhatQueuedMeanwhile() {
        val da = Dev(a)
        val db = Dev(b)
        da.round()
        db.round()
        relay.setSync(b, false)
        da.reminders.put(listOf(water))
        db.reminders.put(listOf(water.copy(id = "r2", title = "Stretch")))
        da.round()
        val paused = db.round()
        assertEquals(RoundResult(paused = true), paused)
        assertEquals(listOf("r2"), db.ids()) // only its own
        assertEquals(1, db.db.outboxRows.size) // kept for later
        relay.setSync(b, true)
        assertFalse(db.round().paused)
        assertEquals(listOf("r1", "r2"), db.ids())
        da.round()
        assertEquals(listOf("r1", "r2"), da.ids())
    }

    @Test fun skipsATamperedBatchAndOneFromAnUnknownSenderAcksThemAndAppliesTheNextGoodOne() {
        val da = Dev(a)
        val db = Dev(b)
        da.round()
        db.round()
        val evil = listOf(Change("reminder", "evil", "9999999999999-0000-x", Json.parse("""{"title":{"v":"Pwned","h":"9999999999999-0000-x"}}""")))
        val env = Envelope.seal(dataKey, da.keys, a, 900, evil)
        val flipped = env.sealed.toCharArray().also { it[10] = if (it[10] == 'A') 'B' else 'A' }.concatToString()
        relay.inject(b, a, env.copy(sealed = flipped))
        relay.inject(b, x, Envelope.seal(dataKey, DeviceKeys.generate(), x, 1, evil))
        da.reminders.put(listOf(water))
        da.round()
        val r = db.round()
        assertEquals(2, r.skipped)
        assertTrue(r.changed)
        assertEquals(listOf("r1"), db.ids())
        assertTrue(relay.mailbox(b).isEmpty())
        val next = db.round()
        assertEquals(0, next.skipped + next.pulled)
    }

    @Test fun skipsABatchFromARevokedSenderAndOneWhoseEnvelopeNamesAnotherSender() {
        Dev(a).let { da ->
            val db = Dev(b)
            val dx = Dev(x)
            dx.reminders.put(listOf(water.copy(id = "from-revoked")))
            dx.round()
            relay.remove(x) // revoked: gone from the list, its batches still queued for B
            val spoof = Envelope.seal(
                dataKey, da.keys, a, 77,
                listOf(Change("device_meta", c, "2", Json.parse("""{"deviceId":"$c","name":"Spoof","kind":"web","usageUntil":null,"tracking":"none"}"""))),
            )
            relay.addDevice(c, da.keys.signPub) // the relay says C sent it, with A's key; the signed envelope names A
            relay.inject(b, c, spoof)
            val r = db.round()
            assertTrue(r.skipped >= 2)
            assertEquals(0, r.pulled)
            assertTrue(db.ids().isEmpty())
            assertTrue(db.db.devices.isEmpty())
            assertTrue(relay.mailbox(b).isEmpty())
        }
    }

    @Test fun aNewDeviceGetsTheFullCopyOnceWithAnotherDevicesEventsToo() {
        val da = Dev(a)
        val db = Dev(b)
        da.reminders.put(listOf(water))
        da.reminders.put(listOf(water.copy(title = "Drink more water")))
        da.db.tx {
            Own.event(da.db, a, "r1", "2026-11-30@09:00", "done", 5, now())
            Own.deviceMeta(da.db, a, "Laptop", "ok", null, null, now())
        }
        da.round()
        db.round()
        db.db.tx { Own.event(db.db, b, "r1", "2026-11-30@10:00", "skipped", 6, now()) }
        db.round()
        da.round()

        val dc = Dev(c)
        da.round()
        val toC = relay.sends.count { it.from == a && it.to?.contains(c) == true }
        assertTrue(toC > 0)
        da.round()
        assertEquals("once", toC, relay.sends.count { it.from == a && it.to?.contains(c) == true })
        dc.round()
        val r = dc.reminders.all().single()
        assertEquals("Drink more water", r.title)
        assertEquals("A glass now", r.message)
        assertEquals(setOf(a, b), dc.db.events.values.map { it.deviceId }.toSet()) // B's event too, via A
        assertEquals(listOf(a), dc.db.devices.keys.toList())
    }

    @Test fun aNewDeviceGetsAnOfflineDevicesHistoryFromWhoeverIsOnline() {
        val da = Dev(a)
        val phone = Dev(b)
        phone.db.tx {
            Own.hour(phone.db, b, "app.x", 0, 900, now())
            Own.deviceMeta(phone.db, b, "Phone", "ok", 3_600_000, null, now())
        }
        phone.round()
        da.round()
        assertEquals(900, da.db.hour(b, "app.x", 0)!!.seconds)
        // the phone goes offline for good; C links while only A is around
        val dc = Dev(c)
        da.round()
        dc.round()
        assertEquals(900, dc.db.hour(b, "app.x", 0)!!.seconds)
        assertEquals(listOf(b), dc.db.devices.keys.toList())
        assertFalse(relay.sends.any { it.from == b && it.to?.contains(c) == true }) // it came from A
    }

    @Test fun sends1200ChangesAs3Batches() {
        val da = Dev(a)
        val db = Dev(b)
        da.round()
        db.round()
        val before = relay.sends.size
        da.db.tx { repeat(1200) { i -> Own.event(da.db, a, "r1", "s$i", "fired", i.toLong(), now()) } }
        assertEquals(3, da.round().pushed)
        assertEquals(3, relay.sends.drop(before).count { it.from == a && it.to == null })
        db.round()
        assertEquals(1200, db.db.events.size)
    }

    @Test fun keepsEachSealedBatchAtOrUnder900KiB() {
        val da = Dev(a)
        val db = Dev(b)
        da.round()
        db.round()
        val before = relay.sends.size
        val big = "x".repeat(300 * 1024)
        da.reminders.put((0 until 6).map { water.copy(id = "big$it", message = big) })
        da.round()
        val sent = relay.sends.drop(before)
        assertTrue(sent.size > 1)
        sent.forEach { assertTrue(Json.stringify(it.envelope.toJson()).length <= 900 * 1024) }
        db.round()
        assertEquals(6, db.ids().size)
    }

    @Test fun anUnlinkedDeviceStopsAndSendsNothing() {
        val da = Dev(a)
        Dev(b)
        da.reminders.put(listOf(water))
        relay.remove(a)
        assertEquals(RoundResult(unlinked = true), da.round())
        assertTrue(relay.sends.isEmpty())
        assertEquals(1, da.db.outboxRows.size)
    }

    @Test fun aPauseThatLandsBetweenTheListAndTheSendKeepsTheOutbox() {
        val da = Dev(a)
        Dev(b)
        da.reminders.put(listOf(water))
        val t = relay.transportFor(a)
        da.transport = object : Transport by t {
            override suspend fun listDevices() = t.listDevices().also { relay.setSync(a, false) }
        }
        assertTrue(da.round().paused)
        assertEquals(1, da.db.outboxRows.size)
    }

    @Test fun anEditMadeAfterReceivingOneStampsLaterEvenWhenTheSendersClockRunsAhead() {
        val da = Dev(a)
        val db = Dev(b, skew = 5 * 60_000L)
        da.reminders.put(listOf(water))
        da.round()
        db.round()
        db.reminders.put(listOf(water.copy(title = "From B")))
        db.round()
        da.round()
        assertEquals(listOf("From B"), da.titles())
        da.reminders.put(listOf(water.copy(title = "From A"))) // A's own clock is behind B's stamp
        da.round()
        db.round()
        assertEquals(listOf("From A"), da.titles())
        assertEquals(listOf("From A"), db.titles())
    }

    @Test fun doesNotFollowAReceivedStampMoreThanADayInTheFuture() {
        val da = Dev(a)
        val db = Dev(b, skew = 3 * 24 * 3_600_000L)
        db.reminders.put(listOf(water))
        db.round()
        da.round()
        val h = da.db.kvs[Own.HLC_KEY]
        assertTrue(h == null || h.substring(0, 13).toLong() <= clock + 24 * 3_600_000L)
    }

    @Test fun sendsTheFullCopyOnlyToLiveDevicesAndAgainAfterOneWasSignedOut() {
        val da = Dev(a)
        da.reminders.put(listOf(water))
        Dev(b)
        relay.setLive(b, false)
        da.round()
        fun toB() = relay.sends.count { it.from == a && it.to?.contains(b) == true }
        assertEquals(0, toB())
        relay.setLive(b, true)
        da.round()
        val first = toB()
        assertTrue(first > 0)
        da.round()
        assertEquals(first, toB())
        relay.setLive(b, false)
        da.round() // seen signed out: forgotten as a peer
        relay.setLive(b, true)
        da.round()
        assertTrue(toB() > first)
    }

    @Test fun doesNotCountAPeerThatWentOfflineMidCopyAsHavingIt() {
        val da = Dev(a)
        da.reminders.put(listOf(water))
        Dev(b)
        val t = relay.transportFor(a)
        da.transport = object : Transport by t {
            override suspend fun listDevices() = t.listDevices().also { relay.setLive(b, false) }
        }
        da.round()
        assertTrue(relay.mailbox(b).isEmpty())
        relay.setLive(b, true)
        da.transport = relay.transportFor(a)
        da.round()
        assertTrue(relay.mailbox(b).isNotEmpty())
    }

    @Test fun neverReusesASeqEvenWhenASendFailsAfterSealing() {
        val da = Dev(a)
        Dev(b)
        da.round()
        da.reminders.put(listOf(water))
        val t = relay.transportFor(a)
        da.transport = object : Transport by t {
            override suspend fun sendBatch(env: Envelope, to: List<String>?): List<String> = throw java.io.IOException("network")
        }
        try {
            da.round()
            fail("the send failed")
        } catch (e: java.io.IOException) {
            // expected
        }
        val before = relay.sends.filter { it.from == a }.maxOfOrNull { it.envelope.seq } ?: 0
        da.transport = t
        da.round()
        val after = relay.sends.filter { it.from == a && it.envelope.seq > before }.map { it.envelope.seq }
        assertTrue(after.isNotEmpty())
        assertEquals(before + 2, after.min()) // the failed one's seq is never used again
    }

    @Test fun dropsASingleChangeTooBigForTheRelayWithAReasonAndSendsTheRest() {
        val da = Dev(a)
        val db = Dev(b)
        da.round()
        db.round()
        da.reminders.put(listOf(water.copy(id = "huge", message = "x".repeat(1024 * 1024)), water))
        da.round()
        assertTrue(logs.any { "huge" in it })
        assertTrue(da.db.outboxRows.isEmpty()) // no permanent jam
        db.round()
        assertEquals(listOf("r1"), db.ids())
    }

    @Test fun aLateRoundCatchesUpOnEverythingThatQueuedWhileItWasAway() {
        val da = Dev(a)
        val db = Dev(b)
        da.round()
        db.round()
        // B's job doesn't run for a long while (Doze); A keeps writing and sending, round after round
        repeat(40) { i ->
            da.db.tx { Own.hour(da.db, a, "app.x", i * 3_600_000L, 60 + i, now()) }
            da.round()
        }
        assertEquals(40, relay.mailbox(b).size)
        val r = db.round() // pages of 3 until the mailbox is empty
        assertEquals(40, r.pulled)
        assertTrue(relay.mailbox(b).isEmpty())
        assertEquals((0 until 40).map { 60 + it }, (0 until 40).map { db.db.hour(a, "app.x", it * 3_600_000L)!!.seconds })
    }

    // ---- unknown senders (#16 review minor 1, the web's onelifestack-app#771) ----

    private val good = listOf(Change("reminder", "x", "1800000000000-0000-x", Json.parse("""{"title":{"v":"X","h":"1800000000000-0000-x"}}""")))

    /** [t] with a count of `listDevices` calls and [onList] run after the call numbered by its argument (0 first). */
    private class Listing(private val t: Transport, private val onList: suspend (Int) -> Unit = {}) : Transport by t {
        var lists = 0
        override suspend fun listDevices(): List<DeviceView> {
            val l = t.listDevices()
            onList(lists++)
            return l
        }
    }

    @Test fun appliesABatchFromADeviceThatPairedAfterTheRoundListedDevices() {
        val db = Dev(b)
        val dc = Dev(c, join = false) // not on the list yet
        db.round()
        // C pairs and sends right after B's first list of the round: B's list is stale when C's batch arrives
        val stale = Listing(relay.transportFor(b)) { n ->
            if (n == 0) {
                relay.addDevice(c, dc.keys.signPub)
                dc.reminders.put(listOf(water.copy(id = "from-new")))
                dc.engine.round()
            }
        }
        db.transport = stale
        val r = db.round()
        assertEquals(0, r.skipped)
        assertTrue("from-new" in db.ids())
        assertEquals(2, stale.lists) // re-listed once for the unknown sender
    }

    @Test fun reListsOncePerUnknownSenderNotOncePerBatch() {
        val db = Dev(b)
        db.round()
        repeat(4) { i -> relay.inject(b, x, Envelope.seal(dataKey, DeviceKeys.generate(), x, i + 1L, good)) }
        val spy = Listing(relay.transportFor(b))
        db.transport = spy
        assertEquals(4, db.round().skipped)
        assertEquals(2, spy.lists)
        assertTrue(relay.mailbox(b).isEmpty()) // still unknown after a fresh list: a real stranger, acked
    }

    @Test fun aStrangersBatchFirstDoesNotStopADeviceThatPairsLaterInTheRoundFromBeingPickedUp() {
        val db = Dev(b)
        val dc = Dev(c, join = false)
        db.round()
        // 4 stranger batches fill the first page (size 3), so C's batch comes on a later page of the same round
        repeat(4) { i -> relay.inject(b, x, Envelope.seal(dataKey, DeviceKeys.generate(), x, i + 1L, good)) }
        val racing = Listing(relay.transportFor(b)) { n ->
            if (n == 1) { // C pairs and sends right after the re-list the stranger caused
                relay.addDevice(c, dc.keys.signPub)
                dc.reminders.put(listOf(water.copy(id = "from-new")))
                dc.engine.round()
            }
        }
        db.transport = racing
        val r = db.round()
        assertEquals(4, r.skipped) // only the stranger's
        assertTrue("from-new" in db.ids())
        assertEquals(3, racing.lists) // the round's list, X's re-list, C's re-list
    }

    @Test fun reListsAtMost3TimesARoundHoweverManyStrangersSend() {
        val db = Dev(b)
        db.round()
        repeat(6) { i ->
            val id = "eeeeeeee-0000-4000-8000-00000000001$i"
            relay.inject(b, id, Envelope.seal(dataKey, DeviceKeys.generate(), id, 1, good))
        }
        val spy = Listing(relay.transportFor(b))
        db.transport = spy
        assertEquals(6, db.round().skipped)
        assertEquals(4, spy.lists) // the round's list + 3 re-lists
        assertTrue(relay.mailbox(b).isEmpty())
    }

    @Test fun reminderFieldsKeptBeforeTheDeviceHadAnIdAreSentOnceItHasOne() {
        val da = Dev(a)
        val db = Dev(b)
        var self: String? = null
        val early = SyncedReminders({ da.db }, { self }, { now() })
        early.put(listOf(water))
        assertTrue(da.db.outboxRows.isEmpty())
        assertNull(da.db.kvs[Own.HLC_KEY])
        self = a
        da.db.tx { Own.stampPending(da.db, a, now()) }
        da.round()
        db.round()
        assertEquals(listOf("Drink water"), db.titles())
        assertEquals(JsonString("Drink water"), db.db.reminders.getValue("r1").getValue("title").v)
    }
}
