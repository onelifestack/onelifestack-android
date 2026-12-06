package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.RowJson
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.TrackerState
import com.onelifestack.wellbeing.usage.ZoneLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * The phone gets its server device id: every own row, stamp, the clock and every unsent change move from the old id
 * (the local UUID, or the previous server id) to the new one, in one transaction; other devices' rows stay as they are.
 */
class ReKeyTest {
    private val local = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val server1 = "7c9e6679-7425-40de-944b-e07fc1f90ae7"
    private val server2 = "a3bb189e-8bf9-4888-9912-ace4e6543002"
    private val other = "16fd2706-8baf-433b-82eb-8c7fada847da"
    private val now = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli()
    private val hour = Instant.parse("2026-12-01T09:00:00Z").toEpochMilli()

    private val db = MemoryLocalStore()

    /** This phone's history under [local], queued (as an outbox entry would be once queued), plus another device's rows. */
    private fun history() {
        db.setKv(LocalDevice.KEY, local)
        db.putTracker(TrackerState(version = 7, eventsFrom = 0, zones = ZoneLog(listOf(0L to "UTC"))))
        db.tx {
            Own.session(db, SessionRec("$local|com.a|${hour + 60_000}", local, "com.a", hour + 60_000, hour + 600_000, null), now)
            Own.hour(db, local, "com.a", hour, 540, now)
            Own.deviceMeta(db, local, "Pixel", "ok", now - 1000, mapOf("2026-12-01" to 4L), now)
            Own.event(db, local, "starter-water", "2026-12-01T09:00", "done", hour + 120_000, now)
            Own.madeUpApp(db, local, "com.a", "A")
            Own.reminder(db, local, "r1", mapOf("title" to JsonString("Water")), now)
            Own.settings(db, local, mapOf("timezone" to JsonString("Europe/Berlin")), now, madeUp = true)
            // another device's rows (pulled): never touched
            db.putHour(UsageHourRec(other, "com.b", hour, 60, "${now - 5}-0000-$other"))
            db.putSession(SessionRec("$other|com.b|$hour", other, "com.b", hour, hour + 60_000, "${now - 5}-0001-$other"))
            db.putDevice(DeviceRec(other, "Laptop", "desktop", null, "ok", null, "${now - 5}-0002-$other"))
        }
    }

    private fun counts() = listOf(db.hours.size, db.sessions.size, db.devices.size, db.events.size, db.apps.size, db.reminders.size, db.settings.size, db.outboxRows.size)

    /** Everything stored, as text, but the local id's own key (which stays readable). */
    private fun dump(): String = listOf(
        db.hours, db.sessions, db.devices, db.events, db.apps, db.reminders, db.settings,
        db.outboxRows.mapValues { RowJson.change(it.value) }, db.kvs.filterKeys { it != LocalDevice.KEY },
    ).toString()

