package com.onelifestack.android.reminders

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

    @Test fun aFailedCheckStillKeepsTheJobAndIsLogged() = runTest {
        checkFails = true
        assertTrue(run("android.intent.action.BOOT_COMPLETED"))
        assertEquals(1, schedules)
        assertEquals(listOf("reminder re-arm after restart failed"), logged)
    }
}
