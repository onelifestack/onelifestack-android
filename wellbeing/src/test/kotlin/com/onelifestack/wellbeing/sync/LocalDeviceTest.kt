package com.onelifestack.wellbeing.sync

import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.TrackerState
import com.onelifestack.wellbeing.usage.Tracking
import com.onelifestack.wellbeing.usage.ZoneLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** This phone before any account: its own device id, its device_meta, and no outbox. */
class LocalDeviceTest {
    private val db = MemoryLocalStore()
    private val now = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli()

    @Test fun theIdIsMadeOnceAndKeptUnderItsKey() {
        var made = 0
        val a = LocalDevice.id(db) { made++; "uuid-1" }
        val b = LocalDevice.id(db) { made++; "uuid-2" }
        assertEquals("uuid-1", a)
        assertEquals(a, b)
        assertEquals(1, made)
        assertEquals("uuid-1", db.kv("everyday.localDevice"))
    }

    @Test fun theDefaultIdIsARandomUuid() {
        val id = LocalDevice.id(db)
        assertEquals(id, java.util.UUID.fromString(id).toString())
    }

    @Test fun ownWritesAreStampedButNothingIsQueuedWithoutAnAccountDevice() {
        val store = NoOutbox(db)
        val me = LocalDevice.id(store) { "uuid-1" }
        val water = Starters.ALL.first { it.id == "starter-water" }
        store.tx { Own.reminder(store, me, water.id, SyncedReminders.fieldsOf(water), now) }
        val fields = db.reminders.getValue(water.id)
        assertTrue(fields.values.all { it.h.endsWith(me) })
        assertTrue(db.outboxRows.isEmpty())
    }

    @Test fun anAccountDeviceQueuesAsBefore() {
        val store = NoOutbox(db, accountDevice = { true })
        val water = Starters.ALL.first { it.id == "starter-water" }
        store.tx { Own.reminder(store, "acct-1", water.id, SyncedReminders.fieldsOf(water), now) }
        assertEquals(1, db.outboxRows.size)
    }

    @Test fun deviceMetaIsWrittenAfterAReadWithPickupsAndCountedUntil() {
        val store = NoOutbox(db)
        LocalDevice.meta(store, "uuid-1", "Pixel 8", "UTC", now) // nothing read yet: nothing to tell
        assertNull(db.device("uuid-1"))
        db.putTracker(TrackerState(eventsFrom = 0, readUntil = now - 60_000, tracking = Tracking.OK, zones = ZoneLog(listOf(0L to "UTC"))))
        db.putPickups("2026-12-01", 12)
        db.putPickups("2026-10-01", 3) // older than 30 days: left out
        LocalDevice.meta(store, "uuid-1", "Pixel 8", "UTC", now)
        val d = db.device("uuid-1")
        assertNotNull(d)
        d!!
        assertEquals("Pixel 8", d.name)
        assertEquals(now - 60_000, d.usageUntil)
        assertEquals("ok", d.tracking)
        assertEquals(mapOf("2026-12-01" to 12L), d.pickups)
        assertTrue(d.hlc.endsWith("uuid-1"))
        assertTrue(db.outboxRows.isEmpty())
    }
}
