package com.onelifestack.wellbeing.ui

import com.onelifestack.wellbeing.insights.DeviceState
import com.onelifestack.wellbeing.insights.DeviceStatus
import com.onelifestack.wellbeing.insights.Filter
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.sync.AppRec
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.wellbeing.usage.Today
import com.onelifestack.wellbeing.usage.Tracking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The tab screens' rules (the web's ReminderEditPage, HomePage and ScreenTimePage tests where they apply). */
class TabModelsTest {
    private fun utc(s: String) = Instant.parse(s).toEpochMilli()

    // ---- reminder editor ----

    @Test fun aScreenUseTriggerOf50And5Saves() {
        val r = ReminderForm(title = "Stretch", screen = true, after = 50, pause = 5).toReminder("r1")
        assertEquals(Reminder.Trigger.Screen(50, 5), r.trigger)
        assertEquals(emptyMap<String, String>(), ReminderForm(title = "Stretch", screen = true).validate())
    }

    @Test fun asksForATitleAPickedDayAndAPickedDevice() {
        val bad = ReminderForm(title = "  ", days = List(7) { false }, devices = emptyList()).validate()
        assertEquals("Give it a title", bad["title"])
        assertEquals("Pick at least one day", bad["days"])
        assertEquals("Pick at least one device", bad["devices"])
    }

    @Test fun checksSetTimesAndKeepsASavedValueThatIsNotAPreset() {
        assertEquals("Add at least one time", ReminderForm(title = "t", every = null).validate()["at"])
        assertEquals("Fill in every time", ReminderForm(title = "t", every = null, at = listOf("9:00")).validate()["at"])
        assertEquals("Each time can be there once", ReminderForm(title = "t", every = null, at = listOf("09:00", "09:00")).validate()["at"])
        assertEquals("Use a time like 09:00", ReminderForm(title = "t", from = "25:00").validate()["from"])
        assertEquals(listOf(30, 45, 60, 120), ReminderForm.withCurrent(ReminderForm.EVERY, 45))
        val water = Starters.ALL.first()
        assertEquals(water, ReminderForm.of(water).toReminder(water.id)) // opening and saving changes nothing
        val walk = Starters.ALL.first { it.id == "starter-walk" }
        assertEquals(walk, ReminderForm.of(walk).toReminder(walk.id))
    }

    // ---- app#775 mirror: set times are their own hours (From/Until hidden, saved all day) ----

    @Test fun setTimesOutsideTheDefaultHoursSaveAllDay() {
        val f = ReminderForm(title = "Night pill", every = null, at = listOf("21:50")) // new: From/Until 09:00–18:00
        assertEquals(emptyMap<String, String>(), f.validate())
        val body = SyncedReminders.changedFields(null, f.toReminder("r1"))
        assertEquals(JsonString("00:00"), body["from"])
        assertEquals(JsonString("00:00"), body["until"])
    }

    @Test fun hiddenFromAndUntilAreNotChecked() {
        val f = ReminderForm(title = "t", every = null, at = listOf("21:50"), from = "", until = "9")
        assertEquals(emptyMap<String, String>(), f.validate())
        assertEquals("Use a time like 09:00", ReminderForm(title = "t", every = 60, from = "").validate()["from"])
        assertEquals("Use a time like 09:00", ReminderForm(title = "t", screen = true, from = "").validate()["from"])
    }

    @Test fun anOldSetTimesReminderWithNarrowHoursIsWidenedOnSave() {
        val old = Reminder("r1", "Pill", "", "💊", Reminder.Trigger.Clock(null, listOf("21:50")), List(7) { true }, "09:00", "18:00", null, true, true)
        val start = ReminderForm.of(old)
        assertEquals(old, start.saved(old.id)) // the diff runs against the saved values, not the all-day form
        val sent = SyncedReminders.changedFields(start.saved(old.id), start.toReminder(old.id))
        assertEquals(mapOf("from" to JsonString("00:00"), "until" to JsonString("00:00")), sent)
    }

