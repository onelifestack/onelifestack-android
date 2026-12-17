package com.onelifestack.wellbeing.reminders

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A clock reminder rings even when nothing but its alarm wakes the phone (Doze holds the 15-minute job back). Android
 * may deliver an inexact alarm late by three quarters of the time it was set ahead (an hour at most from Android 12),
 * and a slot 10 minutes late is never shown: armed 37 minutes ahead in one go, a reminder was lost without a word.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderAlarmTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))
    private val start = 1_800_000_000_000L

    /** Arms for [due] at [now], as every check does, and returns when the alarm was set for. */
    private fun armed(now: Long, due: Long): Long {
        ReminderAlarm.arm(context, due, now)
        return alarms.scheduledAlarms.single().triggerAtMs
    }

    /** The check that reaches [due], each alarm delivered [late] (0 to 1) of the way into its window; and the wakes. */
    private fun rings(due: Long, late: Double): Pair<Long, Int> {
        var now = start
        var wakes = 0
        while (now < due) {
            val at = armed(now, due)
            assertTrue("set in the past", at > now)
            now = at + ((at - now) * 0.75 * late).toLong()
            wakes++
        }
        return now to wakes
    }

    @Test fun aReminderIsAtMostFiveMinutesLateHoweverFarAheadItIsArmed() {
        for (minutes in listOf(1, 5, 7, 12, 20, 37, 60, 180, 840, 1440)) for (late in listOf(0.0, 0.5, 1.0)) {
            val due = start + minutes * 60_000L
            val (at, wakes) = rings(due, late)
            assertTrue("$minutes min ahead, $late: ${(at - due) / 1000} s late", at - due <= 5 * 60_000L)
            assertTrue("$minutes min ahead, $late: $wakes wakes", wakes <= 9)
        }
    }

    @Test fun aNearReminderIsArmedAtItsOwnTime() {
        assertEquals(start + 5 * 60_000L, armed(start, start + 5 * 60_000L))
    }

    @Test fun nothingDueClearsTheAlarm() {
        armed(start, start + 60_000L)
        ReminderAlarm.arm(context, null, start)
        assertEquals(0, alarms.scheduledAlarms.size)
    }
}
