package com.onelifestack.android.sync

import com.onelifestack.android.contract.JsonBool
import com.onelifestack.android.contract.JsonString
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * PR #19 review, important 2: a save sends only the fields the person changed, diffed against the values the list or
 * the editor started from (as the web), never every field that differs from the database. Otherwise a switch flipped
 * on a list read before another device's edit synced writes the old values back with a newer stamp.
 */
class SyncedRemindersTest {
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val db = MemoryLocalStore()
    private var t = 1_000_000L
    private val reminders = SyncedReminders({ db }, { me }, { t })
    private val water = Starters.ALL.first { it.id == "starter-water" }

    /** Another device's edit of [field], merged here with a stamp newer than anything this phone wrote. */
    private fun peerEdit(id: String, field: String, v: com.onelifestack.android.contract.JsonValue) {
        val cur = LinkedHashMap(db.fields(FieldTable.REMINDER, id)!!)
        cur[field] = Field(v, "9999999999999-0000-bbbbbbbb-0000-4000-8000-000000000002")
        db.putFields(FieldTable.REMINDER, id, cur)
    }

    @Test fun theSwitchChangesOnlyOnAndAnotherDevicesTitleSurvives() {
        reminders.save(null, water)
        val listed = reminders.all().single() // what the list holds
        peerEdit(water.id, "title", JsonString("Water, from the web"))
        t += 60_000
        val queued = db.outboxRows.size
        reminders.save(listed, listed.copy(on = false))
        val now = reminders.all().single()
        assertEquals("Water, from the web", now.title)
        assertEquals(false, now.on)
        val sent = (db.outboxRows.values.drop(queued).single().body as com.onelifestack.android.contract.JsonObject).fields.keys
        assertEquals(setOf("on"), sent)
    }

    @Test fun theEditorSendsOnlyTheFieldsThePersonTouched() {
        reminders.save(null, water)
        val opened = reminders.all().single()
        peerEdit(water.id, "title", JsonString("Water, from the web"))
        peerEdit(water.id, "on", JsonBool(false))
        t += 60_000
        reminders.save(opened, opened.copy(message = "A glass now"))
        val now = reminders.all().single()
        assertEquals("Water, from the web", now.title)
        assertEquals(false, now.on)
        assertEquals("A glass now", now.message)
    }

    /** PR #21 review, minor 3: the editor was open while another device deleted it; the save says so, writes nothing. */
    @Test fun anEditSavedAfterAnotherDeviceDeletedItWritesNothingAndSaysSo() {
        reminders.save(null, water)
        val opened = reminders.all().single()
        peerEdit(water.id, "deleted", JsonBool(true))
        t += 60_000
        val queued = db.outboxRows.size
        assertEquals(false, reminders.save(opened, opened.copy(message = "A glass now")))
        assertEquals(queued, db.outboxRows.size)
        assertEquals(emptyList<Reminder>(), reminders.all())
        // a starter added again (no "before") still comes back
        assertEquals(true, reminders.save(null, water))
        assertEquals(1, reminders.all().size)
    }

    @Test fun aNewReminderOrARestoredStarterWritesEveryFieldAndUndeletes() {
        reminders.save(null, water)
        reminders.delete(water.id)
        assertEquals(emptyList<Reminder>(), reminders.all())
        t += 60_000
        reminders.save(null, water)
        assertEquals(water, reminders.all().single())
        assertEquals(JsonBool(false), db.fields(FieldTable.REMINDER, water.id)!!["deleted"]!!.v)
    }

    @Test fun nothingChangedSendsNothing() {
        reminders.save(null, water)
        val queued = db.outboxRows.size
        val r = reminders.all().single()
        reminders.save(r, r)
        assertEquals(queued, db.outboxRows.size)
        assertNull(db.fields(FieldTable.REMINDER, "other"))
    }
}