    @Test fun everyNMinutesAndScreenUseKeepTheirHours() {
        val r = ReminderForm(title = "Water", every = 60, from = "09:00", until = "18:00").toReminder("r1")
        assertEquals("09:00" to "18:00", r.from to r.until)
        val s = ReminderForm(title = "Stretch", screen = true, every = null, from = "10:00", until = "17:00").toReminder("r2")
        assertEquals("10:00" to "17:00", s.from to s.until)
        val water = Starters.ALL.first { it.id == "starter-water" }
        val f = ReminderForm.of(water)
        assertEquals(emptyMap<String, JsonValue>(), SyncedReminders.changedFields(f.saved(water.id), f.toReminder(water.id)))
    }

    @Test fun devicesWithoutAnUntickedOneAndAllTickedIsEveryDevice() {
        val all = listOf("a", "b", "c")
        val f = ReminderForm(title = "t").toggleDevice(all, "b", false)
        assertEquals(listOf("a", "c"), f.devices)
        assertNull(f.toggleDevice(all, "b", true).devices)
    }

    // ---- Home ----

    private val tz = "UTC"
    private val now = utc("2026-03-10T14:00:00Z")
    private fun h(d: String, a: String, at: String, min: Int) = UsageHourRec(d, a, utc(at), min * 60, "h")

    @Test fun homeShowsTodaysTotalTheSplitTheStaleBannerAndTheTopApp() {
        val rows = UsageRows(
            hours = listOf(h("pixel", "yt", "2026-03-10T07:00:00Z", 60), h("lap", "ide", "2026-03-10T09:00:00Z", 30)),
            apps = listOf(AppRec("yt", "YouTube", "Video", null), AppRec("ide", "Editor", "Work", null)),
        )
        val devices = listOf(
            DeviceStatus("pixel", "Pixel", "android", DeviceState.HERE, now, now),
            DeviceStatus("lap", "Laptop", "desktop", DeviceState.BEHIND, utc("2026-03-10T11:05:00Z"), now),
        )
        val water = Starters.ALL.first()
        val events = listOf(EventRec("e1", water.id, "pixel", "s1", "done", utc("2026-03-10T09:00:00Z")), EventRec("e2", water.id, "pixel", "s2", "done", utc("2026-03-10T10:00:00Z")))
        val s = HomeModel.build(now, AccountSettings(displayName = "Om"), rows, devices, Starters.ALL, events, water.id to utc("2026-03-10T15:00:00Z"))
        assertEquals("Good afternoon, Om", s.greeting)
        assertEquals("Tuesday 10 March", s.dateLine)
        assertEquals(90.0, s.total, 0.0)
        assertEquals(listOf(DeviceShare("pixel", "Pixel", "android", 60.0), DeviceShare("lap", "Laptop", "desktop", 30.0)), s.split)
        assertEquals(listOf("Your Laptop hasn't synced since 11:05, so today's computer time stops there."), s.stale)
        assertEquals("yt", s.top.first().appId)
        assertEquals("Drink water next at 15:00, in 60 minutes", s.next)
        assertEquals(listOf("water" to 2, "breaks" to 0, "walks so far" to 0), s.done)
        assertTrue(!s.noUsage)
    }

    @Test fun homeSaysNothingIsComingUpAndThereIsNoScreenTimeYet() {
        val s = HomeModel.build(now, AccountSettings(), UsageRows(), emptyList(), emptyList(), emptyList(), null)
        assertEquals("Nothing coming up in the next day.", s.next)
        assertTrue(s.noUsage)
        assertEquals("Good afternoon", s.greeting)
    }

    @Test fun aCustomReminderKeepsItsTitleInTheDoneCounts() =
        assertEquals("Stretch", HomeModel.doneLabel("Stretch", 2))

    // ---- statuses ----

    @Test fun offlineTheDevicesComeFromDeviceMetaAndNothingIsCalledMissing() {
        val meta = listOf(DeviceRec("me", "Phone", "android", null, "ok", null, "h"), DeviceRec("lap", "Laptop", "desktop", null, "ok", null, "h"))
        val st = statuses(meta, "me")
        assertEquals(listOf(DeviceState.HERE, DeviceState.SYNCING), st.map { it.status })
    }

