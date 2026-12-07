package com.onelifestack.android.handover

import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.MemoryLocalStore
import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.handover.Handover
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the main app hands over: this phone's own screen time and the account's reminders, read-only, page by page. */
class HandoverExportTest {
    private val me = "main-phone"
    private val db = MemoryLocalStore()
    private val t = 1_764_583_200_000L // 2026-12-01 10:00Z

    private fun all(kind: Handover.Kind): List<Handover.Row> {
        val out = ArrayList<Handover.Row>()
        var after: String? = null
        do {
            val p = Handover.parsePage(kind, HandoverExport.page(db, me, kind, after, limit = 2))
            out += p.rows
            after = p.next
        } while (after != null)
        return out
    }

    @Test fun onlyThisPhonesOwnUsageIsHandedOver() {
        db.tx {
            Own.hour(db, me, "com.a", t, 600, t)
            Own.hour(db, me, "com.a", t + 3_600_000, 300, t)
            Own.hour(db, me, "com.b", t, 120, t)
            db.putHour(UsageHourRec("desktop", "code.exe", t, 1800, "1764583200000-0000-desktop")) // another device's
            Own.session(db, SessionRec("$me|com.a|$t", me, "com.a", t, t + 600_000, null), t)
            db.putSession(SessionRec("desktop|code.exe|$t", "desktop", "code.exe", t, t + 1_800_000, "1764583200000-0000-desktop"))
        }
        assertEquals(
            setOf(Handover.Hour("com.a", t, 600), Handover.Hour("com.a", t + 3_600_000, 300), Handover.Hour("com.b", t, 120)),
            all(Handover.Kind.HOURS).toSet(),
        )
        assertEquals(3, all(Handover.Kind.HOURS).size) // paged by 2: nothing twice, nothing lost
        assertEquals(listOf(Handover.Session("com.a", t, t + 600_000)), all(Handover.Kind.SESSIONS))
    }

    @Test fun appNamesPickupsRemindersSettingsAndOwnEventsGoToo() {
        val water = Starters.ALL.first { it.id == "starter-water" }
        db.tx {
            Own.madeUpApp(db, me, "com.a", "App A")
            db.putApp(AppRec("com.b", "App B", "Work", "1764583200000-0000-$me"))
            db.putPickups("2026-12-01", 42)
            Own.reminder(db, me, water.id, SyncedReminders.fieldsOf(water), t)
            Own.settings(db, me, mapOf("timezone" to JsonString("Asia/Kolkata")), t)
            Own.event(db, me, water.id, "2026-12-01@10:00", "fired", t, t)
            Own.event(db, "desktop", water.id, "2026-12-01@11:00", "done", t, t) // another device's
        }
        assertEquals(
            listOf(Handover.App("com.a", "App A", "Other", madeUp = true), Handover.App("com.b", "App B", "Work", madeUp = false)),
            all(Handover.Kind.APPS),
        )
        assertEquals(listOf(Handover.Pickups("2026-12-01", 42)), all(Handover.Kind.PICKUPS))
        val r = all(Handover.Kind.REMINDERS).single() as Handover.Fields
        assertEquals(water.id, r.id)
        assertEquals(JsonString("Drink water"), r.fields["title"]?.v)
        assertEquals(JsonString("Asia/Kolkata"), (all(Handover.Kind.SETTINGS).single() as Handover.Fields).fields["timezone"]?.v)
        assertEquals(listOf(Handover.Event(water.id, "2026-12-01@10:00", "fired", t)), all(Handover.Kind.EVENTS))
    }

    @Test fun theRemindersThisAppShowsAreTheOnesSwitchedOnAndNotDeleted() {
        db.tx {
            for (s in Starters.ALL) Own.reminder(db, me, s.id, SyncedReminders.fieldsOf(s), t)
            Own.reminder(db, me, "starter-walk", mapOf("deleted" to JsonBool(true)), t)
        }
        // starter-eyes is off by default; starter-walk deleted
        assertEquals(setOf("starter-water", "starter-break"), HandoverExport.shownReminderIds(db))
    }

    @Test fun anEmptyStoreAnswersAnEmptyLastPage() {
        val p = Handover.parsePage(Handover.Kind.HOURS, HandoverExport.page(db, me, Handover.Kind.HOURS, null))
        assertTrue(p.rows.isEmpty())
        assertNull(p.next)
    }
}
