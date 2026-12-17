package com.onelifestack.wellbeing.ui

import com.onelifestack.wellbeing.handover.HandoverOffer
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
 * builds it with the Android pieces: onboarding, Home, the tabs, and Settings' Sign in and sync switch.
 */
class AppController(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val onboarding: Onboarding,
    private val screenTime: ScreenTime,
    /** Null: no tabs (tests of onboarding alone); the app always passes one. */
    tabsData: TabsData? = null,
    /**
     * Turns everyday sync on, once its privacy copy was shown and confirmed ([com.onelifestack.wellbeing.sync.EverydayRunner.turnOn]:
     * a failure leaves it off). Null (tests of the copy alone): confirming leaves it off and says so.
     */
    private val turnOnSync: (suspend () -> Unit)? = null,
    /** Turns everyday sync off (the switch, while on). */
    private val turnOffSync: (suspend () -> Unit)? = null,
    /** Signing in from Settings; null: no Sign in (tests of the rest). */
    private val account: Account? = null,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /**
     * False in a build with no accounts host (the phone-only beta APK): Sign in says so plainly instead of failing
     * with "Something went wrong".
     */
    val signInAvailable: Boolean = true,
    /** Set when this phone's history was reset (its Keystore key lost): told once, until the person dismisses it. */
    private val resetNotice: Notice? = null,
    /**
     * Settings' "Delete everything", once confirmed: the account's everyday data on the server, then here
     * ([com.onelifestack.wellbeing.sync.EverydayRunner.deleteEverything]). Null: no such button (tests of the rest).
     */
    private val deleteEverything: (suspend () -> Unit)? = null,
    /**
     * Set when this phone was unlinked from the account elsewhere and its everyday data erased
     * ([com.onelifestack.wellbeing.sync.UnlinkedNotice]): told above every screen until the person dismisses it.
     */
    private val unlinkedNotice: Notice? = null,
    /**
     * Signed out, Settings' "Delete all screen-time data on this phone", once confirmed: this phone's copy only
     * ([com.onelifestack.wellbeing.sync.EverydayRunner.deleteLocal]). Null: no such button (tests of the rest).
     */
    private val deleteLocal: (suspend () -> Unit)? = null,
    /**
     * The app came to the front: with sync on, one round soon, throttled
     * ([com.onelifestack.wellbeing.sync.ForegroundRound], device pass finding 7). Off the main thread.
     */
    private val cameToFront: (suspend () -> Unit)? = null,
) {
    /**
     * Signing in to the phone's OneLifeStack account. With the main app installed it holds the phone's sign-in, so it
     * opens; without it this app signs in itself in the browser (spec 8).
     */
    interface Account {
        /**
         * Starts a sign-in: the browser's `Intent` for this app's own sign-in (its redirect switched on meanwhile), or
         * null when the main app holds the phone's sign-in (it opens instead). Off the main thread.
         */
        suspend fun startSignIn(): Any?

        /** The browser's redirect (its URI as text): true when signed in, false when the person declined. Throws otherwise. */
        suspend fun finishSignIn(redirect: String): Boolean

        /** The browser couldn't open: the sign-in request and this app's redirect go. */
        suspend fun cancelSignIn()
    }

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
        readUnlinked()
        val n = resetNotice ?: return
        if (noticeDismissed) return
        _historyReset.value = runCatching { n.pending() }.onFailure { log("notice not read", it) }.getOrDefault(false)
    }

    private val _unlinked = MutableStateFlow(false)

    /** "This phone was unlinked … erased here" shows above every screen while true. */
    val unlinked: StateFlow<Boolean> = _unlinked

    /** An OK being stored: a read meanwhile mustn't show the notice again. */
    @Volatile private var unlinkedDismissing = false

    private fun readUnlinked() {
        val n = unlinkedNotice ?: return
        if (unlinkedDismissing) return
        _unlinked.value = runCatching { n.pending() }.onFailure { log("notice not read", it) }.getOrDefault(false)
    }

    /** "OK" under the unlinked notice: gone for good (until another unlink). */
    fun dismissUnlinked() {
        unlinkedDismissing = true
        _unlinked.value = false
        io {
            try {
                unlinkedNotice?.seen()
            } finally {
                unlinkedDismissing = false
            }
        }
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

        /** Home's handover card (p2b Task 4, review #2); null: none. May ask the main app (at most 3 s). */
        suspend fun handoverOffer(): HandoverOffer? = null

        /** The person's yes on the card: kept, and the import starts in the background (never on Home's read). */
        suspend fun agreeHandover(mainSyncOn: Boolean) = Unit

        /**
         * Whether the phone's account is signed in for this app (the main app's sign-in, or this app's own). Signed out
         * (after an unlink, say) the handover card offers Sign in rather than a turn-on that would only be refused.
         */
        suspend fun signedIn(): Boolean = true

        /** [listener] runs (off the main thread) when a background import ends; the latest listener replaces the last. */
        fun onImportDone(listener: () -> Unit) = Unit

        /** Stops [listener] (only if it is still the one listening: a newer screen's stays). */
        fun clearImportDone(listener: () -> Unit) = Unit
    }

    /**
     * What the activity opens for the person: system pages, only ever after the screen that explains them, and the
     * main app (Sign in there, from Settings).
     */
    enum class Launch { USAGE_ACCESS_SETTINGS, MAIN_APP }

    private val _launches = MutableSharedFlow<Launch>(extraBufferCapacity = 1)
    val launches: SharedFlow<Launch> = _launches

    private val _browserLaunch = MutableSharedFlow<Any>(extraBufferCapacity = 1)

    /** This app's own sign-in page for the activity to open (an `Intent`; [Account.startSignIn]). */
    val browserLaunch: SharedFlow<Any> = _browserLaunch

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
        return Screen.Home(today, usageOff, readFailed, summary, offer, offerSync, offerBusy, offerNote, offerSignedOut)
    }

    // ---- the handover card (p2b Task 4, review #2) ----

    @Volatile private var offer: HandoverOffer? = null
    @Volatile private var offerSync = true
    @Volatile private var offerBusy = false
    @Volatile private var offerNote: String? = null

    /** Read with the card: signed out, its sync offer is Sign in (device pass finding 5). */
    @Volatile private var offerSignedOut = false

    /** The card offers sync here: after the import with sync off, or ahead of it. */
    private fun offersSync(o: HandoverOffer?) = o == HandoverOffer.SyncGap || (o is HandoverOffer.Pending && o.syncOffAhead)

    /** Bumped by every read or change of the card: an older read that answers later is dropped. */
    private val offerReads = java.util.concurrent.atomic.AtomicLong()

    /** Device pass finding 4: Home showed "Bringing your screen time over" until a tab change; now it reads again. */
    private val importDone: () -> Unit = { (_screen.value as? Screen.Home)?.let { refreshHome() } }

    init {
        screenTime.onImportDone(importDone)
    }

    /** The view model is gone (review of #36, 4): the service no longer holds this controller. */
    fun close() = screenTime.clearImportDone(importDone)

    /** Reads the card again (its own read: the main app may take up to 3 s, Home's numbers never wait for it). */
    private fun loadOffer() {
        val gen = offerReads.incrementAndGet()
        io({ log("handover card: $it", null) }) {
            val o = screenTime.handoverOffer()
            // an account read that fails keeps "Turn sync on" (its own failure is said there)
            val out = offersSync(o) && !runCatching { screenTime.signedIn() }.onFailure { e ->
                if (e is CancellationException) throw e
                log("account not read for the card", e)
            }.getOrDefault(true)
            // a yes (or sync turned on) since this read began: its answer is from before, and would bring the card back
            if (gen != offerReads.get() || offerBusy) return@io
            offerSignedOut = out
            if (o != offer) {
                offer = o
                offerSync = (o as? HandoverOffer.Ask)?.syncDefault ?: true
            }
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }
    }

    /** The card's sync switch (shown, on by default, when the main app syncs and this app doesn't). */
    fun handoverSyncSwitch(on: Boolean) {
        if (offerBusy) return
        offerSync = on
        (_screen.value as? Screen.Home)?.let { _screen.value = home() }
    }

    /**
     * "Bring them over": sync turns on here first when the switch is on (the privacy copy is on the card; a failure
     * counts as declined and is said), then the yes is kept and the import runs in the background.
     */
    fun handoverYes() {
        val ask = offer as? HandoverOffer.Ask ?: return
        if (offerBusy) return
        offerBusy = true
        offerReads.incrementAndGet()
        offerNote = null
        (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        io({
            offerBusy = false
            offerNote = it
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }) {
            if (ask.askSync && offerSync) offerNote = turnOnFromCard()
            screenTime.agreeHandover(ask.mainSyncOn)
            offerReads.incrementAndGet()
            offer = screenTime.handoverOffer()
            offerBusy = false
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }
    }

    /** "Turn sync on" under the sync gap, or while waiting with sync off here (the privacy copy above it). */
    fun handoverTurnOnSync() {
        val o = offer
        if (offerBusy || offerSignedOut || !offersSync(o)) return
        offerBusy = true
        offerReads.incrementAndGet()
        offerNote = null
        (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        io({
            offerBusy = false
            offerNote = it
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }) {
            offerNote = turnOnFromCard()
            offerReads.incrementAndGet()
            offer = screenTime.handoverOffer()
            offerBusy = false
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }
    }

    /**
     * "Sign in" on the card while signed out (device pass finding 5): as Settings' Sign in (the main app opens when it
     * holds the phone's sign-in, else this app's browser sign-in); the redirect then lands on Settings.
     */
    fun handoverSignIn() {
        val a = account ?: return
        if (offerBusy || !offerSignedOut || exchanging.get()) return
        if (!signInAvailable) {
            offerNote = SIGN_IN_NOT_IN_BUILD
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
            return
        }
        offerNote = null
        io({
            offerNote = it
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }) {
            val intent = a.startSignIn()
            if (intent == null) _launches.emit(Launch.MAIN_APP) else _browserLaunch.emit(intent)
        }
    }

    /**
     * Sync on from the card: null when on, else what to say (it stays off). Answered 401 `device_unlinked`: the sign-in
     * is over (this app marked itself signed out), so the card turns to its Sign in offer, never "check your connection".
     */
    private suspend fun turnOnFromCard(): String? {
        val on = turnOnSync ?: return SYNC_NOT_YET
        return try {
            on()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: com.onelifestack.core.net.ApiError) {
            log("sync not turned on from the handover card: $e", null)
            if (isUnlinked(e)) {
                offerSignedOut = true
                null // the card's Sign in copy says it (HANDOVER_SIGN_IN); an erase has its own notice too
            } else {
                SYNC_FAILED
            }
        } catch (e: Exception) {
            log("sync not turned on from the handover card", e)
            SYNC_FAILED
        }
    }

    private fun onboard(s: Onboarding.Step, note: String? = null) = Screen.Onboard(
        s, note = note,
        canGoBack = s != Onboarding.Step.USAGE,
        picked = if (s == Onboarding.Step.STARTERS) picks else null,
    )

    /** Reads where onboarding is (the Keystore: off the main thread), then shows that step or Home. */
    fun start() {
        _screen.value = Screen.Loading
        io({
            _screen.value = Screen.Home(readFailed = true)
            started.complete(Unit)
        }) {
            var s = onboarding.step()
            // back on the Usage Access step after the process died in settings: this app's grant may be there now
            if (s == Onboarding.Step.USAGE && screenTime.hasAccess()) s = onboarding.usageDone()
            if (s == Onboarding.Step.STARTERS) loadPicks() // a restart on the starters step shows what was picked
            readNotice() // reading the store above is what finds a lost key
            step = s
            _screen.value = home()
            started.complete(Unit)
            if (s == Onboarding.Step.DONE) {
                // an install that ended onboarding before #16's fix: its reminders follow this phone's zone (#20)
                runCatching { onboarding.zoneIfDone() }.onFailure { log("zone not set", it) }
                refreshHome()
            }
        }
    }

    /**
     * The start's first screen is shown: a sign-in redirect that opened the app cold waits for it, so its result
     * (Settings with "You're signed in") isn't replaced by Home.
     */
    private val started = kotlinx.coroutines.CompletableDeferred<Unit>()

    /** Bumped by every [refreshHome]: only the latest one's answer (or failure) reaches Home. */
    private val homeReads = java.util.concurrent.atomic.AtomicLong()

    /**
     * Reads this phone's screen time (on app open and whenever Home is reached) and puts it on Home, then checks the
     * reminders. Access is asked of the system on every read: with it off, Home says so and offers it again, and
     * nothing counted since is shown as none.
     */
    private fun refreshHome() {
        loadOffer()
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
        t.homeSummary(today)?.let { summary = it }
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
     * The sync switch, signed in only. Turning it on never turns sync on by itself: it first shows the privacy copy
     * ([Everyday.PRIVACY]) with a confirm ([syncConfirm]). Turning it off while on turns sync off at once.
     */
    fun syncSwitch(on: Boolean) {
        val s = _screen.value as? Screen.Settings ?: return
        val v = s.view ?: return
        if (v.signedIn != true || s.busy) return
        if (!on && v.syncOn) {
            val off = turnOffSync ?: return
            _screen.value = s.copy(busy = true, note = null, error = null)
            io({ tabs?.goSettings(error = it) }) {
                off()
                tabs?.goSettings()
            }
            return
        }
        _screen.value = s.copy(syncAsk = on && !v.syncOn, deleteAsk = false, note = null, error = null)
    }

    // ---- Settings → Sync & data: Delete everything ----

    /**
     * "Delete everything" (signed in, sync on or off), or signed out "Delete all screen-time data on this phone": what
     * it deletes shows first, with its confirm.
     */
    fun deleteAsk() {
        val s = _screen.value as? Screen.Settings ?: return
        if (s.view == null) return
        if (s.busy || (if (s.deletesLocally) deleteLocal else deleteEverything) == null) return
        _screen.value = s.copy(deleteAsk = true, syncAsk = false, note = null, error = null)
    }

    /** "Keep it": nothing is deleted. */
    fun deleteCancel() {
        val s = _screen.value as? Screen.Settings ?: return
        _screen.value = s.copy(deleteAsk = false)
    }

    /**
     * Confirmed under [Everyday.DELETE_ASK], and only there: the server first, then this phone's everyday data and
     * outbox; Settings, read again, says it is done ([Everyday.DELETED]) or that nothing was deleted.
     */
    fun deleteConfirm() {
        val s = _screen.value as? Screen.Settings ?: return
        if (!s.deleteAsk || s.busy) return
        if (s.deletesLocally) {
            val local = deleteLocal ?: return
            _screen.value = s.copy(busy = true)
            // no call is made: only this phone's database can fail
            io({ tabs?.goSettings(error = Everyday.DELETE_LOCAL_FAILED, localDelete = s.localDelete) }) {
                local()
                tabs?.goSettings(note = Everyday.DELETED_LOCAL)
            }
            return
        }
        val del = deleteEverything ?: return
        _screen.value = s.copy(busy = true)
        io({ tabs?.goSettings(error = Everyday.DELETE_FAILED) }) {
            // a notice still showing from an earlier erase isn't this delete's
            val noticeBefore = unlinkedPending()
            try {
                del()
            } catch (e: com.onelifestack.core.net.ApiError) {
                log("delete everything: $e", null)
                if (isUnlinked(e)) {
                    // erased now: the notice says it all; nothing erased (never synced): say so, offer the phone's delete
                    if (!noticeBefore && unlinkedPending()) tabs?.goSettings()
                    else tabs?.goSettings(error = Everyday.DELETE_UNLINKED, localDelete = true)
                    return@io
                }
                tabs?.goSettings(error = if (e.status == 401) Everyday.DELETE_SIGNED_OUT else Everyday.DELETE_FAILED)
                return@io
            }
            tabs?.goSettings(note = Everyday.DELETED)
        }
    }

    private fun unlinkedPending() = runCatching { unlinkedNotice?.pending() == true }.getOrDefault(false)

    /** "Not now" under the privacy copy: sync stays as it was. */
    fun syncCancel() {
        val s = _screen.value as? Screen.Settings ?: return
        _screen.value = s.copy(syncAsk = false)
    }

    /**
     * Confirmed under the privacy copy, and only there. A failed turn-on (no answer, refused, too slow) leaves sync off,
     * and Settings, read again, says so ([SYNC_FAILED]).
     */
    fun syncConfirm() {
        val s = _screen.value as? Screen.Settings ?: return
        if (!s.syncAsk || s.busy) return // never without the privacy copy shown first
        val on = turnOnSync
        if (on == null) {
            _screen.value = s.copy(syncAsk = false, note = SYNC_NOT_YET)
            return
        }
        _screen.value = s.copy(busy = true)
        io({ tabs?.goSettings(error = SYNC_FAILED) }) {
            try {
                on()
            } catch (e: com.onelifestack.core.net.ApiError) {
                log("turn sync on: $e", null)
                // unlinked: erased (the notice says it all), or a phone that never synced kept its data: sign in again
                tabs?.goSettings(error = if (isUnlinked(e)) unlinkedNote(SYNC_SIGN_IN_AGAIN) else SYNC_FAILED)
                return@io
            }
            tabs?.goSettings()
        }
    }

    private fun isUnlinked(e: com.onelifestack.core.net.ApiError) =
        e.status == 401 && e.code == com.onelifestack.core.net.ApiError.DEVICE_UNLINKED

    /**
     * After a `device_unlinked` answer: nothing when this phone's data was erased (the unlinked notice says it all),
     * else [nothingErased].
     */
    private fun unlinkedNote(nothingErased: String): String? = if (unlinkedPending()) null else nothingErased

    // ---- Settings → Sync & data: Sign in ----

    /**
     * "Sign in" (signed out), or "Open OneLifeStack" (not known: the main app holds the sign-in but didn't answer): the
     * main app opens when it holds the phone's sign-in; otherwise this app's own sign-in page opens in the browser.
     */
    fun signIn() {
        val s = _screen.value as? Screen.Settings ?: return
        val a = account ?: return
        if (s.view?.signedIn == true || s.view == null || s.busy || exchanging.get()) return
        if (!signInAvailable) {
            _screen.value = s.copy(note = SIGN_IN_NOT_IN_BUILD, error = null)
            return
        }
        _screen.value = s.copy(busy = true, note = null, error = null)
        io({ _screen.value = s.copy(busy = false, error = it) }) {
            val intent = a.startSignIn()
            if (intent == null) _launches.emit(Launch.MAIN_APP) else _browserLaunch.emit(intent)
            _screen.value = s.copy(busy = false)
        }
    }

    /**
     * The browser came back to `com.onelifestack.app:/oauth2redirect` (forwarded by this app's redirect activity, also
     * after the process died meanwhile). The request's `state` check refuses one this phone didn't ask for.
     */
    fun browserReturned(redirect: String) {
        val a = account ?: return
        // a redirect delivered twice (two taps, two tabs): the first one is handled, the code is good once
        if (!exchanging.compareAndSet(false, true)) {
            log("a second sign-in redirect while one is handled: ignored", null)
            return
        }
        (_screen.value as? Screen.Settings)?.let { _screen.value = it.copy(busy = true, note = null, error = null) }
        io({
            scope.launch(dispatcher) {
                started.await()
                tabs?.goSettings(error = SIGN_IN_FAILED)
            }
        }) {
            try {
                val signedIn = a.finishSignIn(redirect)
                started.await() // a cold start's first screen first, then the result over it
                tabs?.goSettings(note = if (signedIn) SIGNED_IN else SIGN_IN_CANCELLED)
            } finally {
                exchanging.set(false)
            }
        }
    }

    /** A redirect is being completed ([browserReturned]): Sign in and the return re-read leave Settings alone. */
    private val exchanging = java.util.concurrent.atomic.AtomicBoolean(false)

    /** No browser on this phone to sign in with. */
    fun browserMissing() {
        val a = account ?: return
        io({ tabs?.goSettings(error = NO_BROWSER) }) {
            a.cancelSignIn()
            tabs?.goSettings(error = NO_BROWSER)
        }
    }

    /**
     * The app came to the front: read screen time, and notice Usage Access turned on in settings meanwhile; Settings
     * while signed out or unknown is read again (the person may have signed in in the main app meanwhile, or it answers
     * again).
     */
    fun onStart() {
        cameToFront?.let { f -> io { f() } }
        when (val s = _screen.value) {
            is Screen.Home -> refreshHome()
            is Screen.Onboard -> if (s.step == Onboarding.Step.USAGE && !s.busy) usageCheck(quiet = true)
            is Screen.Settings -> rereadAccount(s)
            else -> Unit
        }
    }

    /**
     * The activity resumed (back from a dialog, another window, or the main app): Settings whose account is signed out
     * or not known is read again, so "back once it answers" holds without leaving the screen. One already loading
     * (just read by [onStart]) isn't read twice.
     */
    fun onResume() {
        val s = _screen.value as? Screen.Settings ?: return
        if (s.view != null) rereadAccount(s)
    }

    /**
     * Settings signed out or not known: read again, keeping what the screen says (its note, error, on-phone delete).
     * Not while the person is in the middle of something there (a delete or sync-on ask open, busy, a sign-in).
     */
    private fun rereadAccount(s: Screen.Settings) {
        if (s.view?.signedIn == true) {
            // signed in: nothing to read again but Family (a sign-out or another account elsewhere hides it)
            if (!s.busy && !exchanging.get()) tabs?.refreshFamily()
            return
        }
        if (s.busy || s.deleteAsk || s.syncAsk || exchanging.get()) return
        tabs?.goSettings(note = s.note, error = s.error, localDelete = s.localDelete)
    }

    /**
     * "Open OneLifeStack" found no main app to open (removed, or mid-update): said on Settings, and the account read
     * again (once it is gone for good, this app's own Sign in is offered).
     */
    fun mainAppMissing() {
        val s = _screen.value as? Screen.Settings ?: return
        tabs?.goSettings(error = MAIN_APP_MISSING, localDelete = s.localDelete)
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
        /** Only without a turn-on wired ([turnOnSync] null: tests of the copy alone); the app always has one. */
        val SYNC_NOT_YET get() = "Sync isn't available in this version yet, so it stays off. Your screen time and reminders stay on this ${Device.word}."
        const val SYNC_FAILED = "Sync couldn't be turned on, so it stays off. Check your connection and try again."
        /**
         * Turning on found the sign-in unlinked from the account, and this phone had never synced, so nothing was
         * erased (new wording, for the owner's review).
         */
        /** The handover card's sync offer while signed out (device pass finding 5). */
        val HANDOVER_SIGN_IN get() = "You're signed out on this ${Device.word}. Sign in again to turn sync on."

        val SYNC_SIGN_IN_AGAIN get() = "Your sign-in on this ${Device.word} has ended, so sync stays off. Your screen time and reminders are still on this ${Device.word}. Sign in again to turn sync on."
        const val SIGNED_IN = "You're signed in. You can turn sync on below."
        const val SIGN_IN_CANCELLED = "Sign-in was cancelled. Try again when you're ready."
        const val SIGN_IN_FAILED = "That sign-in didn't work. Try again."
        /** The phone-only beta APK has no accounts host. */
        val SIGN_IN_NOT_IN_BUILD get() = if (Device.tv) "Signing in on a TV isn't ready yet, so your screen time stays on this TV." else "Signing in isn't in this beta yet, so your screen time and reminders stay on this ${Device.word}. The Google Play version will have it."
        val NO_BROWSER get() = "There's no browser on this ${Device.word} to sign in with."
        val MAIN_APP_MISSING get() = "OneLifeStack isn't on this ${Device.word} right now. If it's being updated, try again in a minute."
        // after the first try, only the 15-minute job carries it on (ruling 5): said, not promised sooner
        val HANDOVER_UNDER_WAY get() = "Bringing your screen time and reminders over from OneLifeStack. It finishes in the " +
            "background, usually within 15 minutes; some ${Device.word}s delay that. Until then OneLifeStack keeps counting your " +
            "time and showing your reminders."
        const val HANDOVER_WAITING = "Waiting for Usage Access and notifications to be on for My Digital Well Being. " +
            "Until then OneLifeStack keeps counting your time and showing your reminders."

        /** While waiting, with sync declined here: what happens once it has moved (review #2). */
        const val SYNC_OFF_AHEAD = "Sync is off in My Digital Well Being. Once your screen time has moved here, it no longer " +
            "reaches your account until you turn sync on."

        /** The card before the yes, when OneLifeStack syncs this phone and this app doesn't (review #2). */
        val HANDOVER_SYNC_NOTICE get() = "OneLifeStack sends this ${Device.word}'s screen time to your account. Once it moves here, " +
            "it only keeps reaching your account if sync is on in My Digital Well Being too, with the same account."

        /**
         * The card's copy above its sync offer: the gap (or what happens once moved) and what sync keeps on the server;
         * nothing while signed out, where the offer is the sign-in prompt alone.
         */
        fun syncOfferText(offer: HandoverOffer, signedOut: Boolean): List<String> = when {
            // signed out, only the sign-in prompt shows: "Turn sync on" can't work then (#40 items 6, 11)
            signedOut -> emptyList()
            offer == HandoverOffer.SyncGap -> listOf(SYNC_GAP, Everyday.PRIVACY)
            offer is HandoverOffer.Pending && offer.syncOffAhead -> listOf(SYNC_OFF_AHEAD, Everyday.PRIVACY)
            else -> emptyList()
        }

        /** Said plainly while sync stays off after the handover (review #2). */
        val SYNC_GAP get() = "Sync is off in My Digital Well Being, so this ${Device.word}'s screen time no longer reaches your account. " +
            "Turn sync on to send it again."
    }
}
