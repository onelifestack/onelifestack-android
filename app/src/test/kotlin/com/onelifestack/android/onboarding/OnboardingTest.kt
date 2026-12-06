package com.onelifestack.android.onboarding

import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.onboarding.Onboarding.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class MemoryReminders : ReminderStore {
    val rows = LinkedHashMap<String, String>()
    var zone: String? = null
    override fun put(reminders: List<Reminder>) = reminders.forEach { rows[it.id] = ReminderJson.write(it) }
    override fun all() = rows.values.map(ReminderJson::read)
    override fun zoneIfUnset(zone: String) { if (this.zone == null) this.zone = zone }
}

class OnboardingTest {
    private val secrets = MemorySecrets()
    private val reminders = MemoryReminders()

    @Test fun aNewAccountGoesThroughEveryStepOnAndroid13() {
        val o = Onboarding(secrets, 34, reminders)
        assertNull(o.step())
        assertEquals(Step.NAME, o.begin(Onboarding.Path.ACCOUNT))
        assertEquals(Step.USAGE, o.named("  Om's Pixel "))
        assertEquals("Om's Pixel", o.deviceName())
        assertTrue(o.namePending())
        assertEquals(Step.NOTIFICATIONS, o.usageDone())
        assertEquals(Step.STARTERS, o.notificationsDone())
        assertEquals(Step.SYNC, o.startersChosen(setOf("starter-water")))
        assertEquals(Step.DONE, o.syncChosen(true))
        assertEquals(true, o.syncOn())
        assertEquals(Step.DONE, o.step())
    }

    @Test fun belowAndroid13ThereIsNoNotificationStepAndAQrDeviceSkipsStartersAndSync() {
        val o = Onboarding(secrets, 30, reminders)
        o.begin(Onboarding.Path.PAIRED)
        o.named("Tablet")
        assertEquals(Step.DONE, o.usageDone())
        assertTrue(reminders.rows.isEmpty())
    }

    @Test fun itResumesAfterTheProcessDiesAndBeginsOnlyOnce() {
        Onboarding(secrets, 34, reminders).apply { begin(Onboarding.Path.ACCOUNT); named("Phone") }
        val again = Onboarding(secrets, 34, reminders) // a new process
        assertEquals(Step.USAGE, again.step())
        assertEquals(Step.USAGE, again.begin(Onboarding.Path.PAIRED)) // already running: unchanged
        assertEquals(Step.NOTIFICATIONS, again.usageDone())
    }

    @Test fun startersAreStoredWithThePersonsChoicesAndSkippingStoresNone() {
        val o = Onboarding(secrets, 34, reminders)
        o.begin(Onboarding.Path.ACCOUNT)
        o.startersChosen(setOf("starter-eyes", "starter-walk"))
        val on = reminders.all().associate { it.id to it.on }
        assertEquals(mapOf("starter-water" to false, "starter-break" to false, "starter-walk" to true, "starter-eyes" to true), on)
        val skipped = MemoryReminders()
        Onboarding(MemorySecrets(), 34, skipped).apply { begin(Onboarding.Path.ACCOUNT); startersChosen(null) }
        assertTrue(skipped.rows.isEmpty())
    }

    @Test fun aNewAccountsStartersTakeThisPhonesTimeZoneUnlessTheAccountHasOne() {
        val o = Onboarding(secrets, 34, reminders, zone = { "Asia/Kolkata" })
        o.begin(Onboarding.Path.ACCOUNT)
        o.startersChosen(setOf("starter-water"))
        assertEquals("Asia/Kolkata", reminders.zone)
        // skipped: nothing is stored, the zone included
        val skipped = MemoryReminders()
        Onboarding(MemorySecrets(), 34, skipped, zone = { "Asia/Kolkata" }).apply { begin(Onboarding.Path.ACCOUNT); startersChosen(null) }
        assertNull(skipped.zone)
    }

    /** Issue #20: skipped starters (and any sync answer) still end onboarding on this phone's zone, as a guess. */
    @Test fun onboardingEndsOnThisPhonesZoneEvenWithTheStartersSkipped() {
        val skipped = MemoryReminders()
        val o = Onboarding(MemorySecrets(), 34, skipped, zone = { "Asia/Kolkata" })
        o.begin(Onboarding.Path.ACCOUNT)
        o.named("Phone")
        o.usageDone()
        o.notificationsDone()
        o.startersChosen(null)
        assertNull(skipped.zone) // on the sync step: not over yet
        assertEquals(Step.DONE, o.syncSkipped())
        assertEquals("Asia/Kolkata", skipped.zone)
        assertTrue(skipped.rows.isEmpty())
    }

    /**
     * Issue #20 review 4: a joined phone never guesses the zone, at the end of onboarding or later. Guesses all carry
     * the made-up stamp `0000000000000-0000-<deviceId>`, so between two guesses the higher device id wins: a joiner's
     * guess could replace the zone the account's own phone guessed, on every device. It gets the account's by sync.
     */
    @Test fun aJoinedPhoneNeverGuessesTheZone() {
        val r = MemoryReminders()
        val o = Onboarding(MemorySecrets(), 34, r, zone = { "Asia/Kolkata" })
        o.begin(Onboarding.Path.PAIRED)
        o.named("Tablet")
        o.usageDone()
        assertEquals(Step.DONE, o.notificationsDone())
        o.zoneIfDone() // every start and reminder check
        assertNull(r.zone)
    }

