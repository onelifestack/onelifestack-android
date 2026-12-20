package com.onelifestack.wellbeing.ui

import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.insights.Filter
import com.onelifestack.wellbeing.insights.Insights
import com.onelifestack.wellbeing.insights.Ranges
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.QuietHours
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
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
    /**
     * Saves the fields of [after] that differ from [before] (what the screen started from); null: every field. False
     * (nothing written) when an edit reaches a reminder that was deleted meanwhile.
     */
    fun saveReminder(before: Reminder?, after: Reminder): Boolean
    fun deleteReminder(id: String)
    fun saveSettings(patch: Map<String, JsonValue>)
    fun syncOn(): Boolean

    /** A notice about sync kept for Settings (a phone removed from the account), or null. */
    fun syncNotice(): String? = null

    /**
     * Whether Settings offers Family: a signed-in account (never signed out or not known), not a TV, and the server
     * says so. Asked off the main thread; any failure is "no".
     */
    suspend fun familyAvailable(): Boolean = false

    /** The phone's account (binding the main app's account service, or this app's own sign-in). Signed in by default. */
    suspend fun account(): AccountView = AccountView(signedIn = true, holder = false)
    fun newId(): String
    val version: String
}

/**
 * The tabs (the main app's, Task 2): Home's summary, Screen time, an app's week, Reminders and the editor, and
 * Settings. Pure over [TabsData]; [show] and [current] are the app controller's screen, [io] its off-main-thread
 * runner (errors become messages). No server here: device statuses come from `device_meta` only.
 */
