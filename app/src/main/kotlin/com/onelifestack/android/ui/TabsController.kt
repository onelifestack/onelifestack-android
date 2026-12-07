package com.onelifestack.android.ui

import com.onelifestack.android.account.Secrets
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.contract.RecoveryCode
import com.onelifestack.android.insights.Filter
import com.onelifestack.android.insights.Insights
import com.onelifestack.android.insights.Ranges
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.reminders.QuietHours
import com.onelifestack.android.reminders.ReminderRunner
import com.onelifestack.android.sync.AccountSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/** What the tabs read and write on this phone (Room and the Keystore on a device; maps in the tests). */
interface TabsData {
    fun now(): Long
    fun phoneZone(): String
    fun selfId(): String?
    fun usage(from: Long, to: Long): UsageRows
    fun snapshot(): ReminderRunner.Snapshot
    /** Each reminder's next time from this phone's view. */
    fun upcoming(): Map<String, Long>
    /** Saves the fields of [after] that differ from [before] (what the screen started from); null: every field. */
    /** False (nothing written) when an edit reaches a reminder another device deleted meanwhile. */
    fun saveReminder(before: Reminder?, after: Reminder): Boolean
    fun deleteReminder(id: String)
    fun saveSettings(patch: Map<String, JsonValue>)
    fun syncOn(): Boolean
    fun setSyncOn(on: Boolean)
    fun appLock(): Boolean
    fun setAppLock(on: Boolean)
    fun deviceName(): String?
    fun setDeviceName(name: String)
    fun newId(): String
    val version: String

    /** Every reminder event kept here (the export; the screens read two days). */
    fun allEvents(): List<com.onelifestack.core.sync.EventRec>
}

/**
 * The signed-in tabs (spec 5.4, 5.7): Home's summary, Screen time, an app's week, Reminders and the editor,
 * Devices (rename, pause, unlink) and Settings. Pure over [TabsData] and [ServerApi]; [show] and [current] are the
 * app controller's screen, [io] its off-main-thread runner (errors become messages or a move to another screen).
 */
