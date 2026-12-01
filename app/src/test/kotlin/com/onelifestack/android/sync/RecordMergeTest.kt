package com.onelifestack.android.sync

import com.onelifestack.android.contract.Change
import com.onelifestack.android.contract.Hlc
import com.onelifestack.android.contract.Json
import com.onelifestack.android.contract.JsonString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RECORDS.md "Merge rules", case for case with the web's `sync/merge.test.ts` (and review follow-up 1 of PR #13). */
class RecordMergeTest {
    private val a = "aaaaaaaa-0000-4000-8000-000000000001"
    private val b = "bbbbbbbb-0000-4000-8000-000000000002"
    private fun h(ms: Long, dev: String) = Hlc.now(null, dev, ms)
    private fun ch(t: String, id: String, hlc: String, body: String) = Change(t, id, hlc, Json.parse(body))
    private fun app(id: String, hlc: String, name: String, cat: String) =
        ch("app_meta", id, hlc, """{"appId":"$id","name":"$name","category":"$cat"}""")
    private fun hour(dev: String, hlc: String, seconds: Int) =
        ch("usage_hour", "$dev|app.x|0", hlc, """{"deviceId":"$dev","appId":"app.x","hourStart":0,"seconds":$seconds}""")

    private val db = MemorySyncDb()
    private fun apply(vararg c: Change) = db.tx { RecordMerge.apply(db, c.toList()) }

    @Test fun strictlyGreaterWinsEqualAndOlderAreIgnored() {
        assertTrue(apply(hour(b, h(2_000, b), 600)))
        assertFalse(apply(hour(b, h(1_000, b), 60))) // older
        assertFalse(apply(hour(b, h(2_000, b), 900))) // equal: the stored one stays
        assertEquals(600, db.hour(b, "app.x", 0)!!.seconds)
        assertTrue(apply(hour(b, h(3_000, a), 1200))) // any device may carry it; newer wins
        assertEquals(1200, db.hour(b, "app.x", 0)!!.seconds)
    }

    @Test fun aReceivedRecordKeepsItsOwnStampAndQueuesNothing() {
        val stamp = h(5_000, b)
        db.setKv("st.hlc", h(9_000, a))
        apply(hour(b, stamp, 600), app("app.x", stamp, "X", "Social"))
        assertEquals(stamp, db.hour(b, "app.x", 0)!!.hlc)
        assertEquals(stamp, db.app("app.x")!!.hlc)
        assertTrue(db.outboxRows.isEmpty())
        assertEquals(h(9_000, a), db.kv("st.hlc")) // the merge doesn't move the clock (the engine does)
    }

    @Test fun aMadeUpAppMetaLosesToAnyRealLocalOneAndIsStoredWhenNoneExists() {
        val lowest = "0000000000000-0000-$b"
        db.putApp(AppRec("app.x", "X", "Work", h(1, a))) // real, even if from the first ms
        assertFalse(apply(app("app.x", lowest, "app.x", "Other")))
        assertEquals("Work", db.app("app.x")!!.category)

        assertTrue(apply(app("app.y", lowest, "Y", "Other"))) // none here: taken
        assertEquals(lowest, db.app("app.y")!!.hlc)
        assertTrue(apply(app("app.y", h(2_000, a), "Y", "Games"))) // and any real one replaces it
        assertEquals("Games", db.app("app.y")!!.category)
    }

    @Test fun twoMadeUpAppMetasSettleOnTheSameOneEverywhere() {
        val fromA = "0000000000000-0000-$a"
        val fromB = "0000000000000-0000-$b"
        apply(app("app.z", fromA, "Z", "Other"))
        assertTrue(apply(app("app.z", fromB, "Zed", "Other"))) // b > a by device id
        val other = MemorySyncDb()
        other.tx { RecordMerge.apply(other, listOf(app("app.z", fromB, "Zed", "Other"), app("app.z", fromA, "Z", "Other"))) }
        assertEquals(db.app("app.z"), other.app("app.z"))
    }

    @Test fun aReminderEventIsKeptTheFirstTimeOnly() {
        val e = ch("reminder_event", "r1|2026-11-30@09:00|$a|done|5", h(1_000, a), """{"reminderId":"r1","deviceId":"$a","slot":"2026-11-30@09:00","action":"done","at":5}""")
        assertTrue(apply(e))
        assertFalse(apply(e.copy(hlc = h(9_000, b)))) // a replay, even with a newer stamp
        assertEquals(1, db.events.size)
    }