class TabsController(
    private val data: TabsData,
    private val show: (Screen) -> Unit,
    private val current: () -> Screen,
    private val io: (onError: (String) -> Unit, block: suspend () -> Unit) -> Job,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    // ---- Home ----

    /**
     * Home's summary of the day; null when it can't be read (Home still shows this phone's own list). [here]: this
     * phone's own count today, which this phone's part of the total follows.
     */
    suspend fun homeSummary(here: com.onelifestack.wellbeing.usage.Today? = null): HomeSummary? = try {
        val now = data.now()
        val snap = data.snapshot()
        val tz = snap.settings.timezone
        val day = Ranges.dayRange(Ranges.dateIn(now, tz), tz)
        val rows = data.usage(day.start - 8 * Ranges.DAY, day.end)
        val self = data.selfId()
        val devices = statuses(rows.devices, self)
        val next = data.upcoming().minByOrNull { it.value }?.toPair()
        HomeModel.build(now, snap.settings, rows, devices, snap.reminders, snap.events, next, self, here)
    } catch (e: CancellationException) {
        throw e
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
            val devices = statuses(rows.devices, data.selfId())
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
            val devices = statuses(rows.devices, data.selfId())
            // every id with the row's name (web fix/st-small-three)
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
            val st = snap.settings // the zone the engine schedules in: the "Next at" times and the line under them
            val now = data.now()
            val upcoming = data.upcoming()
            val rows = RemindersModel.rows(snap.reminders, snap.events, upcoming, now, st.timezone)
            val next = RemindersModel.nextLine(snap.reminders, upcoming, now, st.timezone)
            val q = st.quietHours
            val quiet = if (q.from != null && q.to != null) "Quiet from ${q.from} to ${q.to}" else null
            if (current() is Screen.Reminders) {
                show(Screen.Reminders(rows, RemindersModel.addable(snap.reminders), note = note, timezone = st.timezone, timezoneSet = st.timezoneSet, next = next, quiet = quiet))
            }
        }
    }

    /**
     * Opens the editor for [r] (null: a new one; a starter not kept here, [new]: pre-filled, saved under its own id
     * with every field, so it is restored). An existing one keeps the form it opened with: Save writes only the fields
     * changed since.
     */
    fun edit(r: Reminder?, new: Boolean = false) {
        val form = r?.let(ReminderForm::of) ?: ReminderForm()
        show(Screen.EditReminder(r?.id, form, start = form.takeIf { r != null && !new }))
    }

    fun saveReminder(s: Screen.EditReminder, form: ReminderForm) {
        val bad = form.validate()
        if (bad.isNotEmpty()) {
            show(s.copy(form = form, errors = bad, error = null))
            return
        }
        show(s.copy(form = form, errors = emptyMap(), busy = true))
        io({ show(s.copy(form = form, busy = false, error = "That didn't save. Try again.")) }) {
            val id = s.id ?: data.newId()
            // diffed against the saved values (not the normalised form), so hidden narrow hours are widened
            val saved = data.saveReminder(s.start?.saved(id), form.toReminder(id))
            goReminders(if (saved) "Saved." else DELETED)
        }
    }

    fun deleteReminder(s: Screen.EditReminder) {
        val id = s.id ?: return
        show(s.copy(busy = true))
        io({ show(s.copy(busy = false, error = "That didn't delete. Try again.")) }) {
            data.deleteReminder(id)
            goReminders("Deleted.")
        }
    }

    /** The switch on a reminder's row: only `on` changes. */
    fun setOn(r: Reminder, on: Boolean) {
        io({ show(Screen.Reminders(error = it)) }) {
            val saved = data.saveReminder(r, r.copy(on = on))
            goReminders(if (saved) null else DELETED)
        }
    }

    // ---- Settings ----

    /** Which read of Settings is current: an answer for an older one (another account, an older screen) is dropped. */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    private var settingsJob: Job? = null

    fun goSettings(note: String? = null, syncAsk: Boolean = false, error: String? = null, localDelete: Boolean = false) {
        val g = generation.incrementAndGet()
        settingsJob?.cancel()
        show(Screen.Settings(note = note, syncAsk = syncAsk, error = error, localDelete = localDelete))
        settingsJob = io({ if (g == generation.get()) show(Screen.Settings(error = it)) }) {
            val st = data.snapshot().settings
            val acc = data.account()
            val view = SettingsView(
                st.timezone, st.timezoneSet, data.phoneZone(), st.quietHours, data.syncOn(), data.version,
                signedIn = acc.signedIn, holder = acc.holder, syncNote = data.syncNotice(),
            )
            if (g != generation.get() || current() !is Screen.Settings) return@io
            // shown at once; Family is filled in when the server answers (it may take a while, or never)
            show(Screen.Settings(view, note, error = error, syncAsk = syncAsk, localDelete = localDelete))
            askFamily(g, acc)
        }
    }

    /** Asks the server about Family for [acc] and shows the answer only if it is still that account's screen. */
    private suspend fun askFamily(g: Int, acc: AccountView) {
        if (acc.signedIn != true || Device.tv) return
        val family = try {
            data.familyAvailable()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        // the account may have changed while the call was out (the token used was the one then current)
        val again = data.account()
        if (g != generation.get()) return
        val s = current() as? Screen.Settings ?: return
        val v = s.view ?: return
        // another account now: this answer isn't about it, so nothing is offered until it is asked again
        val offer = family && again == acc
        if (v.family != offer) show(s.copy(view = v.copy(family = offer)))
    }

    /**
     * Settings already shown, read again for Family only (the person came back to the app): a sign-out or another
     * account hides the row, an answer that has come since shows it. One read at a time: the newest replaces any
     * still out. Nothing else on the screen is touched.
     */
    fun refreshFamily() {
        val s = current() as? Screen.Settings ?: return
        if (s.view == null) return
        val g = generation.incrementAndGet()
        settingsJob?.cancel()
        settingsJob = io({ }) {
            val acc = data.account()
            if (g != generation.get()) return@io
            val now = current() as? Screen.Settings ?: return@io
            val v = now.view ?: return@io
            if (acc.signedIn != true && v.family) show(now.copy(view = v.copy(family = false, signedIn = v.signedIn)))
            else askFamily(g, acc)
        }
    }

    /** No browser on the phone to open Family with: said on Settings. */
    fun familyNoBrowser() {
        val s = current() as? Screen.Settings ?: return
        show(s.copy(error = Family.NO_BROWSER))
    }

    /** No browser on the phone to open one of [Links] with: said on Settings, with the address. */
    fun linkNoBrowser(url: String) {
        val s = current() as? Screen.Settings ?: return
        show(s.copy(error = Links.noBrowser(url)))
    }

    private fun saveSettings(patch: Map<String, JsonValue>, note: String) {
        val s = current() as? Screen.Settings ?: return
        show(s.copy(busy = true, error = null))
        io({ show(s.copy(busy = false, error = it)) }) {
            data.saveSettings(patch)
            goSettings(note)
        }
    }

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

    fun useThisZone() = saveSettings(mapOf("timezone" to JsonString(data.phoneZone())), "Reminders now follow this ${Device.word}'s time zone.")

    companion object {
        /** When an edit reaches a reminder deleted meanwhile (the main app's words, without "on another device"). */
        const val DELETED = "This reminder was deleted."
    }
}
