package com.onelifestack.wellbeing.ui

import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * What every screen does, as pure Kotlin, so the JVM tests drive it with fakes and virtual time. [AppModel] only
 * builds it with the Android pieces. The main app's controller without the account: onboarding, Home and the tabs.
 */
class AppController(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val onboarding: Onboarding,
    private val screenTime: ScreenTime,
    /** Null: no tabs (tests of onboarding alone); the app always passes one. */
    tabsData: TabsData? = null,
    /**
     * Turns everyday sync on, once its privacy copy was shown and confirmed. Null in this version: sync comes with the
     * account (Task 3), so confirming leaves it off and says so.
     */
    private val turnOnSync: (suspend () -> Unit)? = null,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /** Set when this phone's history was reset (its Keystore key lost): told once, until the person dismisses it. */
    private val resetNotice: Notice? = null,
) {
    /** A one-time notice kept off the screens' own state (read off the main thread). */
    interface Notice {
        fun pending(): Boolean
        fun seen()
    }

    private val _historyReset = MutableStateFlow(false)

    /** "Your history on this phone was reset" shows above every screen while true. */
    val historyReset: StateFlow<Boolean> = _historyReset

    @Volatile private var noticeDismissed = false

    private fun readNotice() {
        val n = resetNotice ?: return
        if (noticeDismissed) return
        _historyReset.value = runCatching { n.pending() }.onFailure { log("notice not read", it) }.getOrDefault(false)
    }

    /** "OK" under the notice: it never shows again (until another reset). */
    fun dismissHistoryReset() {
        noticeDismissed = true
        _historyReset.value = false
        io { resetNotice?.seen() }
    }

    /** This phone's screen time, as Home needs it. */
    interface ScreenTime {
        /** This app's own Usage Access, asked of the system now (never a stored or another app's grant). */
        fun hasAccess(): Boolean

        /** Reads what's new (app open) and returns today; null if it couldn't be read. */
        suspend fun refresh(): Today?

        /** One reminder check (after a read). */
        suspend fun checkReminders() = Unit
    }

    /** What the activity opens for the person: system pages, only ever after the screen that explains them. */
    enum class Launch { USAGE_ACCESS_SETTINGS }

    private val _launches = MutableSharedFlow<Launch>(extraBufferCapacity = 1)
    val launches: SharedFlow<Launch> = _launches

    private val _screen = MutableStateFlow<Screen>(Screen.Loading)
    val screen: StateFlow<Screen> = _screen

    /** The tabs: Home's summary, Screen time, Reminders, Settings. */
    val tabs: TabsController? = tabsData?.let { d ->
        TabsController(d, show = { _screen.value = it }, current = { _screen.value }, io = { onError, block -> io(onError, block) }, log = log)
    }

    /** The onboarding step (read off the main thread at start); DONE: Home and the tabs. */
    @Volatile private var step: Onboarding.Step? = null

    @Volatile private var today: Today? = null
    @Volatile private var usageOff = false
    @Volatile private var readFailed = false
    @Volatile private var summary: HomeSummary? = null

    /** The starters picked here (null: none yet, so the defaults), kept so the step shows them again after Back. */
    @Volatile private var picks: Set<String>? = null

    private fun loadPicks() {
        picks = runCatching { onboarding.chosenStarters() }.onFailure { log("starters not read", it) }.getOrNull()
    }

    /** Where every route to Home goes: the onboarding step while it isn't done, else Home. */
    private fun home(): Screen {
        val s = step
        if (s != null && s != Onboarding.Step.DONE) return onboard(s)
        return Screen.Home(today, usageOff, readFailed, summary)
    }

    private fun onboard(s: Onboarding.Step, note: String? = null) = Screen.Onboard(
        s, note = note,
        canGoBack = s != Onboarding.Step.USAGE,
        picked = if (s == Onboarding.Step.STARTERS) picks else null,
    )

    /** Reads where onboarding is (the Keystore: off the main thread), then shows that step or Home. */
    fun start() {
        _screen.value = Screen.Loading
        io({ _screen.value = Screen.Home(readFailed = true) }) {
            var s = onboarding.step()
            // back on the Usage Access step after the process died in settings: this app's grant may be there now
            if (s == Onboarding.Step.USAGE && screenTime.hasAccess()) s = onboarding.usageDone()
            if (s == Onboarding.Step.STARTERS) loadPicks() // a restart on the starters step shows what was picked
            readNotice() // reading the store above is what finds a lost key
            step = s
            _screen.value = home()
            if (s == Onboarding.Step.DONE) refreshHome()
        }
    }

    /** Bumped by every [refreshHome]: only the latest one's answer (or failure) reaches Home. */
    private val homeReads = java.util.concurrent.atomic.AtomicLong()

    /**
     * Reads this phone's screen time (on app open and whenever Home is reached) and puts it on Home, then checks the
     * reminders. Access is asked of the system on every read: with it off, Home says so and offers it again, and
     * nothing counted since is shown as none.
     */
    private fun refreshHome() {
        val gen = homeReads.incrementAndGet()
        io({
            if (gen != homeReads.get()) return@io
            log("screen time: $it", null)
            readFailed = true
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }) {
            val access = screenTime.hasAccess()
            usageOff = !access
            if (_screen.value is Screen.Home) _screen.value = home()
            val t = try {
                screenTime.refresh()
            } finally {
                readNotice() // opening the database is what finds a file left without its key
            }
            if (gen != homeReads.get()) return@io // a newer read is out (or has answered): this one is stale
            readFailed = false
            if (t != null) today = if (access) t else t.takeIf { it.totalSeconds > 0 }?.copy(pickups = null)
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
            loadSummary()
            screenTime.checkReminders()
        }
    }

    private suspend fun loadSummary() {
        val t = tabs ?: return
        t.homeSummary()?.let { summary = it }
        (_screen.value as? Screen.Home)?.let { _screen.value = home() }
    }

    // ---- Usage Access ----

    /**
     * Opens this app's Usage Access page in system settings, only from a screen that has just said why: onboarding's
     * Usage Access step, or Home saying it is off. Anywhere else nothing opens.
     */
    fun openUsageAccess() {
        val s = _screen.value
        val explained = (s is Screen.Onboard && s.step == Onboarding.Step.USAGE && !s.busy) || (s is Screen.Home && s.usageOff)
        if (explained) _launches.tryEmit(Launch.USAGE_ACCESS_SETTINGS)
    }

    // ---- onboarding ----

    private fun onboardStep(next: Onboarding.Step) {
        step = next
        _screen.value = home()
        if (next == Onboarding.Step.DONE) refreshHome()
    }

    /**
     * Back from system settings (or "I turned it on"): on → next step; still off → say so, the person may skip.
     * [quiet]: the app merely came to the front (the person may not have gone to settings yet): no note.
     */
    fun usageCheck(quiet: Boolean = false) {
        io {
            if (screenTime.hasAccess()) {
                if (step == Onboarding.Step.USAGE) onboardStep(onboarding.usageDone())
            } else if (step == Onboarding.Step.USAGE && !quiet) {
                _screen.value = onboard(Onboarding.Step.USAGE, note = USAGE_NOT_ON)
            }
        }
    }

    /** Skips the current step. */
    fun skipStep() {
        val s = step ?: return
        io {
            onboardStep(
                when (s) {
                    Onboarding.Step.USAGE -> onboarding.usageDone()
                    Onboarding.Step.NOTIFICATIONS -> onboarding.notificationsDone()
                    Onboarding.Step.STARTERS -> onboarding.startersChosen(null)
                    Onboarding.Step.DONE -> return@io
                },
            )
        }
    }

    /** The system's notification question was answered, either way. */
    fun notificationsAnswered() {
        io { onboardStep(onboarding.notificationsDone()) }
    }

    fun startersChosen(on: Set<String>) {
        io {
            val next = onboarding.startersChosen(on)
            picks = on
            onboardStep(next)
        }
    }

    // ---- navigation ----

    fun back() {
        val current = _screen.value
        when (val b = Nav.back(current)) {
            Nav.Back.PreviousStep -> (current as? Screen.Onboard)?.let(::onboardBack)
            is Nav.Back.To -> when (val to = b.screen) {
                is Screen.Home -> {
                    _screen.value = home()
                    refreshHome()
                }
                // a tab reached by Back is read again
                is Screen.Time -> tabs?.goTime(to.date, to.week) ?: run { _screen.value = to }
                is Screen.Reminders -> tabs?.goReminders() ?: run { _screen.value = to }
                is Screen.Settings -> tabs?.goSettings() ?: run { _screen.value = to }
                else -> _screen.value = to
            }
            Nav.Back.Stay, Nav.Back.Exit -> Unit
        }
    }

    /** Back from an onboarding step: the step before, with the starters picked (read off the main thread). */
    private fun onboardBack(s: Screen.Onboard) {
        _screen.value = s.copy(busy = true) // one Back at a time
        io({ _screen.value = s.copy(note = it) }) {
            val prev = onboarding.back(s.step) ?: return@io
            if (prev == Onboarding.Step.STARTERS) loadPicks()
            step = prev
            // access may already be on (Back from the next step): say so; the person goes on with "I turned it on"
            val on = prev == Onboarding.Step.USAGE && screenTime.hasAccess()
            _screen.value = onboard(prev, note = if (on) USAGE_ON else null)
        }
    }

    /** The bottom bar: each tab opens fresh. */
    fun goTab(tab: Tab) {
        if (_screen.value.tab == null) return // only between the tabs (never out of onboarding)
        val t = tabs
        when (tab) {
            Tab.HOME -> {
                _screen.value = home()
                refreshHome()
            }
            Tab.TIME -> t?.goTime()
            Tab.REMINDERS -> t?.goReminders()
            Tab.SETTINGS -> t?.goSettings()
        }
    }

    // ---- Settings → Sync & data ----

    /**
     * The sync switch. Turning it on never turns sync on by itself: it first shows the privacy copy
     * ([Everyday.PRIVACY]) with a confirm ([syncConfirm]).
     */
    fun syncSwitch(on: Boolean) {
        val s = _screen.value as? Screen.Settings ?: return
        _screen.value = s.copy(syncAsk = on && s.view?.syncOn != true, note = null, error = null)
    }

    /** "Not now" under the privacy copy: sync stays as it was. */
    fun syncCancel() {
        val s = _screen.value as? Screen.Settings ?: return
        _screen.value = s.copy(syncAsk = false)
    }

    /** Confirmed under the privacy copy, and only there. In this version sync stays off ([turnOnSync] is null). */
    fun syncConfirm() {
        val s = _screen.value as? Screen.Settings ?: return
        if (!s.syncAsk) return // never without the privacy copy shown first
        val on = turnOnSync
        if (on == null) {
            _screen.value = s.copy(syncAsk = false, note = SYNC_NOT_YET)
            return
        }
        _screen.value = s.copy(busy = true)
        io({ _screen.value = s.copy(busy = false, error = it) }) {
            on()
            tabs?.goSettings()
        }
    }

    /** The app came to the front: read screen time, and notice Usage Access turned on in settings meanwhile. */
    fun onStart() {
        when (val s = _screen.value) {
            is Screen.Home -> refreshHome()
            is Screen.Onboard -> if (s.step == Onboarding.Step.USAGE && !s.busy) usageCheck(quiet = true)
            else -> Unit
        }
    }

    /** Runs [block] off the main thread; a failure becomes a message for [onError]. */
    private fun io(onError: (String) -> Unit = {}, block: suspend () -> Unit): Job = scope.launch(dispatcher) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // never crash the app over one step; say so and let the person retry
            log("step failed", e)
            onError("Something went wrong. Try again.")
        }
    }

    internal companion object {
        const val USAGE_NOT_ON = "Usage Access isn't on yet. Turn it on for My Digital Well Being, or skip this for now."
        const val USAGE_ON = "Usage Access is already on for My Digital Well Being. Tap \"I turned it on\" to go on."
        const val SYNC_NOT_YET = "Sync isn't available in this version yet, so it stays off. Your screen time and reminders stay on this phone."
    }
}