    private fun assertAllUnder(id: String, old: String, before: List<Int>, hlcBefore: String) {
        assertEquals(before, counts())
        assertFalse("nothing keeps the old id", dump().contains(old))
        assertEquals(id, db.kv(Everyday.DEVICE))
        assertEquals(local, db.kv(LocalDevice.KEY))
        assertEquals(id, LocalDevice.id(db))
        // sessions: id and device
        val s = db.sessions.values.single { it.deviceId != other }
        assertEquals("$id|com.a|${hour + 60_000}", s.id)
        assertEquals(id, s.deviceId)
        assertTrue(s.hlc!!.endsWith("-$id"))
        // usage hours: the device is part of the key
        val h = db.hour(id, "com.a", hour)
        assertNotNull(h)
        assertEquals(540, h!!.seconds)
        assertTrue(h.hlc!!.endsWith("-$id"))
        assertNull(db.hour(old, "com.a", hour))
        // this device's device_meta
        assertNull(db.device(old))
        val d = db.device(id)!!
        assertEquals("Pixel", d.name)
        assertEquals(mapOf("2026-12-01" to 4L), d.pickups)
        assertTrue(d.hlc.endsWith("-$id"))
        // events: the id embeds the device
        val e = db.events.values.single()
        assertEquals("starter-water|2026-12-01T09:00|$id|done|${hour + 120_000}", e.id)
        assertEquals(id, e.deviceId)
        // made-up app_meta keeps the lowest stamp, under the new node
        assertEquals(Own.madeUpHlc(id), db.app("com.a")!!.hlc)
        // field stamps
        assertTrue(db.reminders.getValue("r1").getValue("title").h.endsWith("-$id"))
        assertEquals(Own.madeUpHlc(id), db.settings.getValue(Own.SETTINGS_ID).getValue("timezone").h)
        // the clock: same time and counter, new node
        val clock = db.kv(Own.HLC_KEY)!!
        assertEquals(hlcBefore.substring(0, 19) + id, clock)
        // every unsent change: id, body and stamp
        for (c in db.outboxRows.values) {
            assertTrue("${c.t} ${c.hlc}", c.hlc.endsWith("-$id"))
            when (c.t) {
                "session" -> {
                    assertEquals(s.id, c.id)
                    assertEquals(JsonString(s.id), (c.body as JsonObject)["id"])
                    assertEquals(JsonString(id), (c.body as JsonObject)["deviceId"])
                }
                "usage_hour" -> assertEquals(h.id, c.id)
                "device_meta" -> assertEquals(id, c.id)
                "reminder_event" -> assertEquals(e.id, c.id)
                "reminder", "settings" -> for ((_, f) in (c.body as JsonObject).fields) {
                    assertTrue(((f as JsonObject)["h"] as JsonString).value.endsWith("-$id"))
                }
            }
        }
        // another device's rows: exactly as they were
        assertEquals(60, db.hour(other, "com.b", hour)!!.seconds)
        assertEquals("${now - 5}-0000-$other", db.hour(other, "com.b", hour)!!.hlc)
        assertEquals(other, db.session("$other|com.b|$hour")!!.deviceId)
        assertEquals("Laptop", db.device(other)!!.name)
    }

    @Test fun localRowsMoveToTheServerIdInOneGo() {
        history()
        val before = counts()
        val clock = db.kv(Own.HLC_KEY)!!
        assertTrue(dump().contains(local))
        db.tx { ReKey.reKey(db, local, server1) }
        assertAllUnder(server1, local, before, clock)
        assertEquals("a read that took the old id is refused", 8L, db.tracker()!!.version)
    }

    @Test fun aSecondReKeyAfterARegistrationAgainWorksTheSame() {
        history()
        val before = counts()
        val clock = db.kv(Own.HLC_KEY)!!
        db.tx { ReKey.reKey(db, local, server1) }
        db.tx { ReKey.reKey(db, server1, server2) }
        assertAllUnder(server2, server1, before, clock)
        assertFalse(dump().contains(local))
    }

    @Test fun aFailureLeavesEverythingUnderTheOldId() {
        history()
        val snapshot = dump()
        try {
            db.tx {
                ReKey.reKey(db, local, server1)
                error("killed mid-way")
            }
        } catch (e: IllegalStateException) {
            // expected
        }
        assertEquals(snapshot, dump())
        assertNull(db.kv(Everyday.DEVICE))
    }

    @Test fun nodeSwapOnlyTouchesStampsOfTheOldId() {
        assertEquals("1764583200000-0003-$server1", ReKey.swapNode("1764583200000-0003-$local", local, server1))
        assertEquals("1764583200000-0003-$other", ReKey.swapNode("1764583200000-0003-$other", local, server1))
        assertEquals("1764583200000-0003-server", ReKey.swapNode("1764583200000-0003-server", local, server1))
        assertEquals("", ReKey.swapNode("", local, server1))
    }
}
