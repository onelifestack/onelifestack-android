package com.onelifestack.wellbeing.reminders

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PR #19 review, timing 4: a restart or an app update re-arms the next reminder check at once. */
class BootRearmTest {
    private var checks = 0
    private var schedules = 0
    private var checkFails = false
    private val logged = ArrayList<String>()

    private suspend fun run(action: String?) = BootRearm.run(
        action,
        check = { checks++; if (checkFails) throw IllegalStateException("db not open") },
        schedule = { schedules++ },
        log = { msg, _ -> logged += msg },
    )

    @Test fun aRestartChecksAndArmsTheNextReminderAndKeepsTheJob() = runTest {
        assertTrue(run("android.intent.action.BOOT_COMPLETED"))
        assertEquals(1, checks)
        assertEquals(1, schedules)
    }

    @Test fun anUpdateOfThisAppDoesTheSame() = runTest {
        assertTrue(run("android.intent.action.MY_PACKAGE_REPLACED"))
        assertEquals(1, checks)
        assertEquals(1, schedules)
    }

    @Test fun anyOtherIntentDoesNothing() = runTest {
        assertFalse(run("android.intent.action.LOCKED_BOOT_COMPLETED")) // the database needs the unlocked storage
        assertFalse(run("com.example.REARM"))
        assertFalse(run(null))
        assertEquals(0, checks)
        assertEquals(0, schedules)
    }

    /** Review of the PR #19 fixes, low 7: the app declares the permission itself, not only through WorkManager's merge. */
    @Test fun theManifestDeclaresThePermissionAndAnUnexportedReceiver() {
        val m = java.io.File("src/main/AndroidManifest.xml").readText()
        assertTrue(m.contains("""<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />"""))
        val receiver = Regex("""<receiver android:name="\.reminders\.ReminderBootReceiver"([^>]*)>(.*?)</receiver>""", RegexOption.DOT_MATCHES_ALL)
            .find(m)!!
        assertTrue(receiver.groupValues[1].contains("""android:exported="false""""))
        assertEquals(BootRearm.ACTIONS, Regex("""<action android:name="([^"]+)"""").findAll(receiver.groupValues[2]).map { it.groupValues[1] }.toSet())
    }

    @Test fun aFailedCheckStillKeepsTheJobAndIsLogged() = runTest {
        checkFails = true
        assertTrue(run("android.intent.action.BOOT_COMPLETED"))
        assertEquals(1, schedules)
        assertEquals(listOf("reminder re-arm after restart failed"), logged)
    }
}