    /** Issue #20 review 3: the zone guess failing never keeps onboarding from ending (start and the job retry it). */
    @Test fun aFailedZoneGuessStillEndsOnboarding() {
        val s = MemorySecrets()
        val broken = object : ReminderStore by MemoryReminders() {
            override fun zoneIfUnset(zone: String) = throw IllegalStateException("database closed")
        }
        val o = Onboarding(s, 34, broken, zone = { "Asia/Kolkata" })
        o.begin(Onboarding.Path.ACCOUNT)
        o.named("Phone")
        o.usageDone()
        o.notificationsDone()
        o.startersChosen(null)
        assertEquals(Step.DONE, o.syncSkipped())
        assertEquals(Step.DONE, o.step())
        assertTrue(Onboarding.finished(s))
        // starters saved: the guess right after them fails too, and the step still moves on
        val o2 = Onboarding(MemorySecrets(), 34, broken, zone = { "Asia/Kolkata" })
        o2.begin(Onboarding.Path.ACCOUNT)
        o2.named("Phone")
        o2.usageDone()
        o2.notificationsDone()
        assertEquals(Step.SYNC, o2.startersChosen(setOf("starter-water")))
    }

    /** Issue #20: a phone that ended onboarding before the fix gets the zone at start; never before onboarding ends. */
    @Test fun zoneIfDoneWritesOnlyOnceOnboardingIsOver() {
        val r = MemoryReminders()
        val s = MemorySecrets()
        val o = Onboarding(s, 34, r, zone = { "Asia/Kolkata" })
        o.zoneIfDone() // never onboarded here
        o.begin(Onboarding.Path.ACCOUNT)
        o.zoneIfDone()
        assertNull(r.zone)
        s.putAll(mapOf(Onboarding.STEP to Step.DONE.name.encodeToByteArray()))
        o.zoneIfDone()
        assertEquals("Asia/Kolkata", r.zone)
    }

    @Test fun aNameMustBe1To80Characters() {
        val o = Onboarding(secrets, 34, reminders)
        o.begin(Onboarding.Path.ACCOUNT)
        assertFalse(runCatching { o.named("   ") }.isSuccess)
        assertFalse(runCatching { o.named("x".repeat(81)) }.isSuccess)
        assertEquals(Step.NAME, o.step())
    }

    /**
     * The starters are the web's (`reminders/starters.ts` in the private onelifestack-app), field for field. It reads
     * the local, git-ignored copy in docs/vendor/ (CLAUDE.md); where there is none (CI, a fresh clone) it is skipped.
     */
    @Test fun theStartersMatchTheWebs() {
        val file = java.io.File("../docs/vendor/onelifestack-app/web-platform/reminders/starters.ts")
        assumeTrue("no local copy of the web's starters.ts (docs/vendor/ is git-ignored)", file.exists())
        val ts = file.readText()
        for (r in Starters.ALL) {
            val block = ts.substringAfter("id: \"${r.id}\"").substringBefore("},\n  {").substringBefore("].map")
            assertTrue(r.id, block.contains("title: \"${r.title}\""))
            assertTrue(r.id, block.contains("message: \"${r.message}\""))
            assertTrue(r.id, block.contains("icon: \"${r.icon}\""))
            val trigger = when (val t = r.trigger) {
                is Reminder.Trigger.Clock -> "{ kind: \"clock\", every: ${t.every ?: "null"}, at: [${t.at.joinToString { "\"$it\"" }}] }"
                is Reminder.Trigger.Screen -> "{ kind: \"screen\", after: ${t.after}, pause: ${t.pause} }"
            }
            assertTrue("${r.id} $trigger", block.contains("trigger: $trigger"))
            assertTrue(r.id, block.contains("days: ${if (r.days.all { it }) "EVERY_DAY" else "WEEKDAYS"}"))
            assertTrue(r.id, block.contains("from: \"${r.from}\"") && block.contains("until: \"${r.until}\""))
            assertTrue(r.id, block.contains("markDone: ${r.markDone}") && block.contains("on: ${r.on}"))
        }
        assertEquals(4, Regex("id: \"starter-").findAll(ts).count())
        assertEquals(List(7) { it < 5 }, Starters.ALL.single { it.id == "starter-walk" }.days)
    }

    @Test fun aReminderRoundTripsThroughItsJson() {
        for (r in Starters.ALL) assertEquals(r, ReminderJson.read(ReminderJson.write(r)))
        assertTrue(ReminderJson.write(Starters.ALL[0]).startsWith("{\"id\":\"starter-water\",\"title\":\"Drink water\""))
        assertTrue(ReminderJson.write(Starters.ALL[0]).contains("\"trigger\":{\"kind\":\"clock\",\"every\":60,\"at\":[]}"))
    }
}
