package com.onelifestack.android.ui

import com.onelifestack.android.insights.DeviceState
import com.onelifestack.android.insights.DeviceStatus
import com.onelifestack.android.insights.Filter
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.sync.AccountSettings
import com.onelifestack.android.sync.AppRec
import com.onelifestack.android.sync.DeviceRec
import com.onelifestack.android.sync.EventRec
import com.onelifestack.android.sync.UsageHourRec
import org.junit.Assert.assertEquals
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
        val st = statuses(null, meta, "me", now)
        assertEquals(listOf(DeviceState.HERE, DeviceState.SYNCING), st.map { it.status })
    }

    @Test fun withTheServersListAnUnlinkedDeviceIsLeftOutAndThisPhoneIsHere() {
        val views = listOf(
            DeviceView("me", "Phone", "android", "", "", current = true, live = true),
            DeviceView("old", "Old", "desktop", "", "", current = false, live = false),
            DeviceView("lap", "Laptop", "desktop", "", "", current = false, live = true, sync = false, lastSeenAt = "2026-03-10T13:00:00Z"),
        )
        val st = statuses(views, emptyList(), "me", now)
        assertEquals(listOf("me" to DeviceState.HERE, "lap" to DeviceState.PAUSED), st.map { it.id to it.status })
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
}
