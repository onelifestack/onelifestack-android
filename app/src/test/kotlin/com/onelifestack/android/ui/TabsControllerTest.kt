package com.onelifestack.android.ui

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.contract.JsonObject
import com.onelifestack.android.contract.JsonString
import com.onelifestack.android.contract.JsonValue
import com.onelifestack.android.contract.RecoveryCode
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.reminders.ReminderRunner
import com.onelifestack.android.sync.AccountSettings
import com.onelifestack.android.sync.UsageHourRec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The tabs over a fake phone and server: the editor, Devices (rename, pause, unlink), Settings, the code. */
@OptIn(ExperimentalCoroutinesApi::class)
class TabsControllerTest {
    private val now = Instant.parse("2026-03-10T14:00:00Z").toEpochMilli()

    private inner class Data : TabsData {
        val reminders = LinkedHashMap<String, Reminder>()
        val patches = ArrayList<Map<String, JsonValue>>()
        var sync = true
        var lock = false
        var name: String? = "Pixel"
        var hours = listOf(UsageHourRec("me", "yt", now - 3_600_000, 1800, "h"))
        override fun now() = now
        override fun phoneZone() = "Asia/Kolkata"
        override fun selfId() = "me"
        var apps = emptyList<com.onelifestack.android.sync.AppRec>()
        override fun usage(from: Long, to: Long) = UsageRows(hours = hours.filter { it.hourStart in from until to }, apps = apps)
        override fun snapshot() = ReminderRunner.Snapshot(reminders.values.toList(), emptyList(), AccountSettings())
        override fun upcoming() = emptyMap<String, Long>()
        /** Each save as (what the screen started from, what it saves). */
        val saves = ArrayList<Pair<Reminder?, Reminder>>()
        /** Ids another device deleted (merged here): an edit's save is refused, as `SyncedReminders.save`. */
        val deletedElsewhere = HashSet<String>()
        override fun saveReminder(before: Reminder?, after: Reminder): Boolean {
            if (before != null && after.id in deletedElsewhere) return false
            saves += before to after
            reminders[after.id] = after
            return true
        }
        override fun deleteReminder(id: String) { reminders.remove(id) }
        override fun saveSettings(patch: Map<String, JsonValue>) { patches += patch }
        override fun syncOn() = sync
        override fun setSyncOn(on: Boolean) { sync = on }
        override fun appLock() = lock
        override fun setAppLock(on: Boolean) { lock = on }
        override fun deviceName() = name
        override fun setDeviceName(name: String) { this.name = name }
        override fun newId() = "new-1"
        override val version = "0.1.0"
        override fun allEvents() = listOf(com.onelifestack.android.sync.EventRec("e", "r", "me", "s", "done", now - 30 * 86_400_000L))
    }

    private class Api : ServerApi by FakeServerApi() {
        val calls = ArrayList<String>()
        var list = listOf(
            DeviceView("me", "Pixel", "android", "", "", current = true, live = true),
            DeviceView("lap", "Laptop", "desktop", "", "", current = false, live = true, lastSeenAt = "2026-03-10T13:55:00Z"),
        )
        override suspend fun listDevices(token: String) = list
        override suspend fun renameDevice(token: String, id: String, name: String): DeviceView {
            calls += "rename:$id:$name"
            list = list.map { if (it.id == id) it.copy(name = name) else it }
            return list.first { it.id == id }
        }
        override suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView {
            calls += "sync:$id:$sync"
            return list.first { it.id == id }
        }
        override suspend fun unlinkDevice(token: String, id: String) {
            calls += "unlink:$id"
            list = list.filter { it.id != id }
        }
    }

    private val data = Data()
    private val api = Api()
    private val secrets = MemorySecrets().apply {
        putAll(mapOf(Secrets.TOKEN to "t".encodeToByteArray(), Secrets.ROOT to ByteArray(16) { it.toByte() }))
    }
    private var screen: Screen = Screen.Home("a@b.c")
    private var removed = 0