    @Test fun mergesAReminderFieldByFieldAndATieKeepsTheStoredValue() {
        val full = """{"title":{"v":"Drink water","h":"${h(1_000, a)}"},"message":{"v":"A glass now","h":"${h(1_000, a)}"},"until":{"v":"19:00","h":"${h(1_000, a)}"}}"""
        apply(ch("reminder", "r1", h(1_000, a), full))
        apply(ch("reminder", "r1", h(3_000, b), """{"until":{"v":"20:00","h":"${h(3_000, b)}"}}"""))
        apply(ch("reminder", "r1", h(2_000, a), """{"title":{"v":"Old","h":"${h(2_000, a)}"},"until":{"v":"21:00","h":"${h(2_000, a)}"}}"""))
        assertFalse(apply(ch("reminder", "r1", h(2_000, a), """{"title":{"v":"Tie","h":"${h(2_000, a)}"}}""")))
        val f = db.fields(FieldTable.REMINDER, "r1")!!
        assertEquals(JsonString("Old"), f["title"]!!.v)
        assertEquals(JsonString("20:00"), f["until"]!!.v)
        assertEquals(JsonString("A glass now"), f["message"]!!.v)
    }

    @Test fun ignoresUnknownFieldsBadShapesAndSettingsUnderAnotherId() {
        apply(ch("reminder", "r1", h(1_000, a), """{"evil":{"v":1,"h":"${h(1_000, a)}"},"title":"no stamp"}"""))
        assertNull(db.fields(FieldTable.REMINDER, "r1"))
        assertFalse(apply(ch("settings", "other", h(1_000, a), """{"timezone":{"v":"Europe/London","h":"${h(1_000, a)}"}}""")))
        assertTrue(apply(ch("settings", "settings", h(1_000, a), """{"timezone":{"v":"Europe/London","h":"${h(1_000, a)}"}}""")))
    }

    @Test fun refusesMalformedRecords() {
        assertFalse(
            apply(
                ch("usage_hour", "$a|app.x|0", h(1_000, b), """{"deviceId":"$b","appId":"app.x","hourStart":0,"seconds":600}"""), // id ≠ body
                hour(b, h(1_000, b), 3601),
                ch("device_meta", a, h(1_000, b), """{"deviceId":"$b","name":"Fake","kind":"android","usageUntil":null,"tracking":"ok"}"""),
                ch("device_meta", b, h(1_000, b), """{"deviceId":"$b","name":"P","kind":"android","usageUntil":null,"tracking":"revoked"}"""),
                ch("device_meta", b, h(1_000, b), """{"deviceId":"$b","name":"P","kind":"android","tracking":"ok"}"""), // no usageUntil
                ch("session", "s2", h(1_000, b), """{"id":"s2","deviceId":"$b","appId":"app.x","start":10,"end":10}"""),
                app("app.q", h(1_000, b), "Q", "Food"),
                ch("reminder_event", "e", h(1_000, b), """{"reminderId":"r1","deviceId":"$b","slot":"s","action":"opened","at":5}"""),
                Change("usage_hour", "x", h(1_000, b), null),
            ),
        )
        assertTrue(db.hours.isEmpty() && db.devices.isEmpty() && db.sessions.isEmpty() && db.apps.isEmpty() && db.events.isEmpty())
    }

    @Test fun storesAnotherDevicesDeviceMetaWithPickups() {
        assertTrue(apply(ch("device_meta", b, h(1_000, b), """{"deviceId":"$b","name":"Phone","kind":"android","usageUntil":5,"tracking":"no_access","pickups":{"2026-11-30":4}}""")))
        assertEquals(DeviceRec(b, "Phone", "android", 5, "no_access", mapOf("2026-11-30" to 4L), h(1_000, b)), db.device(b))
        assertFalse(apply(ch("device_meta", b, h(1_000, b), """{"deviceId":"$b","name":"Again","kind":"android","usageUntil":null,"tracking":"ok"}""")))
    }

    @Test fun aWholeBatchReplayedIsNotAChange() {
        val batch = arrayOf(
            hour(b, h(1_000, b), 600),
            ch("session", "s1", h(1_000, b), """{"id":"s1","deviceId":"$b","appId":"app.x","start":0,"end":10}"""),
            ch("settings", "settings", h(1_000, a), """{"timezone":{"v":"Europe/London","h":"${h(1_000, a)}"}}"""),
        )
        assertTrue(apply(*batch))
        assertFalse(apply(*batch))
    }
}
