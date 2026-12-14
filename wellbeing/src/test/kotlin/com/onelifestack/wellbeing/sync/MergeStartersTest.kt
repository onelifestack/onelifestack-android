package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner, 14 Dec 2026: three "Take a break" at once on the Pixel, one copy per device that onboarded (this phone's
 * fixed id, the web's and desktop's random ids). The same cases as the web's `mergeStarters.test.ts`.
 */
class MergeStartersTest {
    private val brk = Starters.ALL.first { it.id == "starter-break" }
    private val water = Starters.ALL.first { it.id == "starter-water" }

    @Test fun theOwnersCaseFoldsToTheFixedId() {
        val plan = MergeStarters.plan(listOf(brk, brk.copy(id = "web-1"), brk.copy(id = "desk-1")))
        assertEquals(listOf("web-1", "desk-1"), plan.remove)
        assertEquals(emptyList<Reminder>(), plan.write) // the fixed id is there, on already
    }

    @Test fun onlyRandomCopiesWriteTheFixedIdOnWhenAnyWasOn() {
        val plan = MergeStarters.plan(listOf(water.copy(id = "a", on = false), water.copy(id = "b", on = true)))
        assertEquals(listOf("a", "b"), plan.remove)
        assertEquals(listOf(water.copy(on = true)), plan.write)
    }

    @Test fun aChangedReminderOrASingleCopyIsLeftAlone() {
        val edited = brk.copy(id = "mine", message = "Walk to the kitchen")
        assertEquals(MergeStarters.Plan(emptyList(), emptyList()), MergeStarters.plan(listOf(edited, brk.copy(id = "web-1"))))
        assertEquals(MergeStarters.Plan(emptyList(), emptyList()), MergeStarters.plan(listOf(brk.copy(id = "web-1"))))
        assertTrue(MergeStarters.untouched(brk.copy(id = "x", on = false), brk)) // on/off isn't a change of the reminder
        assertFalse(MergeStarters.untouched(brk.copy(id = "x", trigger = Reminder.Trigger.Screen(40, 5)), brk))
    }

    @Test fun runLeavesOneCopyAndQueuesTheChanges() {
        val db = MemoryLocalStore()
        val me = "aaaaaaaa-0000-4000-8000-000000000001"
        for (r in listOf(brk, brk.copy(id = "web-1"), brk.copy(id = "desk-1", on = false))) {
            Own.reminder(db, "bbbbbbbb-0000-4000-8000-000000000002", r.id, SyncedReminders.fieldsOf(r), 1_000)
        }
        db.outboxRows.clear()

        assertTrue(db.tx { MergeStarters.run(db, me, 2_000) })
        val left = db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f) }
        assertEquals(listOf("starter-break"), left.map { it.id })
        val sent = db.outboxRows.values.filter { it.t == "reminder" }
        assertEquals(setOf("web-1", "desk-1"), sent.map { it.id }.toSet())
        assertTrue(sent.all { ((it.body as JsonObject).fields["deleted"] as JsonObject).fields["v"] == JsonBool(true) }) // queued as {v, h}

        assertFalse(db.tx { MergeStarters.run(db, me, 3_000) }) // settled
    }

    @Test fun aDeletedFixedIdComesBackWhenItIsTheCopyKept() {
        val db = MemoryLocalStore()
        val peer = "bbbbbbbb-0000-4000-8000-000000000002"
        Own.reminder(db, peer, brk.id, SyncedReminders.fieldsOf(brk) + ("deleted" to JsonBool(true)), 1_000)
        Own.reminder(db, peer, "web-1", SyncedReminders.fieldsOf(brk.copy(id = "web-1")), 1_000)
        Own.reminder(db, peer, "desk-1", SyncedReminders.fieldsOf(brk.copy(id = "desk-1")), 1_000)
        db.tx { MergeStarters.run(db, "aaaaaaaa-0000-4000-8000-000000000001", 2_000) }
        val left = db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f) }
        assertEquals(listOf("starter-break"), left.map { it.id })
    }
}