class TabsController(
    private val data: TabsData,
    private val api: ServerApi,
    private val secrets: Secrets,
    private val show: (Screen) -> Unit,
    private val current: () -> Screen,
    private val io: (onError: (String) -> Unit, block: suspend () -> Unit) -> Job,
    private val email: () -> String,
    /** This phone was unlinked here (by its own Unlink): the app wipes and goes to Welcome. */
    private val removedHere: suspend () -> Unit,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /** My Digital Well Being took the reminders over: no reminder is saved, deleted or switched here (review #4). */
    private val handedOver: () -> Boolean = { false },
) {
    /** Handed over: the write is refused and Reminders is left ([show] lands on Home). True when refused. */
    private fun refusedHandedOver(): Boolean {
        if (!handedOver()) return false
        show(Screen.Reminders(note = MOVED_TO_WELLBEING))
        return true
    }

    private fun token() = secrets.getString(Secrets.TOKEN) ?: throw ApiError(401, "unauthorized", "You're signed out.")

    /** The server's device list, or null when it can't be had (offline): the screens then use device_meta. */
    private suspend fun views(): List<DeviceView>? = try {
        api.listDevices(token())
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        if (e.status == 401) throw e
        log("devices not listed", e)
        null
    }

    // ---- Home ----

    /** Home's summary of every device's day; null when it can't be read (Home still shows this phone). */
    suspend fun homeSummary(): HomeSummary? = try {
        val now = data.now()
        val snap = data.snapshot()
        val tz = snap.settings.timezone
        val day = Ranges.dayRange(Ranges.dateIn(now, tz), tz)
        val rows = data.usage(day.start - 8 * Ranges.DAY, day.end)
        val devices = statuses(views(), rows.devices, data.selfId(), now)
        val next = data.upcoming().minByOrNull { it.value }?.toPair()
        HomeModel.build(now, snap.settings, rows, devices, snap.reminders, snap.events, next)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiError) {
        if (e.status == 401) throw e
        null
    } catch (e: Exception) {
        log("home summary not read", e)
        null
    }

    // ---- Screen time ----

    fun goTime(date: String? = null, week: Boolean = false, device: String? = null) {
        val s = Screen.Time(date, week, device, view = (current() as? Screen.Time)?.view?.takeIf { date == null })
        show(s)
        loadTime(s)
    }

    fun loadTime(s: Screen.Time) {
        io({ show(s.copy(error = it)) }) {
            val now = data.now()
            val tz = data.snapshot().settings.timezone
            val date = s.date ?: Ranges.dateIn(now, tz)
            val w = TimeModel.window(date, tz)
            val rows = data.usage(w.start, w.end)
            val devices = statuses(views(), rows.devices, data.selfId(), now)
            val view = TimeModel.build(now, tz, date, s.week, Filter(device = s.device), rows, devices)
            if (current().let { it is Screen.Time && it.date == s.date && it.week == s.week && it.device == s.device }) {
                show(s.copy(date = date, view = view, devices = devices, error = null))
            }
        }
    }

    /** One day or week earlier ([by] = -1) or later (+1); never past today. */
    fun timeShift(s: Screen.Time, by: Int) {
        io({ show(s.copy(error = it)) }) {
            val tz = data.snapshot().settings.timezone // the database: off the main thread
            val today = Ranges.dateIn(data.now(), tz)
            val next = Ranges.addDays(s.date ?: today, by * (if (s.week) 7 else 1))
            goTime(if (next > today) today else next, s.week, s.device)
        }
    }

    fun openApp(row: Insights.AppRow, s: Screen.Time) {
        val d = Screen.AppDetail(row.appId, row.name, s.date)
        show(d)
        io({ show(d.copy(error = it)) }) {
            val now = data.now()
            val tz = data.snapshot().settings.timezone
            val date = s.date ?: Ranges.dateIn(now, tz)
            val w = TimeModel.window(date, tz)
            val rows = data.usage(w.start, w.end)
            val devices = statuses(views(), rows.devices, data.selfId(), now)
            // every id with the row's name: the desktop's programs of one product, the phone's id and the PC's
            val ids = Insights.sameApp(row.appId, rows.appMap, rows.hours.map { it.appId } + rows.sessions.map { it.appId })
            val week = Insights.appWeek(rows.hourList, rows.sessions, ids, date, tz, devices, now)
            if ((current() as? Screen.AppDetail)?.appId == row.appId) show(d.copy(week = week))
        }
    }

    // ---- Reminders ----

    fun goReminders(note: String? = null) {
        show(Screen.Reminders(note = note))
        io({ show(Screen.Reminders(error = it)) }) {
            val snap = data.snapshot()
            val rows = RemindersModel.rows(snap.reminders, snap.events, data.upcoming(), data.now(), snap.settings.timezone)
            if (current() is Screen.Reminders) show(Screen.Reminders(rows, RemindersModel.addable(snap.reminders), note = note))
        }
    }

    /**
     * A sync round (the app's or the job's) changed records here: the Reminders list, if it is showing, reads again
     * (its note kept). The editor is never reloaded under the person's typing; its save sends only what they changed.
     */
    fun syncedChanges() {
        val s = current() as? Screen.Reminders ?: return
        if (s.rows == null) return // still loading: that read sees the new records
        io({ log("reminders not reloaded: $it", null) }) {
            val snap = data.snapshot()
            val rows = RemindersModel.rows(snap.reminders, snap.events, data.upcoming(), data.now(), snap.settings.timezone)
            (current() as? Screen.Reminders)?.let { show(it.copy(rows = rows, addable = RemindersModel.addable(snap.reminders))) }
        }
    }

    /**
     * Opens the editor for [r] (null: a new one; a starter not on the account, [new]: pre-filled, saved under its own
     * id with every field, so it is restored). An existing one keeps the form it opened with: Save sends only the
     * fields changed since.
     */
    fun edit(r: Reminder?, new: Boolean = false) {
        val form = r?.let(ReminderForm::of) ?: ReminderForm()
        val s = Screen.EditReminder(r?.id, form, syncOn = data.syncOn(), start = form.takeIf { r != null && !new })
        show(s)
        io({ log("devices for the editor: $it", null) }) {
            val list = views() ?: return@io
            val me = data.selfId()
            val devices = list.filter { it.live || it.current }.map { it.id to if (it.id == me || it.current) "This phone" else it.name }
            (current() as? Screen.EditReminder)?.let { if (it.id == s.id) show(it.copy(devices = devices)) }
        }
    }

    fun saveReminder(s: Screen.EditReminder, form: ReminderForm) {
        if (refusedHandedOver()) return
        val bad = form.validate()
        if (bad.isNotEmpty()) {
            show(s.copy(form = form, errors = bad, error = null))
            return
        }
        show(s.copy(form = form, errors = emptyMap(), busy = true))
        io({ show(s.copy(form = form, busy = false, error = "That didn't save. Try again.")) }) {
            if (refusedHandedOver()) return@io // handed over while the save waited
            val id = s.id ?: data.newId()
            // diffed against the saved values (not the normalised form), so hidden narrow hours are widened
            val saved = data.saveReminder(s.start?.saved(id), form.toReminder(id))
            goReminders(if (saved) "Saved." else DELETED_ELSEWHERE)
        }
    }

    fun deleteReminder(s: Screen.EditReminder) {
        val id = s.id ?: return
        if (refusedHandedOver()) return
        show(s.copy(busy = true))
        io({ show(s.copy(busy = false, error = "That didn't delete. Try again.")) }) {
            if (refusedHandedOver()) return@io
            data.deleteReminder(id)
            goReminders("Deleted.")
        }
    }

    /** The switch on a reminder's row: only `on` changes, whatever else synced in since the list was read. */
    fun setOn(r: Reminder, on: Boolean) {
        io({ show(Screen.Reminders(error = it)) }) {
            if (refusedHandedOver()) return@io
            val saved = data.saveReminder(r, r.copy(on = on))
            goReminders(if (saved) null else DELETED_ELSEWHERE)
        }
    }

    // ---- Devices ----

    /** The list and each device's status (here, syncing, behind, paused, missing). */
    fun loadDevices(note: String? = null) {
        io({ show(Screen.Devices(error = it, note = note)) }) {
            val list = api.listDevices(token())
            val meta = data.usage(0, 0).devices
            val st = statuses(list, meta, data.selfId(), data.now())
            (current() as? Screen.Devices)?.let { show(it.copy(list = list, statuses = st, busy = false, note = note ?: it.note)) }
        }
    }

    fun renameDevice(id: String, name: String) {
        val n = name.trim()
        val s = current() as? Screen.Devices ?: return
        if (n.isEmpty() || n.length > Onboarding.MAX_NAME) {
            show(s.copy(error = "A name is 1 to ${Onboarding.MAX_NAME} characters."))
            return
        }
        show(s.copy(busy = true, error = null))
        io({ show(s.copy(busy = false, error = it)) }) {
            api.renameDevice(token(), id, n)
            if (id == data.selfId()) data.setDeviceName(n)
            loadDevices("Renamed.")
        }
    }

    /** Pause or resume sync for [id]; for this phone the reminders and sync follow at once. */
    fun setSync(id: String, on: Boolean) {
        val s = current() as? Screen.Devices ?: return
        show(s.copy(busy = true, error = null))
        io({ show(s.copy(busy = false, error = it)) }) {
            api.setSync(token(), id, on)
            if (id == data.selfId()) data.setSyncOn(on)
            loadDevices(if (on) "Sync is on again." else "Sync is paused. Its data stays where it is.")
        }
    }

    /** Unlink [id]: its sign-in ends and its mailbox goes. This phone: then its own data is wiped too. */
    fun unlink(id: String) {
        val s = current() as? Screen.Devices ?: return
        show(s.copy(busy = true, error = null))
        io({ show(s.copy(busy = false, error = it)) }) {
            api.unlinkDevice(token(), id)
            if (id == data.selfId()) removedHere() else loadDevices("Unlinked. It will clear its data the next time it opens.")
        }
    }

    // ---- Settings ----

    fun goSettings(note: String? = null) {
        show(Screen.Settings(note = note))
        io({ show(Screen.Settings(error = it)) }) {
            val snap = data.snapshot()
            val st = snap.settings
            val view = SettingsView(
                email(), st.displayName, data.deviceName() ?: "", st.timezone, st.timezoneSet, data.phoneZone(), st.quietHours,
                data.appLock(), data.syncOn(), data.version,
            )
            if (current() is Screen.Settings) show(Screen.Settings(view, note))
        }
    }

    private fun saveSettings(patch: Map<String, JsonValue>, note: String) {
        val s = current() as? Screen.Settings ?: return
        show(s.copy(busy = true, error = null))
        io({ show(s.copy(busy = false, error = it)) }) {
            if (data.selfId() == null) throw IllegalStateException("no device id")
            data.saveSettings(patch)
            goSettings(note)
        }
    }

    fun saveDisplayName(name: String) =
        saveSettings(mapOf("displayName" to JsonString(name.trim().take(80))), "Saved. Your other devices get it with the next sync.")

    /** Both ends "HH:MM", or both empty for none. */
    fun saveQuietHours(from: String, to: String) {
        val f = from.trim()
        val t = to.trim()
        val s = current() as? Screen.Settings ?: return
        if ((f.isEmpty() != t.isEmpty()) || (f.isNotEmpty() && (!AccountSettings.isTime(f) || !AccountSettings.isTime(t)))) {
            show(s.copy(error = "Use times like 22:00 and 07:00, or leave both empty for none."))
            return
        }
        saveSettings(mapOf("quietHours" to AccountSettings.quietJson(QuietHours(f.ifEmpty { null }, t.ifEmpty { null }))), "Quiet hours saved.")
    }

    fun useThisZone() = saveSettings(mapOf("timezone" to JsonString(data.phoneZone())), "Reminders now follow this phone's time zone.")

    fun setAppLock(on: Boolean) {
        io({ show(Screen.Settings(error = it)) }) {
            data.setAppLock(on)
            goSettings(
                if (on) {
                    "OneLifeStack now asks for this phone's screen lock when you open it. While it's on, the app is hidden in recent apps and can't be screenshotted."
                } else {
                    "App lock is off."
                },
            )
        }
    }

    /** Settings → Export my data: the JSON text, built off the main thread, then handed to [write] (the file picker's). */
    fun export(write: suspend (String) -> String) {
        val s = current() as? Screen.Settings ?: return
        show(s.copy(busy = true, error = null))
        io({ show(s.copy(busy = false, error = it)) }) {
            val snap = data.snapshot()
            val text = DataExport.text(email(), data.now(), data.usage(Long.MIN_VALUE, Long.MAX_VALUE), snap.copy(events = data.allEvents()))
            val note = write(text)
            (current() as? Screen.Settings)?.let { show(it.copy(busy = false, note = note)) }
        }
    }

    /** After the phone's screen lock (or none set): the account's code from the root kept here. */
    fun showCode() {
        io({ show(Screen.Settings(error = it)) }) {
            val root = secrets.get(Secrets.ROOT) ?: throw IllegalStateException("no root")
            show(Screen.RecoveryCodeShown(RecoveryCode.rootToCode(root), email()))
        }
    }

    companion object {
        /**
         * When an edit reaches a reminder another device deleted (PR #21 review, minor 3, which quotes the web's words;
         * not compared with the web's source here). The full stop matches the list's other notes.
         */
        const val DELETED_ELSEWHERE = "This reminder was deleted on another device."

        /** Never seen in the app (the screen lands on Home, which says where reminders are now); for a bare controller. */
        const val MOVED_TO_WELLBEING = "Reminders are in My Digital Well Being now."
    }
}
