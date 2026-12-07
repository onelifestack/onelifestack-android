package com.onelifestack.core.handover

import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.sync.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The handover's wire: what the main app's provider answers and the wellbeing app reads back. */
class HandoverTest {
    @Test fun everyRowKindSurvivesTheWire() {
        val rows = mapOf(
            Handover.Kind.HOURS to listOf(Handover.Hour("com.a", 1_764_000_000_000, 1200)),
            Handover.Kind.SESSIONS to listOf(Handover.Session("com.a", 1_764_000_000_000, 1_764_000_600_000)),
            Handover.Kind.APPS to listOf(Handover.App("com.a", "A", "Social", madeUp = true), Handover.App("com.b", "B", "Work", madeUp = false)),
            Handover.Kind.PICKUPS to listOf(Handover.Pickups("2026-12-01", 42)),
            Handover.Kind.REMINDERS to listOf(
                Handover.Fields("starter-water", mapOf("title" to Field(JsonString("Drink"), "1764000000000-0000-main"), "on" to Field(JsonBool(true), "1764000000000-0000-main"))),
            ),
            Handover.Kind.SETTINGS to listOf(Handover.Fields("settings", mapOf("timezone" to Field(JsonString("Asia/Kolkata"), "1764000000000-0001-main")))),
            Handover.Kind.EVENTS to listOf(Handover.Event("starter-water", "2026-12-01@10:00", "fired", 1_764_583_200_000)),
        )
        for ((kind, list) in rows) {
            val text = Handover.pageJson(list, "next-key")
            val back = Handover.parsePage(kind, text)
            assertEquals(kind.name, list, back.rows)
            assertEquals("next-key", back.next)
        }
    }

    @Test fun pagesFollowTheKeyAndEndWithNoNext() {
        val all = (0 until 5).map { Handover.Hour("com.a", 1_764_000_000_000 + it * 3_600_000L, it) }.shuffled()
        val (p1, n1) = Handover.page(all, null, 2)
        assertEquals(listOf(0, 1), p1.map { (it as Handover.Hour).seconds })
        val (p2, n2) = Handover.page(all, n1, 2)
        assertEquals(listOf(2, 3), p2.map { (it as Handover.Hour).seconds })
        val (p3, n3) = Handover.page(all, n2, 2)
        assertEquals(listOf(4), p3.map { (it as Handover.Hour).seconds })
        assertNull(n3)
    }

    @Test fun hourKeysSortByTimeNotByText() {
        // 999 999 999 999 (12 digits) must come before 1 000 000 000 000 (13 digits)
        val early = Handover.Hour("z", 999_999_999_999, 1)
        val late = Handover.Hour("a", 1_000_000_000_000, 2)
        assertEquals(listOf(early, late), Handover.page(listOf(late, early), null, 10).first)
    }

    @Test fun theStateSurvivesTheWire() {
        val s = Handover.State(remindersOn = true, reminderIds = setOf("starter-water", "r1"), hasData = true, handedOver = false)
        assertEquals(s, Handover.parseState(Handover.stateJson(s)))
        assertEquals(Handover.VERSION, (com.onelifestack.core.contract.Json.parse(Handover.stateJson(s)) as com.onelifestack.core.contract.JsonObject)["v"].let { (it as JsonNumber).value })
        val synced = s.copy(syncOn = true)
        assertEquals(synced, Handover.parseState(Handover.stateJson(synced)))
    }

    /** A main app from before [Handover.State.syncOn] still answers: the field reads false, nothing fails (review #2). */
    @Test fun aStateWithoutSyncOnStillReads() {
        val old = """{"v":1,"remindersOn":true,"reminderIds":["r1"],"hasData":true,"handedOver":false}"""
        assertEquals(Handover.State(true, setOf("r1"), true, false, syncOn = false), Handover.parseState(old))
    }
}
