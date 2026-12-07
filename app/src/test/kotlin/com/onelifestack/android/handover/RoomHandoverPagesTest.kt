package com.onelifestack.android.handover

import androidx.room.Room
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomLocalStore
import com.onelifestack.android.sync.Own
import com.onelifestack.android.usage.LocalStore
import com.onelifestack.android.usage.MemoryLocalStore
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.handover.Handover
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Review #6: the export pages with keyset SQL (WHERE key > last ORDER BY key LIMIT n). Run over a real Room database
 * (plain SQLite here: the phone's is SQLCipher with the same schema and queries) and compared with the memory store.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomHandoverPagesTest {
    private val me = "main-phone"
    private val t = 1_764_583_200_000L
    private val room = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LocalDb::class.java).allowMainThreadQueries().build()
    private val sql = RoomLocalStore(room)
    private val memory = MemoryLocalStore()

    @After fun tearDown() = room.close()

    private fun fill(db: LocalStore) = db.tx {
        // two apps in the same hour, the same app in two hours: the (hour, app) key's both halves are paged over
        for (h in 0 until 3) for (a in listOf("com.b", "com.a", "com.c")) Own.hour(db, me, a, t + h * 3_600_000L, 60 + h, t)
        db.putHour(UsageHourRec("desktop", "code.exe", t, 1800, "1764583200000-0000-desktop")) // another device's
        for (i in 0 until 5) Own.session(db, SessionRec("$me|com.a|${t + i}", me, "com.a", t + i, t + i + 60_000, null), t)
        db.putSession(SessionRec("desktop|code.exe|$t", "desktop", "code.exe", t, t + 1_000, "1764583200000-0000-desktop"))
        for (i in 0 until 5) Own.event(db, me, "starter-water", "2026-12-01@1$i:00", "fired", t + i, t)
        db.addEvent(EventRec("starter-water|2026-12-01@10:00|desktop|fired|$t", "starter-water", "desktop", "2026-12-01@10:00", "fired", t))
        for (a in listOf("com.e", "com.d", "com.c", "com.b", "com.a")) db.putApp(AppRec(a, a.uppercase(), "Other", "1764583200000-0000-$me"))
        for (d in 1..5) db.putPickups("2026-11-0$d", d)
    }

    private fun all(db: LocalStore, kind: Handover.Kind): List<Handover.Row> {
        val out = ArrayList<Handover.Row>()
        var after: String? = null
        var pages = 0
        do {
            val p = Handover.parsePage(kind, HandoverExport.page(db, me, kind, after, limit = 2))
            out += p.rows
            after = p.next
            pages++
        } while (after != null)
        assertTrue("pages of two: ${kind.wire}", pages >= 2)
        return out
    }

    @Test fun keysetPagesBringEveryRowOnceAsTheMemoryStoreDoes() {
        fill(sql)
        fill(memory)
        for (kind in listOf(Handover.Kind.HOURS, Handover.Kind.SESSIONS, Handover.Kind.EVENTS, Handover.Kind.APPS, Handover.Kind.PICKUPS)) {
            val fromSql = all(sql, kind)
            assertEquals("nothing twice: ${kind.wire}", fromSql.size, fromSql.toSet().size)
            assertEquals(kind.wire, all(memory, kind), fromSql)
        }
        assertEquals(9, all(sql, Handover.Kind.HOURS).size)
        assertEquals(5, all(sql, Handover.Kind.SESSIONS).size)
        assertEquals(5, all(sql, Handover.Kind.EVENTS).size)
    }

    /**
     * Review of the fixes, finding 2: every page is an index range in the index's own order: no temporary sort, no
     * full scan. (SQLite here, SQLCipher on the phone: the same planner.)
     */
    @Test fun everyPageReadsAnIndexRangeWithoutSorting() {
        val queries = listOf(
            "select * from st_usage_hour where device_id = 'me' and (app_id > 'a' or (app_id = 'a' and hour_start > 0)) order by app_id, hour_start limit 1001",
            "select * from st_session where device_id = 'me' and id > 'x' order by id limit 1001",
            "select * from st_reminder_event where device_id = 'me' and id > 'x' order by id limit 1001",
            "select * from st_app where app_id > 'x' order by app_id limit 1001",
            "select * from st_pickups where day > 'x' order by day limit 1001",
        )
        val db = room.openHelper.readableDatabase
        for (q in queries) {
            val plan = db.query("explain query plan $q").use { c -> buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("detail"))) } }
            assertFalse("sorted: $q -> $plan", plan.any { "TEMP B-TREE" in it })
            assertTrue("an index range: $q -> $plan", plan.any { "INDEX" in it || "PRIMARY KEY" in it })
        }
        // the check itself catches the old hours order (by hour, then app), which sorted every page
        val old = "select * from st_usage_hour where device_id = 'me' and (hour_start > 0 or (hour_start = 0 and app_id > 'a')) order by hour_start, app_id limit 1001"
        val oldPlan = db.query("explain query plan $old").use { c -> buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("detail"))) } }
        assertTrue("the old query sorted: $oldPlan", oldPlan.any { "TEMP B-TREE" in it })
    }

    @Test fun hasDataLooksAtOneRow() {
        assertFalse(HandoverExport.hasData(sql, me))
        sql.tx { sql.putHour(UsageHourRec("desktop", "code.exe", t, 1800, "1764583200000-0000-desktop")) }
        assertFalse("another device's hour isn't this phone's", HandoverExport.hasData(sql, me))
        sql.tx { Own.reminder(sql, me, "r1", mapOf("title" to JsonString("Water")), t) }
        assertTrue(HandoverExport.hasData(sql, me))
    }
}
