package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.RecordMerge
import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonString
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.usage.MemoryLocalStore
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
    private fun peerEdit(id: String, field: String, v: com.onelifestack.core.contract.JsonValue) {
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
        val sent = (db.outboxRows.values.drop(queued).single().body as com.onelifestack.core.contract.JsonObject).fields.keys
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

    /**
     * Issue #4 (as web #776): the phone's zone guessed before the first sync round must not beat a zone another device
     * set earlier. The guess carries the lowest stamp, so any real stamp wins whenever it arrives.
     */
    @Test fun aGuessedZoneLosesToAnOlderRealZoneSyncedInLater() {
        val today = SyncedReminders({ db }, { me }, { 1_764_000_000_000L }) // a real clock, newer than phone2's stamp
        today.zoneIfUnset("Europe/Berlin")
        val h = "1700000000000-0000-phone2"
        RecordMerge.apply(
            db,
            listOf(
                com.onelifestack.core.contract.Change(
                    "settings", Own.SETTINGS_ID, h,
                    com.onelifestack.core.contract.JsonObject.of("timezone" to Own.fieldJson(JsonString("Asia/Kolkata"), h)),
                ),
            ),
        )
        assertEquals("Asia/Kolkata", AccountSettings.read(db).timezone)
    }

    @Test fun aGuessedZoneStillFillsAnEmptyAccountAndIsSentWithTheLowestStamp() {
        val today = SyncedReminders({ db }, { me }, { 1_764_000_000_000L })
        today.zoneIfUnset("Europe/Berlin")
        val s = AccountSettings.read(db)
        assertEquals("Europe/Berlin", s.timezone)
        assertEquals(true, s.timezoneSet)
        val sent = db.outboxRows.values.single()
        assertEquals("settings", sent.t)
        assertEquals(Own.madeUpHlc(me), sent.hlc)
        assertEquals(Own.madeUpHlc(me), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"]!!.h)
    }

    /** Issue #4 review, finding 1: a stored zone this phone can't read is still a real value the guess must not replace. */
    @Test fun aGuessNeverReplacesAStoredZoneEvenOneThisPhoneCantRead() {
        val h = "1700000000000-0000-phone2"
        db.putFields(FieldTable.SETTINGS, Own.SETTINGS_ID, mapOf("timezone" to Field(JsonString("Not/AZone"), h)))
        val today = SyncedReminders({ db }, { me }, { 1_764_000_000_000L })
        today.zoneIfUnset("Europe/Berlin")
        assertEquals(Field(JsonString("Not/AZone"), h), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"])
        assertEquals(0, db.outboxRows.size)
    }

    /** Issue #4 review, finding 4: the person's own choice after a guess keeps a real stamp and beats an older real one. */
    @Test fun aChosenZoneAfterAGuessIsRealStamped() {
        val at = 1_764_000_000_000L
        SyncedReminders({ db }, { me }, { at }).zoneIfUnset("Europe/Berlin")
        db.tx { Own.settings(db, me, mapOf("timezone" to JsonString("Asia/Tokyo")), at + 60_000) }
        val stored = db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"]!!
        assertEquals(false, stored.h.startsWith("0000000000000-"))
        val old = "1700000000000-0000-phone2"
        RecordMerge.apply(
            db,
            listOf(
                com.onelifestack.core.contract.Change(
                    "settings", Own.SETTINGS_ID, old,
                    com.onelifestack.core.contract.JsonObject.of("timezone" to Own.fieldJson(JsonString("Asia/Kolkata"), old)),
                ),
            ),
        )
        assertEquals("Asia/Tokyo", AccountSettings.read(db).timezone)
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