    // ---- screen time ----

    @Test fun screenTimeHatchesAMissingDeviceAndFiltersByDevice() {
        val rows = UsageRows(hours = listOf(h("pixel", "yt", "2026-03-10T07:00:00Z", 60), h("lap", "ide", "2026-03-10T09:00:00Z", 30)))
        val devices = listOf(DeviceStatus("pixel", "Pixel", "android", DeviceState.HERE, now, now), DeviceStatus("lap", "Laptop", "desktop", DeviceState.MISSING, utc("2026-03-10T10:00:00Z"), null))
        val v = TimeModel.build(now, tz, "2026-03-10", false, Filter(), rows, devices)
        assertEquals("Today", v.title)
        assertEquals(90.0, v.total, 0.0)
        assertTrue(v.anyMissing)
        val only = TimeModel.build(now, tz, "2026-03-10", false, Filter(device = "pixel"), rows, devices)
        assertEquals(60.0, only.total, 0.0)
        assertTrue(!only.anyMissing)
        val week = TimeModel.build(now, tz, "2026-03-10", true, Filter(), rows, devices)
        assertEquals(listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), week.bars.map { it.label })
        assertEquals("Mon 9 Mar – Sun 15 Mar", week.title)
    }

    /**
     * Device run finding: after Delete everything, Home said "counted once Usage Access is on" with Usage Access on.
     * With access on, an empty day says nothing is counted yet; the Usage Access line only when it is off.
     */
    @Test fun anEmptyDayBlamesUsageAccessOnlyWhenItIsOff() {
        assertEquals(HomeModel.NO_USAGE_YET, HomeModel.noUsageText(usageOff = false))
        assertEquals(HomeModel.NO_USAGE_ACCESS_OFF, HomeModel.noUsageText(usageOff = true))
        assertTrue(HomeModel.NO_USAGE_ACCESS_OFF.contains("Usage Access"))
        assertTrue(!HomeModel.NO_USAGE_YET.contains("Usage Access"))
    }

    // ---- #40 device run findings ----

    private val water = Starters.ALL.first()
    private fun nextAt(at: String, tzName: String = "UTC", at0: Long = now) =
        HomeModel.build(at0, AccountSettings(timezone = tzName), UsageRows(), emptyList(), Starters.ALL, emptyList(), water.id to utc(at)).next

    /** #40 item 4: "in 1432 minutes" was hard to read. Up to 90 minutes in minutes; later today in hours; then the day. */
    @Test fun theNextReminderSaysHoursPast90MinutesAndTomorrowForTheNextDay() {
        assertEquals("Drink water next at 14:01, in 1 minute", nextAt("2026-03-10T14:01:00Z"))
        assertEquals("Drink water next at 15:30, in 90 minutes", nextAt("2026-03-10T15:30:00Z"))
        assertEquals("Drink water next at 17:20, in about 3 hours", nextAt("2026-03-10T17:20:00Z"))
        assertEquals("Drink water next tomorrow at 00:53", nextAt("2026-03-11T00:53:00Z"))
        assertEquals("Drink water next on Thursday at 09:00", nextAt("2026-03-12T09:00:00Z"))
        // the local day, not UTC's: 00:47 in Kolkata, the next at 00:53 the day after
        assertEquals("Drink water next tomorrow at 00:53", nextAt("2026-03-10T19:23:00Z", "Asia/Kolkata", utc("2026-03-09T19:17:00Z")))
    }

    /** #40 item 4: "Good morning" at 00:47. After midnight it is still night: the evening greeting until 05:00. */
    @Test fun theGreetingAfterMidnightIsStillEvening() {
        assertEquals("Good evening", HomeModel.greeting(0, ""))
        assertEquals("Good evening", HomeModel.greeting(4, ""))
        assertEquals("Good morning", HomeModel.greeting(5, ""))
        assertEquals("Good afternoon", HomeModel.greeting(12, ""))
        assertEquals("Good evening, Om", HomeModel.greeting(23, "Om"))
        val s = HomeModel.build(utc("2026-03-09T19:17:00Z"), AccountSettings(timezone = "Asia/Kolkata"), UsageRows(), emptyList(), emptyList(), emptyList(), null)
        assertEquals("Good evening", s.greeting)
    }

    /** #40 item 9: "8 min more than usual" on a fresh install. With no earlier day counted there is no usual. */
    @Test fun noEarlierDaysMeansNoComparisonWithUsual() {
        val today = UsageRows(hours = listOf(h("pixel", "yt", "2026-03-10T07:00:00Z", 8)))
        assertNull(HomeModel.build(now, AccountSettings(), today, emptyList(), emptyList(), emptyList(), null).vsUsual)
        val withHistory = UsageRows(hours = today.hours + h("pixel", "yt", "2026-03-09T07:00:00Z", 14))
        // PR #43 review: the usual is the average of the earlier days that have time, not always of 7
        assertEquals("6 min less than usual", HomeModel.build(now, AccountSettings(), withHistory, emptyList(), emptyList(), emptyList(), null).vsUsual)
        val twoDays = UsageRows(hours = withHistory.hours + h("pixel", "yt", "2026-03-04T07:00:00Z", 2))
        assertEquals("About the usual", HomeModel.build(now, AccountSettings(), twoDays, emptyList(), emptyList(), emptyList(), null).vsUsual)
    }

    /** #40 item 9: "1 pickups". */
    @Test fun onePickupIsSingular() {
        assertEquals("1 pickup", TimeText.pickups(1))
        assertEquals("0 pickups", TimeText.pickups(0))
        assertEquals("12 pickups", TimeText.pickups(12))
    }

    /** #40 item 9: "Sign in in OneLifeStack". */
    @Test fun theSignInLineSaysSignInToOneLifeStack() {
        assertEquals("Sign in to OneLifeStack on this phone, then come back here to turn sync on.", Everyday.SIGN_IN_IN_MAIN_APP)
    }

    private fun today(seconds: Long) = Today(java.time.LocalDate.parse("2026-03-10"), emptyList(), seconds, 3, 0, Tracking.OK, now)
    private val pixel = DeviceStatus("pixel", "Pixel", "android", DeviceState.HERE, now, now)

    /**
     * #40 items 4, 8 and 16: Home's "Screen time today" said "8m" (or "Nothing counted today yet") while "Today on this
     * phone" said 7 min (or 3 min). The synced hours lag this phone's own count (the app in front isn't in them yet), so
     * this phone's part of the total is its own count, in whole minutes as "Today on this phone" shows it.
     */
    @Test fun homeCountsThisPhoneAsTodayOnThisPhoneDoes() {
        val rows = UsageRows(hours = listOf(h("pixel", "yt", "2026-03-10T07:00:00Z", 8), h("lap", "ide", "2026-03-10T09:00:00Z", 30)))
        val lap = DeviceStatus("lap", "Laptop", "desktop", DeviceState.SYNCING, now, now)
        val s = HomeModel.build(now, AccountSettings(), rows, listOf(pixel, lap), emptyList(), emptyList(), null, self = "pixel", here = today(7 * 60 + 40))
        assertEquals(37.0, s.total, 0.0)
        assertEquals(listOf(DeviceShare("pixel", "Pixel", "android", 7.0), DeviceShare("lap", "Laptop", "desktop", 30.0)), s.split)
        assertFalse(s.noUsage)
    }

    @Test fun timeOnThisPhoneIsNeverNothingCountedOnHome() {
        val s = HomeModel.build(now, AccountSettings(), UsageRows(), emptyList(), emptyList(), emptyList(), null, self = "pixel", here = today(180))
        assertFalse(s.noUsage)
        assertEquals(3.0, s.total, 0.0)
        assertEquals(listOf(DeviceShare("pixel", "This phone", "android", 3.0)), s.split)
        // and nothing on this phone or anywhere: nothing counted
        assertTrue(HomeModel.build(now, AccountSettings(), UsageRows(), listOf(pixel), emptyList(), emptyList(), null, self = "pixel", here = today(20)).noUsage)
    }

    /** #40 item 2: three old emulators listed at 0m. A device with nothing counted today is left out. */
    @Test fun devicesWithNothingCountedTodayAreLeftOut() {
        val rows = UsageRows(hours = listOf(h("pixel", "yt", "2026-03-10T07:00:00Z", 60), h("emu1", "yt", "2026-03-08T07:00:00Z", 60)))
        val old = listOf("emu1", "emu2").map { DeviceStatus(it, "Google sdk_gphone64_x86_64", "android", DeviceState.SYNCING, now, now) }
        val s = HomeModel.build(now, AccountSettings(), rows, listOf(pixel) + old, emptyList(), emptyList(), null)
        assertEquals(listOf("pixel"), s.split.map { it.id })
    }

    /** #40 item 16: "longest stretch 7h 15m" over a 7h 14m total. A stretch spans short pauses; it is never shown longer than the total. */
    @Test fun theLongestStretchIsNeverLongerThanTheTotal() {
        val sessions = listOf(
            SessionRec("s1", "pixel", "yt", utc("2026-03-10T10:00:00Z"), utc("2026-03-10T10:30:00Z"), "h"),
            SessionRec("s2", "pixel", "yt", utc("2026-03-10T10:33:00Z"), utc("2026-03-10T11:00:00Z"), "h"),
        )
        val rows = UsageRows(hours = listOf(h("pixel", "yt", "2026-03-10T10:00:00Z", 57)), sessions = sessions)
        assertEquals(57.0, HomeModel.build(now, AccountSettings(), rows, listOf(pixel), emptyList(), emptyList(), null).longest, 0.0)
        assertEquals(57.0, TimeModel.build(now, tz, "2026-03-10", false, Filter(), rows, listOf(pixel)).longest, 0.0)
    }

    /** PR #43 review: the 90-minute rule comes before "tomorrow"; 91 minutes is in hours; a DST day counts real minutes. */
    @Test fun theNextReminderWithin90MinutesSaysMinutesEvenAcrossMidnight() {
        val late = utc("2026-03-10T23:50:00Z")
        assertEquals("Drink water next at 00:10, in 20 minutes", nextAt("2026-03-11T00:10:00Z", at0 = late))
        assertEquals("Drink water next at 15:31, in about 2 hours", nextAt("2026-03-10T15:31:00Z"))
        // London, 29 Mar 2026: 01:00 GMT jumps to 02:00 BST; 00:30 to 03:00 local is 90 real minutes
        assertEquals("Drink water next at 03:00, in 90 minutes", nextAt("2026-03-29T02:00:00Z", "Europe/London", utc("2026-03-29T00:30:00Z")))
    }

    /** PR #43 review, Important 3: this phone's count is for its own day; one from another day (yesterday's, read before midnight) is not added. */
    @Test fun thisPhonesCountFromAnotherDayIsNotAdded() {
        val rows = UsageRows(hours = listOf(h("pixel", "yt", "2026-03-10T07:00:00Z", 8)))
        val yesterday = today(3 * 3600).copy(day = java.time.LocalDate.parse("2026-03-09"))
        val s = HomeModel.build(now, AccountSettings(), rows, listOf(pixel), emptyList(), emptyList(), null, self = "pixel", here = yesterday)
        assertEquals(8.0, s.total, 0.0)
    }

    /** PR #43 review: Home's dots take the same colour per device as Screen time's, though 0m devices are left out. */
    @Test fun homeKeepsEveryDevicesColourPlace() {
        val rows = UsageRows(hours = listOf(h("lap", "ide", "2026-03-10T09:00:00Z", 30)))
        val lap = DeviceStatus("lap", "Laptop", "desktop", DeviceState.SYNCING, now, now)
        val s = HomeModel.build(now, AccountSettings(), rows, listOf(pixel, lap), emptyList(), emptyList(), null)
        assertEquals(listOf("lap"), s.split.map { it.id })
        assertEquals(listOf("pixel", "lap"), s.colorOrder)
    }
}
