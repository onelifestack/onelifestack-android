package com.onelifestack.android.reminders

import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncEngine
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.core.contract.JsonString
import com.onelifestack.android.usage.MemoryLocalStore
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * Issue #20 (main app): the background reminder check (`ScreenTimeService.remindersNow` calls [zoneThenTick]) gives an
 * install that ended onboarding on "UTC" this phone's zone, then ticks, so it arms in that zone with the app never
 * opened. A new account made here only: a joined phone gets the account's zone by sync.
 */
class JobZoneTest {
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val kolkata = "Asia/Kolkata"
    private val db = MemoryLocalStore()
    private val t = Instant.parse("2026-12-06T05:00:00Z").toEpochMilli() // 10:30 in Kolkata
    private val armed = ArrayList<Long?>()
    private val runner = ReminderRunner(
        store = { db }, self = { me }, now = { t }, screenInUse = { false }, syncOn = { false }, canShow = { true },
        fetchPresence = { emptyList() }, announce = {}, dataKey = { null }, notify = {}, arm = { armed += it },
    )
    private val secrets = MemorySecrets()
    private val logged = ArrayList<Pair<String, Throwable?>>()

    private val halfPastOne = Reminder(
        "r-1330", "Stretch", "Stand up.", "🔔", Reminder.Trigger.Clock(null, listOf("13:30")),
        List(7) { true }, "00:00", "00:00", null, true, true,
    )

    /** 13:30 in Kolkata on 6 Dec 2026; 13:30 UTC (the bug) is 19:00 there. */
    private val inKolkata = Instant.parse("2026-12-06T08:00:00Z").toEpochMilli()
    private val inUtc = Instant.parse("2026-12-06T13:30:00Z").toEpochMilli()

    /** Onboarding over on [path], a reminder made since, no zone stored. */
    private fun existingInstall(path: Onboarding.Path) {
        secrets.putAll(mapOf(Onboarding.STEP to "DONE".encodeToByteArray(), Onboarding.PATH to path.name.encodeToByteArray()))
        db.tx { Own.reminder(db, me, halfPastOne.id, SyncedReminders.changedFields(null, halfPastOne), t) }
    }

    private suspend fun jobCheck(store: () -> SyncDb = { db }) =
        zoneThenTick(store, { me }, runner, secrets, sdk = 34, zone = { kolkata }, now = { t }, log = { m, e -> logged += m to e })

    private fun zoneField() = db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get("timezone")

    @Test fun theJobsCheckAloneArmsANewAccountInThePhonesZone() = runTest {
        existingInstall(Onboarding.Path.ACCOUNT)
        jobCheck()
        assertEquals(inKolkata, armed.last())
        assertEquals(Own.madeUpHlc(me), zoneField()!!.h)
    }

    @Test fun aJoinedPhoneGuessesNothingBeforeItHasReadTheAccount() = runTest {
        existingInstall(Onboarding.Path.PAIRED)
        jobCheck()
        assertNull(zoneField())
        assertEquals(inUtc, armed.last()) // the account's zone may still arrive with the first pull
    }

    /**
     * Device run finding: a phone that joined an account with no zone said "Reminder times follow UTC (not chosen
     * yet)". As wellbeing #20/#36: once a pull has read the account and it has no zone, this phone's zone is guessed,
     * with the lowest stamp, so a real zone set on any device still wins.
     */
    @Test fun aJoinedPhoneWhoseAccountHasNoZoneGuessesItsOwnWithTheLowestStamp() = runTest {
        existingInstall(Onboarding.Path.PAIRED)
        db.tx { db.setKv(SyncEngine.PULLED, "1") }
        jobCheck()
        assertEquals(kolkata, (zoneField()!!.v as JsonString).value)
        assertEquals(Own.madeUpHlc(me), zoneField()!!.h)
        assertEquals(inKolkata, armed.last())
    }

    @Test fun aJoinedPhoneKeepsTheAccountsZone() = runTest {
        existingInstall(Onboarding.Path.PAIRED)
        val other = "bbbbbbbb-0000-4000-8000-000000000002"
        db.tx {
            Own.settings(db, other, mapOf("timezone" to JsonString("Europe/London")), t - 60_000)
            db.setKv(SyncEngine.PULLED, "1")
        }
        jobCheck()
        assertEquals("Europe/London", (zoneField()!!.v as JsonString).value)
    }

    @Test fun beforeOnboardingEndsTheJobGuessesNothing() = runTest {
        existingInstall(Onboarding.Path.ACCOUNT)
        secrets.putAll(mapOf(Onboarding.STEP to "SYNC".encodeToByteArray()))
        jobCheck()
        assertNull(zoneField())
    }

    @Test fun aFailedGuessStillTicksAndIsLogged() = runTest {
        existingInstall(Onboarding.Path.ACCOUNT)
        var reads = 0
        jobCheck(store = { if (reads++ == 0) throw IllegalStateException("database closed") else db })
        assertEquals(inUtc, armed.last())
        assertEquals("zone not set", logged.single().first)
        assertEquals("database closed", logged.single().second?.message)
    }
}
