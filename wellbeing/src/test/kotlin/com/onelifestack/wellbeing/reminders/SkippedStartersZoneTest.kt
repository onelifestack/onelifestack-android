package com.onelifestack.wellbeing.reminders

import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.ui.RemindersModel
import com.onelifestack.wellbeing.ui.Screen
import com.onelifestack.wellbeing.ui.TabsController
import com.onelifestack.wellbeing.ui.TabsData
import com.onelifestack.wellbeing.ui.UsageRows
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/**
 * Issue #16 (7T, 6 Dec 2026): with the starters skipped, the reminder zone stayed "UTC", so a reminder set for 13:30
 * on a phone in Asia/Kolkata was armed at 19:00 there (13:30 UTC). The zone is now the phone's whenever onboarding
 * ends, and the first reminder save fills it in if it is still unset.
 */
class SkippedStartersZoneTest {
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val kolkata = "Asia/Kolkata"
    private val db = MemoryLocalStore()
    private var t = Instant.parse("2026-12-06T05:00:00Z").toEpochMilli() // 10:30 in Kolkata
    private var changes = 0
    private val reminders = SyncedReminders({ db }, { me }, { t }, changed = { changes++ })
    private val runner = ReminderRunner(store = { db }, self = { me }, now = { t }, screenInUse = { false }, syncOn = { false }, notify = {})

    private val halfPastOne = Reminder(
        "r-1330", "Stretch", "Stand up.", "🔔", Reminder.Trigger.Clock(null, listOf("13:30")),
        List(7) { true }, "00:00", "00:00", null, true, true,
    )

    /** 13:30 in Kolkata on 6 Dec 2026 is 08:00 UTC; 13:30 UTC (the bug) would be 19:00 there. */
    private val due = Instant.parse("2026-12-06T08:00:00Z").toEpochMilli()

    private fun skipOnboarding() = Onboarding(MemorySecrets(), 34, reminders, zone = { kolkata }).run {
        usageDone()
        notificationsDone()
        startersChosen(null)
    }

    @Test fun skippingTheStartersSetsThePhonesZone() {
        assertEquals(Onboarding.Step.DONE, skipOnboarding())
        val s = AccountSettings.read(db)
        assertEquals(kolkata, s.timezone)
        assertEquals(true, s.timezoneSet)
        // a guess, so a zone another device chose still wins when it syncs in
        assertEquals(Own.madeUpHlc(me), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"]!!.h)
    }

    @Test fun aReminderMadeAfterSkippingIsScheduledInThePhonesZone() {
        skipOnboarding()
        reminders.save(null, halfPastOne)
        assertEquals(due, runner.upcoming()[halfPastOne.id])
        // the list's "Next at" is that same instant, in the zone the engine scheduled in
        val snap = runner.snapshot()
        val row = RemindersModel.rows(snap.reminders, snap.events, runner.upcoming(), t, snap.settings.timezone).single()
        assertEquals("Next at 13:30", row.today)
    }

    /** A phone onboarded before the fix (starters skipped, zone never set): its first reminder save sets the zone. */
    @Test fun theFirstSaveSetsTheZoneIfItIsStillUnset() {
        reminders.save(null, halfPastOne, phoneZone = kolkata)
        assertEquals(kolkata, AccountSettings.read(db).timezone)
        assertEquals(Own.madeUpHlc(me), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"]!!.h)
        assertEquals(due, runner.upcoming()[halfPastOne.id])
    }

    @Test fun aSaveNeverReplacesAZoneAlreadyStored() {
        val h = "1700000000000-0000-phone2"
        db.putFields(FieldTable.SETTINGS, Own.SETTINGS_ID, mapOf("timezone" to Field(JsonString("Europe/Berlin"), h)))
        reminders.save(null, halfPastOne, phoneZone = kolkata)
        assertEquals(Field(JsonString("Europe/Berlin"), h), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"])
    }

    /** Only the zone was missing (a switch flipped to its own value): the guess is still written, and sync is told. */
    @Test fun aZoneWrittenOnSaveIsSentEvenWhenNoReminderFieldChanged() {
        reminders.save(null, halfPastOne) // no zone known here
        val r = reminders.all().single()
        changes = 0
        reminders.save(r, r, phoneZone = kolkata)
        assertEquals(kolkata, AccountSettings.read(db).timezone)
        assertEquals(1, changes)
    }

    /** The Reminders screen says which zone its times are in: the one the engine schedules in. */
    @Test fun theRemindersScreenShowsTheZoneItsTimesFollow() {
        skipOnboarding()
        reminders.save(null, halfPastOne)
        var shown: Screen = Screen.Reminders()
        val tabs = TabsController(
            Data(), show = { shown = it }, current = { shown },
            io = { _, block -> runBlocking { block() }; Job().apply { complete() } },
        )
        tabs.goReminders()
        val s = shown as Screen.Reminders
        assertEquals(kolkata, s.timezone)
        assertEquals(true, s.timezoneSet)
        assertEquals("Reminder times follow Asia/Kolkata.", com.onelifestack.wellbeing.ui.zoneLine(s.timezone!!, s.timezoneSet))
        assertEquals("Next at 13:30", s.rows!!.single().today)
    }

    private inner class Data : TabsData {
        override fun now() = t
        override fun phoneZone() = kolkata
        override fun selfId() = me
        override fun usage(from: Long, to: Long) = UsageRows()
        override fun snapshot() = runner.snapshot()
        override fun upcoming() = runner.upcoming()
        override fun saveReminder(before: Reminder?, after: Reminder) = reminders.save(before, after, phoneZone())
        override fun deleteReminder(id: String) = reminders.delete(id)
        override fun saveSettings(patch: Map<String, JsonValue>) = Unit
        override fun syncOn() = false
        override fun newId() = "new-1"
        override val version = "test"
    }
}
