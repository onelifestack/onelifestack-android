package com.onelifestack.wellbeing.onboarding

import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.Onboarding.Step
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

/** The onboarding steps without the account ones: Usage Access, notifications (13+), starters. */
class OnboardingStepsTest {
    private val secrets = MemorySecrets()
    private val reminders = MemoryReminders()

    @Test fun aFreshInstallStartsAtUsageAccessAndGoesThroughEveryStepOnAndroid13() {
        val o = Onboarding(secrets, 34, reminders)
        assertEquals(Step.USAGE, o.step())
        assertFalse(Onboarding.finished(secrets))
        assertEquals(Step.NOTIFICATIONS, o.usageDone())
        assertEquals(Step.STARTERS, o.notificationsDone())
        assertEquals(Step.DONE, o.startersChosen(setOf("starter-water")))
        assertEquals(Step.DONE, o.step())
        assertTrue(Onboarding.finished(secrets))
    }

    @Test fun belowAndroid13ThereIsNoNotificationStep() {
        val o = Onboarding(secrets, 30, reminders)
        assertEquals(Step.STARTERS, o.usageDone())
        assertEquals(Step.USAGE, o.back(Step.STARTERS))
    }

    @Test fun backGoesOneStepAndNotFromTheFirstOrTheLast() {
        val o = Onboarding(secrets, 34, reminders)
        assertNull(o.back(Step.USAGE))
        o.usageDone()
        o.notificationsDone()
        assertEquals(Step.NOTIFICATIONS, o.back(Step.STARTERS))
        assertEquals(Step.NOTIFICATIONS, Onboarding(secrets, 34, reminders).step()) // stored
        assertNull(o.back(Step.DONE))
    }

    @Test fun itResumesAfterTheProcessDies() {
        Onboarding(secrets, 34, reminders).usageDone()
        val again = Onboarding(secrets, 34, reminders) // a new process
        assertEquals(Step.NOTIFICATIONS, again.step())
        assertEquals(Step.STARTERS, again.notificationsDone())
    }

    @Test fun startersAreStoredWithThePersonsChoicesAndSkippingStoresNone() {
        val o = Onboarding(secrets, 34, reminders)
        o.startersChosen(setOf("starter-eyes", "starter-walk"))
        val on = reminders.all().associate { it.id to it.on }
        assertEquals(mapOf("starter-water" to false, "starter-break" to false, "starter-walk" to true, "starter-eyes" to true), on)
        assertEquals(setOf("starter-eyes", "starter-walk"), o.chosenStarters())
        val skipped = MemoryReminders()
        val s = Onboarding(MemorySecrets(), 34, skipped)
        s.startersChosen(null)
        assertTrue(skipped.rows.isEmpty())
        assertNull(s.chosenStarters())
    }

    @Test fun theStartersTakeThisPhonesTimeZoneUnlessOneIsSet() {
        val o = Onboarding(secrets, 34, reminders, zone = { "Asia/Kolkata" })
        o.startersChosen(setOf("starter-water"))
        assertEquals("Asia/Kolkata", reminders.zone)
        // issue #16: skipped stores no starters, but the zone is still the phone's (else reminders made later fire on
        // UTC hours); was "skipped stores no zone", which was the bug
        val skipped = MemoryReminders()
        Onboarding(MemorySecrets(), 34, skipped, zone = { "Asia/Kolkata" }).startersChosen(null)
        assertTrue(skipped.rows.isEmpty())
        assertEquals("Asia/Kolkata", skipped.zone)
        // a zone already there is kept
        val set = MemoryReminders().apply { zone = "Europe/Berlin" }
        Onboarding(MemorySecrets(), 34, set, zone = { "Asia/Kolkata" }).startersChosen(null)
        assertEquals("Europe/Berlin", set.zone)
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

    /** A TV can't show a reminder: Usage Access, then Home. */
    @Test fun withoutRemindersUsageAccessIsTheOnlyStep() {
        val o = Onboarding(MemorySecrets(), 34, reminders, reminds = false)
        assertEquals(Step.USAGE, o.step())
        assertEquals(Step.DONE, o.usageDone())
    }
}
