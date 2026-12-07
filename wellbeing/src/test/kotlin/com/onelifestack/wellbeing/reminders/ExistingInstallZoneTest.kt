package com.onelifestack.wellbeing.reminders

import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.ui.Screen
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Issue #20 (follow-up to #16): a phone that finished onboarding with the starters skipped before the #16 fix never
 * runs onboarding's last step again, so its reminders kept firing on UTC hours until a reminder was saved. App start
 * now fills the zone in once onboarding is over (a guess, so a zone set on another device still wins), and the
 * reminders already armed are armed again in that zone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExistingInstallZoneTest {
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val kolkata = "Asia/Kolkata"
    private val db = MemoryLocalStore()
    private val t = Instant.parse("2026-12-06T05:00:00Z").toEpochMilli() // 10:30 in Kolkata
    private val armed = ArrayList<Long?>()
    private val runner = ReminderRunner(
        store = { db }, self = { me }, now = { t }, screenInUse = { false }, syncOn = { false }, notify = {},
        arm = { armed += it },
    )
    private var changes = 0

    /** `changed` is what the app wires to `ScreenTimeService.checkSoon`: a reminder check, which arms the next one. */
    private val reminders = SyncedReminders({ db }, { me }, { t }, changed = { changes++; runBlocking { runner.tick() } })
    private val secrets = MemorySecrets()

    private val halfPastOne = Reminder(
        "r-1330", "Stretch", "Stand up.", "🔔", Reminder.Trigger.Clock(null, listOf("13:30")),
        List(7) { true }, "00:00", "00:00", null, true, true,
    )

    /** 13:30 in Kolkata on 6 Dec 2026; 13:30 UTC (the bug) is 19:00 there. */
    private val inKolkata = Instant.parse("2026-12-06T08:00:00Z").toEpochMilli()
    private val inUtc = Instant.parse("2026-12-06T13:30:00Z").toEpochMilli()

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
    }

    private fun onboarding() = Onboarding(secrets, 34, reminders, zone = { kolkata })

    /** An install from before #16: onboarding over (starters skipped), a reminder made since, no zone stored. */
    private fun existingInstall() {
        secrets.putAll(mapOf(Onboarding.STEP to Onboarding.Step.DONE.name.encodeToByteArray()))
        db.tx { Own.reminder(db, me, halfPastOne.id, SyncedReminders.changedFields(null, halfPastOne), t) }
        assertNull(db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone"))
    }

    private fun TestScope.started(): AppController =
        AppController(this, StandardTestDispatcher(testScheduler), onboarding(), Phone()).also {
            it.start()
            advanceUntilIdle()
        }

    @Test fun appStartPutsAnExistingInstallsRemindersInThePhonesZone() = runTest {
        existingInstall()
        assertEquals(inUtc, runner.upcoming()[halfPastOne.id]) // the bug
        val c = started()
        assertTrue(c.screen.value is Screen.Home)
        assertEquals(kolkata, AccountSettings.read(db).timezone)
        assertEquals(Own.madeUpHlc(me), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"]!!.h)
        assertEquals(inKolkata, runner.upcoming()[halfPastOne.id])
    }

    @Test fun remindersAlreadyArmedAreArmedAgainInTheNewZone() = runTest {
        existingInstall()
        runBlocking { runner.tick() } // the job's check before this version: armed on UTC hours
        assertEquals(inUtc, armed.last())
        started()
        assertEquals(1, changes) // the first zone write asks for a check
        assertEquals(inKolkata, armed.last())
        started() // every later start: the zone is there, nothing is written or re-armed
        assertEquals(1, changes)
    }

    private val logged = ArrayList<Pair<String, Throwable?>>()

    private suspend fun jobCheck(store: () -> com.onelifestack.wellbeing.usage.LocalStore = { db }) =
        zoneThenTick(store, { me }, runner, zone = { kolkata }, now = { t }, log = { m, e -> logged += m to e })

    /** The person turned sync on (Settings, [com.onelifestack.wellbeing.sync.EverydayRunner.turnOn]'s first write). */
    private fun syncOn() = db.tx { db.setKv(com.onelifestack.wellbeing.sync.Everyday.SYNC, "on") }

    /**
     * Issue #20 review 1: the app may never be opened after the update; the 15-minute job's check
     * (`ScreenTimeService.remindersNow` calls [zoneThenTick]: the guess, then the tick) arms in the phone's zone on
     * its own.
     */
    @Test fun theJobsCheckAloneArmsInThePhonesZone() = runTest {
        existingInstall()
        jobCheck()
        assertEquals(inKolkata, armed.last())
        assertEquals(Own.madeUpHlc(me), db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"]!!.h)
    }

    /** The job's guess failing (the store closed) still ticks, and says why. */
    @Test fun aFailedGuessInTheJobStillTicks() = runTest {
        existingInstall()
        var reads = 0
        val closing = { if (reads++ == 0) throw IllegalStateException("store closed") else db }
        val due = jobCheck(store = closing)
        assertEquals(inUtc, armed.last()) // ticked, on the stored (UTC) zone
        assertTrue(due.isEmpty())
        assertEquals("zone not set", logged.single().first)
        assertEquals("store closed", logged.single().second?.message)
    }

    /**
     * Issue #20 ruling (joined phones): signed in to an account with sync on, this phone never guesses the zone (the
     * account's zone wins; with none, Settings offers "Use this phone's time zone"). Every guess site: the end of
     * onboarding, every start, the job's check, and a reminder save. Decided from the stored sync choice
     * ([zoneFromAccount], as the app wires it), so an account that can't be read (the main app slow to bind, or dead,
     * reads as signed out) never lets a guess through.
     */
    @Test fun aSignedInSyncedPhoneNeverWritesAGuess() = runTest {
        syncOn()
        val synced = SyncedReminders({ db }, { me }, { t }, changed = { changes++ }, synced = { zoneFromAccount(db) })
        // the end of onboarding (starters skipped)
        Onboarding(MemorySecrets(), 34, synced, zone = { kolkata }).apply { usageDone(); notificationsDone(); startersChosen(null) }
        // a start
        existingInstall()
        AppController(this, StandardTestDispatcher(testScheduler), Onboarding(secrets, 34, synced, zone = { kolkata }), Phone()).start()
        advanceUntilIdle()
        // the job's check
        jobCheck()
        // a reminder save
        assertTrue(synced.save(null, halfPastOne.copy(id = "r-2"), phoneZone = kolkata))
        assertNull(db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone"))
        assertEquals(inUtc, armed.last()) // the account's zone (none here: UTC) until the person picks one
        assertEquals(1, changes) // the save's own change, no zone write
    }

    /** Synced, with no zone on the account: Settings offers this phone's zone (the person's choice, a real stamp). */
    @Test fun aSyncedPhoneWithNoAccountZoneIsOfferedThisPhonesZone() = runTest {
        existingInstall()
        syncOn()
        jobCheck()
        val s = AccountSettings.read(db)
        assertEquals("UTC", s.timezone)
        assertEquals(false, s.timezoneSet)
        assertTrue(s.timezone != kolkata) // TabScreens shows "Use this phone's time zone" while they differ
    }

    @Test fun startBeforeOnboardingIsOverWritesNoZone() = runTest {
        secrets.putAll(mapOf(Onboarding.STEP to Onboarding.Step.STARTERS.name.encodeToByteArray()))
        started()
        assertNull(db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone"))
        assertEquals(0, changes)
    }

    @Test fun startNeverReplacesAStoredZone() = runTest {
        existingInstall()
        val berlin = Field(JsonString("Europe/Berlin"), "1700000000000-0000-phone2")
        db.putFields(FieldTable.SETTINGS, Own.SETTINGS_ID, mapOf("timezone" to berlin))
        started()
        assertEquals(berlin, db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)!!["timezone"])
        assertEquals(0, changes)
    }

    @Test fun aFailedZoneWriteStillOpensHome() = runTest {
        secrets.putAll(mapOf(Onboarding.STEP to Onboarding.Step.DONE.name.encodeToByteArray()))
        val broken = object : com.onelifestack.wellbeing.onboarding.ReminderStore {
            override fun put(reminders: List<Reminder>) = Unit
            override fun all() = emptyList<Reminder>()
            override fun zoneIfUnset(zone: String) = throw IllegalStateException("store closed")
        }
        val c = AppController(
            this, StandardTestDispatcher(testScheduler), Onboarding(secrets, 34, broken, zone = { kolkata }), Phone(),
            log = { m, e -> logged += m to e },
        )
        c.start()
        advanceUntilIdle()
        assertEquals(Screen.Home(), c.screen.value)
        // the failure is logged, with its cause, not swallowed
        val (msg, cause) = logged.single { it.first == "zone not set" }
        assertEquals("store closed", cause?.message)
        assertTrue(cause is IllegalStateException)
        assertTrue(msg.isNotEmpty())
    }

    /** Issue #20 review 3: the zone guess failing never keeps onboarding from ending (start and the job retry it). */
    @Test fun aFailedZoneGuessStillEndsOnboarding() {
        val broken = object : com.onelifestack.wellbeing.onboarding.ReminderStore {
            override fun put(reminders: List<Reminder>) = Unit
            override fun all() = emptyList<Reminder>()
            override fun zoneIfUnset(zone: String) = throw IllegalStateException("store closed")
        }
        val o = Onboarding(secrets, 34, broken, zone = { kolkata })
        o.usageDone()
        o.notificationsDone()
        assertEquals(Onboarding.Step.DONE, o.startersChosen(null))
        assertTrue(Onboarding.finished(secrets))
    }

    /**
     * Issue #20, item 3: the app's device id is never null (`ScreenTimeService.deviceId` makes one on first use), but a
     * store without one writes no zone guess and plans nothing; the reminder itself is still saved.
     */
    @Test fun withoutADeviceIdNoZoneIsGuessed() {
        var planned = 0
        val noId = SyncedReminders({ db }, { null }, { t }, changed = { planned++ })
        noId.zoneIfUnset(kolkata)
        assertNull(db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone"))
        assertEquals(0, planned)
        assertTrue(noId.save(null, halfPastOne, phoneZone = kolkata))
        assertEquals(listOf(halfPastOne), noId.all())
        assertNull(db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone"))
        assertEquals(1, planned) // the reminder's own change
    }
}
