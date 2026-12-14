package com.onelifestack.wellbeing.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.wellbeing.insights.DeviceState
import com.onelifestack.wellbeing.insights.DeviceStatus
import com.onelifestack.wellbeing.insights.Filter
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.sync.AccountSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Instant

/** The numbers the Material 3 Home, Screen time and Reminders screens show beyond the old ones. */
@RunWith(RobolectricTestRunner::class)
class M3ModelsTest {
    private fun utc(s: String) = Instant.parse(s).toEpochMilli()
    private val tz = "UTC"
    private val now = utc("2026-03-10T14:00:00Z") // a Tuesday
    private fun h(d: String, a: String, at: String, min: Int) = UsageHourRec(d, a, utc(at), min * 60, "h")
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    // ---- Home: the last 7 days ----

    @Test fun homeGivesTheLastSevenDaysTodayLast() {
        val rows = UsageRows(
            hours = listOf(
                h("pixel", "yt", "2026-03-10T07:00:00Z", 60),
                h("pixel", "yt", "2026-03-09T07:00:00Z", 30),
                h("pixel", "yt", "2026-03-04T07:00:00Z", 15),
            ),
        )
        val s = HomeModel.build(now, AccountSettings(), rows, emptyList(), emptyList(), emptyList(), null)
        assertEquals(7, s.last7.size)
        assertEquals(60.0, s.last7.last(), 0.0)
        assertEquals(30.0, s.last7[5], 0.0)
        assertEquals(15.0, s.last7[0], 0.0) // 4 March is 6 days before the 10th
        assertEquals(0.0, s.last7[1], 0.0)
    }

    // ---- Screen time: the daily average, against last week, and the busiest 90 minutes ----

    @Test fun aWeekHasADailyAverageOverTheDaysSoFarAndItsChangeOnLastWeek() {
        val rows = UsageRows(
            hours = listOf(
                h("pixel", "yt", "2026-03-09T07:00:00Z", 60), // Monday
                h("pixel", "yt", "2026-03-10T07:00:00Z", 60), // Tuesday (today)
                h("pixel", "yt", "2026-03-03T07:00:00Z", 140), // last Tuesday
            ),
        )
        val devices = listOf(DeviceStatus("pixel", "Pixel", "android", DeviceState.HERE, now, now))
        val week = TimeModel.build(now, tz, "2026-03-10", true, Filter(), rows, devices)
        assertEquals(120.0, week.total, 0.0)
        assertEquals(60.0, week.perDay!!, 0.0) // 120 minutes over the 2 days so far
        assertEquals(60.0 - 20.0, week.perDayVsLastWeek!!, 0.001) // last week: 140 over 7 days
        val day = TimeModel.build(now, tz, "2026-03-10", false, Filter(), rows, devices)
        assertNull(day.perDay)
        assertNull(day.perDayVsLastWeek)
    }

    @Test fun theBusiestNinetyMinutesComeFromTheSessions() {
        val s = listOf(
            SessionRec("a", "pixel", "yt", utc("2026-03-10T09:00:00Z"), utc("2026-03-10T09:20:00Z"), "h"),
            SessionRec("b", "pixel", "yt", utc("2026-03-10T21:30:00Z"), utc("2026-03-10T22:50:00Z"), "h"),
        )
        val peak = com.onelifestack.wellbeing.insights.Insights.peak(s, com.onelifestack.wellbeing.insights.Range(utc("2026-03-10T00:00:00Z"), utc("2026-03-11T00:00:00Z")), tz)
        assertNotNull(peak)
        assertEquals("21:30", peak!!.from)
        assertEquals("23:00", peak.to)
        assertNull(com.onelifestack.wellbeing.insights.Insights.peak(emptyList(), com.onelifestack.wellbeing.insights.Range(0, 1), tz))
    }

    // ---- Reminders ----

    @Test fun remindersSayWhatIsNextAndCountDone() {
        val water = Starters.ALL.first()
        assertEquals("Next: Drink water at 15:00, in 60 minutes", RemindersModel.nextLine(Starters.ALL, mapOf(water.id to utc("2026-03-10T15:00:00Z")), now, tz))
        assertEquals("Nothing coming up in the next day.", RemindersModel.nextLine(Starters.ALL, emptyMap(), now, tz))
    }

    // ---- Appearance ----

    @Test fun appearanceIsLightDarkOrSameAsPhoneAndKeptForTheNextStart() {
        ctx.getSharedPreferences("ols_theme", Context.MODE_PRIVATE).edit().clear().commit()
        ThemeChoice.load(ctx)
        assertEquals(ThemeMode.LIGHT, ThemeChoice.mode.value)
        ThemeChoice.setMode(ctx, ThemeMode.SYSTEM)
        ThemeChoice.load(ctx)
        assertEquals(ThemeMode.SYSTEM, ThemeChoice.mode.value)
        assertFalse("only an explicit Dark is 'dark'", ThemeChoice.dark.value)
        ThemeChoice.setMode(ctx, ThemeMode.DARK)
        assertTrue(ThemeChoice.load(ctx))
        ThemeChoice.setMode(ctx, ThemeMode.LIGHT)
        assertFalse(ThemeChoice.load(ctx))
    }

    @Test fun darkOnScreenIsDarkChosenOrSystemNightOnlyWhenFollowingThePhone() {
        assertFalse(ThemeChoice.isDark(ThemeMode.LIGHT, systemDark = true))
        assertTrue(ThemeChoice.isDark(ThemeMode.DARK, systemDark = false))
        assertTrue(ThemeChoice.isDark(ThemeMode.SYSTEM, systemDark = true))
        assertFalse(ThemeChoice.isDark(ThemeMode.SYSTEM, systemDark = false))
    }

    @Test fun anOlderKeptDarkChoiceIsStillDark() {
        ctx.getSharedPreferences("ols_theme", Context.MODE_PRIVATE).edit().clear().putBoolean("dark", true).commit()
        assertTrue(ThemeChoice.load(ctx))
        assertEquals(ThemeMode.DARK, ThemeChoice.mode.value)
    }
}