    private fun tabs(scope: CoroutineScope) = TabsController(
        data, api, secrets, show = { screen = it }, current = { screen },
        io = { onError, block -> scope.launch { try { block() } catch (e: Exception) { onError(e.message ?: "failed") } } },
        email = { "a@b.c" }, removedHere = { removed++ },
    )

    @Test fun theEditorRefusesAFormWithProblemsAndSavesAGoodOneUnderANewId() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        t.edit(null)
        val s = screen as Screen.EditReminder
        assertEquals(listOf("me" to "This phone", "lap" to "Laptop"), s.devices)
        t.saveReminder(s, ReminderForm(title = ""))
        assertEquals("Give it a title", (screen as Screen.EditReminder).errors["title"])
        assertTrue(data.reminders.isEmpty())
        t.saveReminder(s, ReminderForm(title = "Stretch", screen = true))
        assertEquals(Reminder.Trigger.Screen(50, 5), data.reminders["new-1"]!!.trigger)
        val list = screen as Screen.Reminders
        assertEquals("Saved.", list.note)
        assertEquals(listOf("Stretch"), list.rows!!.map { it.reminder.title })
        assertEquals(4, list.addable.size) // every starter can still be added
    }

    @Test fun aStarterEditedIsSavedUnderItsOwnIdAndDeleteRemovesIt() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        val walk = Starters.ALL.first { it.id == "starter-walk" }
        t.edit(walk, new = true)
        t.saveReminder(screen as Screen.EditReminder, ReminderForm.of(walk).copy(at = listOf("16:00")))
        assertEquals(listOf("16:00"), (data.reminders["starter-walk"]!!.trigger as Reminder.Trigger.Clock).at)
        t.edit(data.reminders["starter-walk"])
        t.deleteReminder(screen as Screen.EditReminder)
        assertTrue(data.reminders.isEmpty())
        assertEquals("Deleted.", (screen as Screen.Reminders).note)
    }

    @Test fun devicesRenamePauseAndUnlink() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        screen = Screen.Devices()
        t.loadDevices()
        assertEquals(2, (screen as Screen.Devices).statuses.size)
        t.renameDevice("me", "  Om's phone ")
        assertEquals("rename:me:Om's phone", api.calls.last())
        assertEquals("Om's phone", data.name)
        t.renameDevice("me", "   ")
        assertEquals("A name is 1 to 80 characters.", (screen as Screen.Devices).error)
        t.setSync("me", false)
        assertEquals("sync:me:false", api.calls.last())
        assertEquals(false, data.sync) // this phone's reminders stop counting peers at once
        t.unlink("lap")
        assertEquals("unlink:lap", api.calls.last())
        assertEquals(0, removed)
        assertEquals(listOf("me"), (screen as Screen.Devices).list!!.map { it.id })
        t.unlink("me")
        assertEquals(1, removed) // this phone: wiped by the app controller
    }

    @Test fun quietHoursNeedBothTimesOrNeither() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        t.goSettings()
        t.saveQuietHours("22:00", "")
        assertEquals("Use times like 22:00 and 07:00, or leave both empty for none.", (screen as Screen.Settings).error)
        assertTrue(data.patches.isEmpty())
        t.saveQuietHours("22:00", "07:00")
        assertEquals(JsonObject.of("from" to JsonString("22:00"), "to" to JsonString("07:00")), data.patches.last()["quietHours"])
        t.saveQuietHours("", "")
        assertEquals(JsonObject.of(), data.patches.last()["quietHours"])
        t.useThisZone()
        assertEquals(JsonString("Asia/Kolkata"), data.patches.last()["timezone"])
        assertEquals("Reminders now follow this phone's time zone.", (screen as Screen.Settings).note)
    }

    @Test fun settingsShowsTheAccountAndTheCodeComesFromTheRootKeptHere() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        t.goSettings()
        val v = (screen as Screen.Settings).view!!
        assertEquals("a@b.c", v.email)
        assertEquals("UTC", v.timezone)
        assertEquals("Asia/Kolkata", v.phoneZone)
        assertEquals(false, v.timezoneSet)
        t.setAppLock(true)
        assertTrue(data.lock)
        // FLAG_SECURE comes with it: say so (review of the PR #19 fixes, minor 5)
        assertEquals(
            "OneLifeStack now asks for this phone's screen lock when you open it. While it's on, the app is hidden in recent apps and can't be screenshotted.",
            (screen as Screen.Settings).note,
        )
        t.showCode()
        val c = screen as Screen.RecoveryCodeShown
        assertEquals(RecoveryCode.rootToCode(ByteArray(16) { it.toByte() }), c.code)
        assertTrue(c.secret)
    }

    @Test fun screenTimeOpensOnTodayAndAnAppOnItsWeek() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        t.goTime()
        val s = screen as Screen.Time
        assertEquals("2026-03-10", s.date)
        assertEquals(30.0, s.view!!.total, 0.0)
        t.openApp(s.view!!.apps.first(), s)
        val d = screen as Screen.AppDetail
        assertEquals("yt", d.appId)
        assertEquals(30.0, d.week!!.total, 0.0)
    }

    /** One row per app name (web fix/st-small-three): the phone's id and the PC's are one app, row and page. */
    @Test fun oneAppOnThePhoneAndThePcIsOneRowAndOnePage() = runTest(UnconfinedTestDispatcher()) {
        data.apps = listOf(
            com.onelifestack.android.sync.AppRec("com.onelifestack.app", "OneLifeStack", "Work", "h"),
            com.onelifestack.android.sync.AppRec("ols.exe", "OneLifeStack", "Work", "h"),
        )
        data.hours = listOf(
            UsageHourRec("me", "com.onelifestack.app", now - 3_600_000, 600, "h"),
            UsageHourRec("lap", "ols.exe", now - 7_200_000, 1200, "h"),
        )
        val t = tabs(backgroundScope)
        t.goTime()
        val s = screen as Screen.Time
        val rows = s.view!!.apps
        assertEquals(listOf("ols.exe"), rows.map { it.appId })
        assertEquals(listOf("lap", "me"), rows[0].devices)
        t.openApp(rows[0], s)
        val d = screen as Screen.AppDetail
        assertEquals(30.0, d.week!!.total, 0.0)
        assertEquals(setOf("lap", "me"), d.week!!.bars.flatMap { b -> b.segments.map { it.deviceId } }.toSet())
    }

    @Test fun exportWritesEveryRowAndNoSecrets() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        t.goSettings()
        var written = ""
        t.export { written = it; RecoverySave.WRITTEN }
        val o = org.json.JSONObject(written)
        assertEquals("a@b.c", o.getString("account"))
        assertEquals(1800, o.getJSONArray("usageHours").getJSONObject(0).getInt("seconds"))
        assertEquals(1, o.getJSONArray("reminderEvents").length()) // all of them, not two days
        assertTrue(!written.contains("\"t\"") && !written.contains("root") && !written.contains("token"))
        assertEquals(RecoverySave.WRITTEN, (screen as Screen.Settings).note)
    }

    @Test fun homeSummaryReadsEveryDevicesDay() = runTest(UnconfinedTestDispatcher()) {
        val s = tabs(backgroundScope).homeSummary()!!
        assertEquals(30.0, s.total, 0.0)
        assertEquals(listOf("Pixel", "Laptop"), s.split.map { it.name })
    }

    // ---- PR #19 review, minor 9: the list follows a sync round that changed reminders ----

    @Test fun theRemindersListReloadsAfterASyncRoundChangedThings() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        val water = Starters.ALL.first { it.id == "starter-water" }
        data.reminders[water.id] = water
        t.goReminders("Saved.")
        data.reminders[water.id] = water.copy(title = "Water, from the web") // a sync round merged an edit
        t.syncedChanges()
        val s = screen as Screen.Reminders
        assertEquals(listOf("Water, from the web"), s.rows!!.map { it.reminder.title })
        assertEquals("Saved.", s.note) // the note stays

        screen = Screen.Settings()
        data.reminders[water.id] = water.copy(title = "Again")
        t.syncedChanges()
        assertTrue(screen is Screen.Settings) // another screen is left alone

        val editing = Screen.EditReminder(water.id, ReminderForm.of(water))
        screen = editing
        t.syncedChanges()
        assertEquals(editing, screen) // never under the person's typing
    }

    // ---- PR #19 review, important 2: a save is diffed against what the screen started from ----

    @Test fun theSwitchSavesFromTheRowItFlippedAndTheEditorFromTheFormItOpened() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        val water = Starters.ALL.first { it.id == "starter-water" }
        data.reminders[water.id] = water
        t.goReminders()
        val row = (screen as Screen.Reminders).rows!!.single().reminder
        data.reminders[water.id] = water.copy(title = "Water, from the web") // a sync round lands meanwhile
        t.setOn(row, false)
        assertEquals(row to row.copy(on = false), data.saves.last())

        t.edit(row)
        val s = screen as Screen.EditReminder
        assertEquals(ReminderForm.of(row), s.start)
        t.saveReminder(s, s.form.copy(message = "A glass now"))
        val (before, after) = data.saves.last()
        assertEquals(ReminderForm.of(row).toReminder(water.id), before)
        assertEquals("A glass now", after.message)

        t.edit(null)
        t.saveReminder(screen as Screen.EditReminder, ReminderForm(title = "Stretch"))
        assertEquals(null, data.saves.last().first) // a new one: every field
    }

    /** app#775 mirror: an old set-times reminder with narrow hours, opened and saved, sends exactly from/until. */
    @Test fun savingAnOldSetTimesReminderWidensItsHours() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        val old = Reminder("r1", "Pill", "", "💊", Reminder.Trigger.Clock(null, listOf("21:50")), List(7) { true }, "09:00", "18:00", null, true, true)
        data.reminders[old.id] = old
        t.edit(old)
        val s = screen as Screen.EditReminder
        t.saveReminder(s, s.form)
        val (before, after) = data.saves.last()
        assertEquals(old, before)
        assertEquals(setOf("from", "until"), com.onelifestack.android.sync.SyncedReminders.changedFields(before, after).keys)
        assertEquals("00:00" to "00:00", after.from to after.until)
    }

    /** Review minor 1: every 60 min with 10:00–17:00 switched to set times in one edit sends trigger, from and until. */
    @Test fun switchingToSetTimesSendsTheTriggerAndAllDayHours() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        val old = Reminder("r2", "Water", "", "💧", Reminder.Trigger.Clock(60, emptyList()), List(7) { true }, "10:00", "17:00", null, true, true)
        data.reminders[old.id] = old
        t.edit(old)
        val s = screen as Screen.EditReminder
        t.saveReminder(s, s.form.copy(every = null, at = listOf("21:50")))
        val (before, after) = data.saves.last()
        assertEquals(setOf("trigger", "from", "until"), com.onelifestack.android.sync.SyncedReminders.changedFields(before, after).keys)
    }

    /** PR #21 review, minor 3: as the web, the editor says the reminder went instead of "Saved.". */
    @Test fun savingAReminderAnotherDeviceDeletedSaysSo() = runTest(UnconfinedTestDispatcher()) {
        val t = tabs(backgroundScope)
        val water = Starters.ALL.first { it.id == "starter-water" }
        data.reminders[water.id] = water
        t.edit(water)
        val s = screen as Screen.EditReminder
        data.reminders.remove(water.id) // a sync round lands meanwhile with another device's delete
        data.deletedElsewhere += water.id
        t.saveReminder(s, s.form.copy(message = "A glass now"))
        assertEquals("This reminder was deleted on another device.", (screen as Screen.Reminders).note)
        assertTrue(data.saves.isEmpty())
    }
}
