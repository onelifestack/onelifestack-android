package com.onelifestack.android.ui

import com.onelifestack.account.TokenLock
import com.onelifestack.android.account.ACCOUNT_CHANGED
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.CODE_PENDING
import com.onelifestack.android.account.CODE_PENDING_TEXT
import com.onelifestack.android.account.CheckResult
import com.onelifestack.android.account.CodeConfirm
import com.onelifestack.android.account.CodeRule
import com.onelifestack.android.account.FlowError
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.account.SecretsLost
import com.onelifestack.android.account.Session
import com.onelifestack.android.account.StoredAccount
import com.onelifestack.core.contract.BadCode
import com.onelifestack.core.contract.RecoveryFile
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.usage.Today
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.pairing.ClaimerDriver
import com.onelifestack.android.pairing.PairQr
import com.onelifestack.android.pairing.PairingFailed
import com.onelifestack.android.sync.SyncRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What every screen does, as pure Kotlin over [ServerApi] and [Secrets], so the JVM tests drive it with the fake
 * server and virtual time. [AppModel] only builds it with the Android pieces (Keystore, OkHttp, the clock).
 */
class AppController(
    private val api: ServerApi,
    private val secrets: Secrets,
    private val name: String,
    private val elapsedMs: () -> Long,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /** The token holder's refresh lock (the app passes its holder): every write to the tokens here takes it. */
    private val tokenLock: TokenLock = TokenLock.NONE,
    private val flows: AccountFlows = AccountFlows(api, secrets, name, tokenLock = tokenLock),
    /** Null: no onboarding (the phase 2 tests); the app always passes one. */
    private val onboarding: Onboarding? = null,
    /** Null: no screen time (the phase 2 tests); the app always passes one. */
    private val screenTime: ScreenTime? = null,
    /** The account left this phone: its local data goes too (the app deletes the screen-time database). */
    private val onAccountGone: () -> Unit = {},
    /** Null: no tabs (the phase 2–4 tests); the app always passes one. */
    tabsData: TabsData? = null,
    /** The browser sign-in (phase 1b); null only in tests that never sign in. */
    private val browser: BrowserSignIn? = null,
) {
    private val _browserLaunch = kotlinx.coroutines.flow.MutableSharedFlow<Any>(extraBufferCapacity = 1)

    /** What the activity starts to sign in: the browser's intent (a Custom Tab where it can). */
    val browserLaunch: kotlinx.coroutines.flow.SharedFlow<Any> = _browserLaunch

    /** The signed-in tabs: Home's summary, Screen time, Reminders, Devices, Settings. */
    val tabs: TabsController? = tabsData?.let { d ->
        TabsController(
            d, api, secrets,
            show = { showTab(it) },
            current = { _screen.value },
            handedOver = { handedOver },
            io = { onError, block -> io(onError, block) },
            email = { email },
            removedHere = {
                accountGone()
                runCatching { tokenLock.locked { secrets.clear() } }
                _screen.value = Screen.Welcome(REMOVED_HERE)
            },
            log = log,
        )
    }

    @Volatile private var summary: HomeSummary? = null
    /** This phone's screen time, as Home needs it. */
    interface ScreenTime {
        fun hasAccess(): Boolean

        /** Reads what's new (app open) and returns today; null if it couldn't be read. */
        suspend fun refresh(): Today?

        /** One sync round (no FCM: on app open, on the 15-minute job, after local changes). */
        suspend fun sync(): SyncRunner.Outcome = SyncRunner.Outcome.NotReady

        /** One reminder check (after the round: events from other devices are in). */
        suspend fun checkReminders() = Unit

        /**
         * My Digital Well Being imported this phone's screen time and reminders and is installed (p2b Task 4): Home
         * points there, and the Screen time and Reminders tabs are gone. Reads a file: off the main thread.
         */
        fun handedOver(): Boolean = false

        /**
         * [handedOver] as it changes (the wellbeing app's import lands while any screen is up, review #4): its value
         * now, then each change. Collected off the main thread.
         */
        fun handedOverChanges(): kotlinx.coroutines.flow.Flow<Boolean> = kotlinx.coroutines.flow.emptyFlow()

        /**
         * Handed over while this app's sync was on, and My Digital Well Being's sync is off: this phone's screen time no
         * longer reaches the account until it is turned on there (review #2). Reads a file: off the main thread.
         */
        fun syncGap(): Boolean = false
    }

    private val _screen = MutableStateFlow<Screen>(Screen.Loading)
    val screen: StateFlow<Screen> = _screen

    /** Read once off the main thread, so Back never touches the Keystore on the main thread. */
    @Volatile private var email = ""

    /** What Home must say for this account (a key mismatch), kept so it survives leaving Home and coming back. */
    @Volatile private var homeNote: String? = null

    /** The onboarding step this account is on (cached off the main thread); null or DONE: none. */
    @Volatile private var step: Onboarding.Step? = null

    @Volatile private var today: Today? = null
    @Volatile private var usageOff = false

    /** Where every route to Home goes: the onboarding step while it isn't done, else Home. */
    private fun home(): Screen {
        val s = step
        if (s != null && s != Onboarding.Step.DONE) return onboard(s)
        if (handedOver) return Screen.Home(email, homeNote, handedOver = true, syncGap = syncGap)
        return Screen.Home(email, homeNote, today, usageOff, readFailed, notCountedYet, summary)
    }

    private val _handedOver = MutableStateFlow(false)

    /** [ScreenTime.syncGap], read with each Home read once handed over. */
    @Volatile private var syncGap = false

    /**
     * My Digital Well Being took screen time and reminders over on this phone ([ScreenTime.handedOver]), watched as it
     * changes and read again with each Home read: the bar drops Screen time and Reminders, Home points there.
     */
    val handedOverState: StateFlow<Boolean> = _handedOver

    val handedOver: Boolean get() = _handedOver.value

    /**
     * The handover flipped. On: Screen time, an app's page, Reminders or the editor leave for Home at once (review #4).
     * Off (the wellbeing app removed): Home reads screen time again.
     */
    private fun handOver(on: Boolean) {
        if (_handedOver.value == on) return
        _handedOver.value = on // set before the screen is read: with showTab's re-check, one of the two sees the other
        if (on) _screen.update { if (it.movedToWellbeing() || it is Screen.Home) home() else it }
        if (!on && _screen.value is Screen.Home) {
            _screen.value = home()
            refreshHome()
        }
    }

    /** The screens My Digital Well Being has taken over: never shown here once it has. */
    private fun Screen.movedToWellbeing() = this is Screen.Time || this is Screen.AppDetail || this is Screen.Reminders || this is Screen.EditReminder

    /** Every tab screen is shown through here: one of the moved screens, once handed over, lands on Home instead. */
    private fun showTab(s: Screen) {
        _screen.value = if (handedOver && s.movedToWellbeing()) home() else s
        // a flip that landed between the check and the write (review of the fixes, 6): the screen is set before the
        // mark is read again, so either this sees the flip or the flip sees this screen
        if (handedOver) _screen.update { if (it.movedToWellbeing()) home() else it }
    }

    /** How this phone's onboarding began (cached off the main thread with [step]). */
    @Volatile private var path = Onboarding.Path.ACCOUNT

    /**
     * Onboarding step [s] as a screen. Every step after the first has Back; a new account's name step counts its
     * recovery code as the step before (Back shows the same code), a QR or code join's name step is the first.
     */
    private fun onboard(s: Onboarding.Step, note: String? = null) = Screen.Onboard(
        s, name = suggestedName, note = note,
        canGoBack = s != Onboarding.Step.NAME || path == Onboarding.Path.ACCOUNT,
        picked = if (s == Onboarding.Step.STARTERS) picks else null,
    )

    /**
     * The starters picked on this phone (null: none yet, so the defaults), kept so the step shows them again when
     * Back or a later pass returns to it. Read from the database off the main thread ([loadPicks]).
     */
    @Volatile private var picks: Set<String>? = null

    private fun loadPicks() {
        picks = runCatching { onboarding?.chosenStarters() }.onFailure { log("starters not read", it) }.getOrNull()
    }

    @Volatile private var readFailed = false
    @Volatile private var notCountedYet = false

    @Volatile private var suggestedName = name

    /** An account arrived on this phone ([path]): onboarding begins, unless it already ran here. */
    private fun beginOnboarding(path: Onboarding.Path) {
        val o = onboarding ?: return
        var s = o.begin(path)
        // back on the Usage Access step after the process died in settings: the grant may already be there
        if (s == Onboarding.Step.USAGE && screenTime?.hasAccess() == true) s = o.usageDone()
        this.path = o.path()
        if (s == Onboarding.Step.STARTERS) loadPicks() // a restart on the starters step shows what was picked
        // over already (an install from before #20's fix, or no device id when it ended): reminders follow this zone
        if (s == Onboarding.Step.DONE) runCatching { o.zoneIfDone() }.onFailure { log("zone not set", it) }
        step = s
        suggestedName = o.deviceName() ?: name
    }

    /** The account left this phone: its onboarding and screen-time view go with it. */
    private fun accountGone() {
        step = null
        path = Onboarding.Path.ACCOUNT
        picks = null
        today = null
        summary = null
        usageOff = false
        readFailed = false
        notCountedYet = false
        homeNote = null
        signInUnlinked = false // the wipe ends "removed": a fresh account here was never removed (PR #43 re-review 3)
        runCatching(onAccountGone).onFailure { log("local data not deleted", it) }
    }

    private var job: Job? = null
    private var claimer: ClaimerDriver? = null

    /** The start's read; a redirect from the browser waits for it (the activity may hand one over at once). */
    @Volatile private var starting: Job? = null

    /**
     * The sign-in ended because this phone was unlinked elsewhere (`Secrets.UNLINKED` when it ended): every "Sign in
     * again" screen says so, through a cancel or another account's sign-in too (which may clear the stored reason).
     */
    @Volatile private var signInUnlinked = false

    /** Reads the stored sign-in; a failure that isn't a lost key wipes nothing and offers "Try again". */
    fun retryStart() {
        _screen.value = Screen.Loading
        starting = io({ _screen.value = Screen.StartFailed }) { _screen.value = start() }
    }

    private suspend fun start(): Screen = when (val s = Session.start(secrets)) {
        Session.Start.Welcome -> Screen.Welcome()
        Session.Start.Lost -> Screen.Lost
        is Session.Start.SignInAgain -> {
            signInUnlinked = s.unlinked
            Screen.SignIn(again = true, email = s.email.orEmpty().also { email = it }, unlinked = s.unlinked)
        }
        is Session.Start.SignedIn -> {
            email = s.account.email.orEmpty()
            val pending = flows.pendingAccount()
            if (pending != null) {
                Screen.ShowRecovery(pending)
            } else {
                // signed in with no onboarding record (an install from before it existed): onboard as a new account
                beginOnboarding(Onboarding.Path.ACCOUNT)
                resumeInBackground(s.account)
                refreshHome()
                home()
            }
        }
    }

    /** Bumped by every [refreshHome]: only the latest one's answer (or failure) reaches Home. */
    private val homeReads = java.util.concurrent.atomic.AtomicLong()

    /**
     * Reads this phone's screen time (on app open and whenever Home is reached) and puts it on Home. Reads may
     * overlap (app open, Back, a join finishing); one that started earlier and answers later is dropped.
     */
    private fun refreshHome() {
        val st = screenTime ?: return
        val gen = homeReads.incrementAndGet()
        io({
            if (gen != homeReads.get()) return@io
            log("screen time: $it", null)
            readFailed = true
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
        }) {
            handOver(runCatching { st.handedOver() }.onFailure { log("handover not read", it) }.getOrDefault(handedOver))
            if (handedOver) {
                syncGap = runCatching { st.syncGap() }.onFailure { log("sync gap not read", it) }.getOrDefault(syncGap)
                (_screen.value as? Screen.Home)?.let { _screen.value = home() }
                syncNow() // the account's other data still syncs
                return@io
            }
            val t = st.refresh()
            if (gen != homeReads.get()) return@io // a newer read is out (or has answered): this one is stale
            val access = st.hasAccess()
            usageOff = !access
            readFailed = false
            // with access off, nothing counted is "missing", not 0 min, and pickups since are unknown; with access on
            // but no read yet (not registered yet), it is "not counted yet", not 0 either
            notCountedYet = access && t != null && t.usageUntil == null
            if (t != null) {
                today = when {
                    notCountedYet -> null
                    access -> t
                    else -> t.takeIf { it.totalSeconds > 0 }?.copy(pickups = null)
                }
            }
            (_screen.value as? Screen.Home)?.let { _screen.value = home() }
            loadSummary()
            syncNow() // after the read: this phone's new records go out, others' come in
        }
    }

    /** Every device's day, the next reminder and the done counts (after a read, and after a sync round). */
    private suspend fun loadSummary() {
        val t = tabs ?: return
        if (step != null && step != Onboarding.Step.DONE) return
        t.homeSummary()?.let { summary = it }
        (_screen.value as? Screen.Home)?.let { _screen.value = home() }
    }

    /**
     * One sync round. Unlinked (this phone no longer in the account's list): the runner wiped the local data and the
     * Keystore entries; back to Welcome. A 401 asks for the password (the root stays). The job may have wiped
     * meanwhile: no root any more → Welcome too.
     */
    private fun syncNow() {
        val st = screenTime ?: return
        io({ log("sync: $it", null) }) {
            when (st.sync()) {
                SyncRunner.Outcome.Unlinked -> {
                    accountGone()
                    _screen.value = Screen.Welcome(UNLINKED)
                }
                SyncRunner.Outcome.SignedOut -> if (signedInHere()) signedOut()
                SyncRunner.Outcome.NotReady ->
                    if (_screen.value is Screen.Home && !runCatching { flows.hasStoredRoot() }.getOrDefault(true)) {
                        accountGone()
                        _screen.value = Screen.Welcome(UNLINKED)
                    }
                else -> Unit
            }
            if (_screen.value is Screen.Home) {
                st.checkReminders()
                loadSummary() // others' data and events arrived
            }
        }
    }

    /**
     * Finishes what an interrupted run left (registration, the account check). Quiet, except an unlinked phone (back
     * to Welcome) and a check this phone's key doesn't open, which Home then says plainly.
     */
    private fun resumeInBackground(a: StoredAccount) {
        val token = a.token ?: return
        io({ log("resume: $it", null) }) {
            if (flows.resume(token, a.userId) == CheckResult.MISMATCH) keyMismatch()
            sendName()
        }
    }

    /** The name chosen in onboarding, to the server once this phone has a device id; retried on every start. */
    private suspend fun sendName() {
        val o = onboarding ?: return
        if (!o.namePending()) return
        val n = o.deviceName() ?: return
        val token = secrets.getString(Secrets.TOKEN) ?: return
        val id = secrets.getString(Secrets.DEVICE_ID) ?: return // registration finishes later; so does the name
        try {
            api.renameDevice(token, id, n)
            o.nameSent()
        } catch (e: ApiError) {
            if (e.status == 401) throw e
            log("name not sent yet", e) // kept pending: the next start tries again
        }
    }

    // ---- onboarding (spec 5.7) ----

    private fun onboardStep(next: Onboarding.Step) {
        step = next
        _screen.value = home()
        if (next == Onboarding.Step.DONE) refreshHome()
    }

    fun onboardName(typed: String) {
        val o = onboarding ?: return
        val n = typed.trim()
        val here = onboard(Onboarding.Step.NAME)
        if (n.isEmpty() || n.length > Onboarding.MAX_NAME) {
            _screen.value = here.copy(name = typed, note = "Give this phone a name of 1 to ${Onboarding.MAX_NAME} characters.")
            return
        }
        _screen.value = here.copy(name = n, busy = true)
        io({ _screen.value = here.copy(name = n, note = it) }) {
            val next = o.named(n)
            suggestedName = n
            onboardStep(next)
            sendName() // best effort now; resume retries
        }
    }

    /**
     * Back from system settings (or "I turned it on"): on → next step; still off → say so, the person may skip.
     * [quiet]: the app merely came to the front (the person may not have gone to settings yet): no note.
     */
    fun usageCheck(quiet: Boolean = false) {
        val o = onboarding ?: return
        io {
            if (screenTime?.hasAccess() == true) {
                onboardStep(o.usageDone())
            } else if (step == Onboarding.Step.USAGE && !quiet) {
                _screen.value = onboard(Onboarding.Step.USAGE, note = USAGE_NOT_ON)
            }
        }
    }

    /** Skips the current step (every one but the name). */
    fun skipStep() {
        val o = onboarding ?: return
        val s = step ?: return
        io {
            onboardStep(
                when (s) {
                    Onboarding.Step.USAGE -> o.usageDone()
                    Onboarding.Step.NOTIFICATIONS -> o.notificationsDone()
                    Onboarding.Step.STARTERS -> o.startersChosen(null)
                    Onboarding.Step.SYNC -> o.syncSkipped()
                    Onboarding.Step.NAME, Onboarding.Step.DONE -> return@io
                },
            )
        }
    }

    /** The system's notification question was answered, either way. */
    fun notificationsAnswered() {
        val o = onboarding ?: return
        io { onboardStep(o.notificationsDone()) }
    }

    fun startersChosen(on: Set<String>) {
        val o = onboarding ?: return
        io {
            val next = o.startersChosen(on)
            picks = on
            onboardStep(next)
        }
    }

    /** [addDevices]: then straight to Devices to show or scan a code. */
    fun syncChosen(on: Boolean, addDevices: Boolean = false) {
        val o = onboarding ?: return
        io {
            onboardStep(o.syncChosen(on))
            if (addDevices) goDevices()
        }
    }

    /** The account check doesn't open under this phone's root: Home says so from now on (see [homeNote]). */
    private fun keyMismatch() {
        log("the account check doesn't open under this phone's key", null)
        homeNote = KEY_MISMATCH
        (_screen.value as? Screen.Home)?.let { _screen.value = it.copy(note = KEY_MISMATCH) }
    }

    // ---- navigation ----

    fun back() {
        val current = _screen.value
        when (val b = Nav.back(current, email)) {
            Nav.Back.PreviousStep -> (current as? Screen.Onboard)?.let(::onboardBack)
            is Nav.Back.To -> {
                cancelJobs()
                // left the code step: the browser's sign-in is ended on the server and its tokens dropped
                if (b.abandon != null) io { browser?.discard() }
                // handed over: Back never returns to Screen time or Reminders, it goes Home (review #4)
                val target = b.screen.let { if (handedOver && it.movedToWellbeing()) Screen.Home(email) else it }
                when (val to = target) {
                    is Screen.Home -> {
                        _screen.value = home()
                        refreshHome()
                    }
                    // a tab reached by Back is read again (an edit or another device may have changed it)
                    is Screen.Time -> tabs?.goTime(to.date, to.week) ?: run { _screen.value = to }
                    is Screen.Reminders -> tabs?.goReminders() ?: run { _screen.value = to }
                    is Screen.Settings -> tabs?.goSettings() ?: run { _screen.value = to }
                    else -> _screen.value = to
                }
            }
            Nav.Back.Stay, Nav.Back.Exit -> Unit
        }
    }

    /**
     * Back from an onboarding step (owner, 2026-12-01): the step before, with its entries (the name, the starters
     * picked). A new account's name step goes back to the same recovery code, read from this phone: nothing is made
     * again. Read off the main thread (the starters live in the database).
     */
    private fun onboardBack(s: Screen.Onboard) {
        val o = onboarding ?: return
        _screen.value = s.copy(busy = true) // one Back at a time
        io({ _screen.value = s.copy(note = it) }) {
            if (s.step == Onboarding.Step.NAME) {
                val acc = flows.storedAccount() ?: throw FlowError("no_account", "This phone has no account.")
                _screen.value = Screen.ShowRecovery(acc, confirmed = !flows.codePending())
                return@io
            }
            val prev = o.back(s.step) ?: return@io
            if (prev == Onboarding.Step.STARTERS) loadPicks()
            step = prev
            // access may already be on (Back from the next step): say so; the person goes on with "I turned it on"
            val on = prev == Onboarding.Step.USAGE && screenTime?.hasAccess() == true
            _screen.value = onboard(prev, note = if (on) USAGE_ON else null)
        }
    }

    /** A new account's recovery code, shown again by Back after it was confirmed: on to onboarding's first step. */
    fun recoveryKept(s: Screen.ShowRecovery) {
        if (s.confirmed) {
            _screen.value = home()
            return
        }
        _screen.value = Screen.ConfirmRecovery(s.acc)
    }

    /** An empty account whose person has no code: make a fresh one instead. */
    fun newCode(s: Screen.EnterRecovery) {
        if (s.busy) return
        // busy: one tap makes one root (Back waits), so the code shown is the root stored
        _screen.value = Screen.EnterRecovery(s.signIn, s.empty, busy = true)
        io({ _screen.value = Screen.EnterRecovery(s.signIn, s.empty, error = it) }) {
            val fresh = flows.freshForEmptyAccount(s.signIn) ?: throw FlowError("not_empty", "This account already has devices.")
            _screen.value = Screen.ShowRecovery(fresh)
        }
    }

    /** The recovery file's name and text for [s] (the same layout as the web's), made on [today]. */
    fun recoveryFile(s: Screen.ShowRecovery, today: java.time.LocalDate): Pair<String, String> =
        RecoveryFile.name(s.code) to RecoveryFile.text(s.code, s.acc.user.email, today)

    /** "More from OneLifeStack", from Welcome or Settings; Back returns there. */
    fun goFamily() {
        val from = _screen.value
        _screen.value = Screen.Family(if (from is Screen.Settings) Screen.Settings() else Screen.Welcome())
    }

    fun goDevices() { _screen.value = Screen.Devices(); loadDevices() }
    fun goTypeCode() { cancelJobs(); _screen.value = Screen.TypeCode() }
    fun goScan() { _screen.value = Screen.Scan() }

    /** From "Sign in again": drop this phone's copy of the old account (its data stays on the account's other devices). */
    fun forgetAccount() {
        io({ _screen.value = Screen.Welcome(it) }) {
            tokenLock.locked { secrets.clear() }
            email = ""
            accountGone()
            _screen.value = Screen.Welcome()
        }
    }

    // ---- sign in through the browser (phase 1b) ----

    /**
     * Sign in (or create the account) on the accounts pages in the browser. From Welcome, and from "Sign in again"
     * after the server ended this phone's sign-in (the phone keeps its key and data).
     */
    fun signInWithBrowser() {
        val b = browser ?: return
        if ((_screen.value as? Screen.SignIn)?.busy == true) return // one sign-in at a time (an exchange may be under way)
        val again = (_screen.value as? Screen.SignIn)?.again == true
        val here = Screen.SignIn(again, email, unlinked = again && signInUnlinked)
        _screen.value = here.copy(busy = true)
        io({ _screen.value = here.copy(error = it) }) {
            val launch = b.prepare()
            _screen.value = here.copy(waiting = true)
            _browserLaunch.emit(launch)
        }
    }

    /** No browser on this phone could open the sign-in page. */
    fun browserMissing() {
        val s = _screen.value as? Screen.SignIn ?: Screen.SignIn(again = false)
        _screen.value = s.copy(busy = false, waiting = false, error = NO_BROWSER)
    }

    /**
     * The browser came back to `com.onelifestack.app:/oauth2redirect` (also after the process died meanwhile: the
     * request was kept). A phone that keeps an account checks it is the same one and re-binds; a new phone goes on
     * to its recovery code, or makes one for a new account.
     */
    fun browserReturned(redirect: String) {
        val b = browser ?: return
        // a redirect delivered twice (two taps, two tabs): the first one is being handled, the code is good once
        if (!exchanging.compareAndSet(false, true)) {
            log("a second sign-in redirect while one is handled: ignored", null)
            return
        }
        // busy at once, on the caller's thread: onStart (which may run before or after this) then leaves it alone, so
        // the Sign in button never comes back mid-exchange (PR #10 review 3)
        val before = _screen.value
        val claimed = (before as? Screen.SignIn)?.takeIf { !it.busy }?.copy(busy = true, waiting = false)
            ?.takeIf { _screen.compareAndSet(before, it) }
        io({ e ->
            val s = _screen.value as? Screen.SignIn ?: runCatching { flows.hasStoredRoot() }.getOrDefault(false).let { again ->
                Screen.SignIn(again, email, unlinked = again && signInUnlinked)
            }
            _screen.value = s.copy(busy = false, waiting = false, error = e)
        }) { try { finishBrowserSignIn(b, redirect, before, claimed) } finally { exchanging.set(false) } }
    }

    /** A redirect is being handled ([browserReturned]); a second one, or a late 401 from elsewhere, leaves it alone. */
    private val exchanging = java.util.concurrent.atomic.AtomicBoolean(false)

    private suspend fun finishBrowserSignIn(b: BrowserSignIn, redirect: String, before: Screen, claimed: Screen?) {
        run {
            starting?.join() // the start's own screen never lands over this one
            // a redirect this phone didn't ask for (a page's link, another app, an old one re-delivered after the
            // process died) leaves the screen alone
            if (!b.pending()) {
                log("a sign-in redirect with nothing pending: ignored", null)
                if (claimed != null) _screen.compareAndSet(claimed, before) // as it was, unless it moved on meanwhile
                return
            }
            val again = flows.hasStoredRoot()
            _screen.value = Screen.SignIn(again, email, busy = true, unlinked = again && signInUnlinked)
            val state = try {
                b.complete(redirect)
            } catch (e: com.onelifestack.account.SignInFailed) {
                log("sign-in refused: ${e.code}", null)
                val stale = e.code in setOf(
                    com.onelifestack.account.SignInFailed.STATE_MISMATCH,
                    com.onelifestack.account.SignInFailed.NONE_PENDING,
                    com.onelifestack.account.SignInFailed.EXPIRED,
                )
                throw FlowError(e.code, if (stale) SIGN_IN_STALE else SIGN_IN_REFUSED)
            } catch (e: java.io.IOException) {
                throw ApiError(0, ApiError.NETWORK, "Can't reach OneLifeStack. Check your connection and try again.")
            }
            if (state !is com.onelifestack.account.AccountState.SignedIn) {
                _screen.value = Screen.SignIn(again, email, error = SIGN_IN_CANCELLED, unlinked = again && signInUnlinked)
                return
            }
            val token = secrets.getString(Secrets.TOKEN) ?: throw FlowError("signed_out", SIGN_IN_REFUSED)
            if (again) {
                try {
                    flows.signedInAgain(token)
                } catch (e: FlowError) {
                    if (e.code == com.onelifestack.android.account.OTHER_ACCOUNT) b.discard()
                    throw e
                }
                // back in, this phone still on the account: no longer removed
                runCatching { Session.cleared(secrets) }.onFailure { log("removed mark not cleared", it) }
                signInUnlinked = false
                // a new account's code still unconfirmed: back to it, never Home (the confirm step claims the account)
                val pending = flows.pendingAccount()
                if (pending == null) beginOnboarding(Onboarding.Path.ACCOUNT) // an unfinished onboarding resumes
                _screen.value = if (pending != null) Screen.ShowRecovery(pending) else home()
                if (pending == null) refreshHome()
                return
            }
            val s = try {
                flows.signedIn(token)
            } catch (e: Exception) {
                if (e !is CancellationException) runCatching { b.discard() }
                throw e
            }
            this.email = s.reply.user.email
            // an account made just now in the browser, or used only in My Digital Well Being (no keyed device, no check):
            // its recovery code is made here
            val fresh = flows.freshForEmptyAccount(s)
            _screen.value = if (fresh != null) Screen.ShowRecovery(fresh) else Screen.EnterRecovery(s, empty = false)
        }
    }

    /** Confirm by typing the code's last group. A mismatch is said at once; no call is made for it. */
    fun confirmTyped(s: Screen.ConfirmRecovery, typed: String) {
        if (!CodeConfirm.lastGroupMatches(s.code, typed)) {
            _screen.value = Screen.ConfirmRecovery(s.acc, typed, error = LAST_GROUP_WRONG)
            return
        }
        claimNewAccount(s, typed)
    }

    /**
     * Confirm by picking the recovery file just saved: [read] gives its first bytes (at most 16 KB + 1, read here
     * off the main thread). A file without this code is refused before any call.
     */
    fun confirmFile(s: Screen.ConfirmRecovery, read: () -> ByteArray) {
        _screen.value = Screen.ConfirmRecovery(s.acc, s.typed, busy = true)
        io({ _screen.value = Screen.ConfirmRecovery(s.acc, s.typed, error = it) }) {
            val bytes = readFile(read)
            if (!CodeConfirm.fileMatches(s.code, bytes)) throw FlowError(CodeRule.BAD_CODE, FILE_NOT_THIS_CODE)
            claim(s)
        }
    }

    private fun claimNewAccount(s: Screen.ConfirmRecovery, typed: String) {
        _screen.value = Screen.ConfirmRecovery(s.acc, typed, busy = true)
        io({ _screen.value = Screen.ConfirmRecovery(s.acc, typed, error = it) }) { claim(s) }
    }

    /** The code was kept: claim the account with it (once), then onboarding. */
    private suspend fun claim(s: Screen.ConfirmRecovery) {
        if (flows.codePending()) flows.finish(s.acc)
        homeNote = null // a new account: its check was just written by this root
        beginOnboarding(Onboarding.Path.ACCOUNT)
        _screen.value = home()
        refreshHome()
    }

    /** A picked file's bytes; one that can't be read is said plainly (nothing else happens). */
    private fun readFile(read: () -> ByteArray): ByteArray = try {
        read()
    } catch (e: java.io.IOException) {
        throw FlowError("file_unreadable", FILE_UNREADABLE)
    } catch (e: SecurityException) {
        throw FlowError("file_unreadable", FILE_UNREADABLE)
    }

    /** A typed recovery code. One that isn't a code is refused before any call ([AccountFlows.acceptCode]). */
    fun enterCode(s: Screen.EnterRecovery, typed: String) {
        _screen.value = Screen.EnterRecovery(s.signIn, s.empty, busy = true)
        io({ _screen.value = Screen.EnterRecovery(s.signIn, s.empty, error = it) }) { openWithCode(s, typed) }
    }

    /**
     * Open recovery file: [read] gives its first bytes (at most 16 KB + 1, read here off the main thread); the code
     * is the file's first one whose check passes (the web's parse rules). No code in it: `bad_code`, no call.
     */
    fun enterCodeFile(s: Screen.EnterRecovery, read: () -> ByteArray) {
        _screen.value = Screen.EnterRecovery(s.signIn, s.empty, busy = true)
        io({ _screen.value = Screen.EnterRecovery(s.signIn, s.empty, error = it) }) {
            val code = try {
                RecoveryFile.codeFrom(readFile(read))
            } catch (e: BadCode) {
                throw FlowError(CodeRule.BAD_CODE, CodeRule.BAD_CODE_TEXT)
            }
            openWithCode(s, code)
        }
    }

    private suspend fun openWithCode(s: Screen.EnterRecovery, code: String) {
        flows.acceptCode(s.signIn, code)
        homeNote = null // the code opened the check
        // joined an account that already exists (as the web: no starters, no sync step), so the account's own
        // reminders, which arrive by sync, are never overwritten by fresh starter defaults
        beginOnboarding(Onboarding.Path.PAIRED)
        _screen.value = home()
        refreshHome()
    }


    // ---- Devices: approve another device ----

    /** The bottom bar: each tab opens fresh (a claim or approve waiting is cancelled, as Back does). */
    fun goTab(tab: Tab) {
        if (_screen.value.tab == null) return // only between the tabs (never out of onboarding or sign-in)
        cancelJobs()
        val t = tabs
        when (tab) {
            Tab.HOME -> {
                _screen.value = home()
                refreshHome()
            }
            Tab.DEVICES -> goDevices()
            // handed over to My Digital Well Being: these two are gone (a stale tap lands on Home)
            Tab.TIME -> if (handedOver) _screen.value = home() else t?.goTime()
            Tab.REMINDERS -> if (handedOver) _screen.value = home() else t?.goReminders()
            Tab.SETTINGS -> t?.goSettings()
        }
    }

    /** Settings → Sign out of this phone: the sign-in ends on the server and this phone's copy goes (root included). */
    fun signOutHere() {
        io({ (_screen.value as? Screen.Settings)?.let { s -> _screen.value = s.copy(error = it) } }) {
            try {
                // server first (DELETE /api/auth/session ends the session and its refresh token), then the tokens go
                val b = browser
                if (b != null) b.discard() else secrets.getString(Secrets.TOKEN)?.let { api.endSession(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("sign-in not ended on the server", e) // signed out here anyway; Devices elsewhere can unlink it
            }
            tokenLock.locked { secrets.clear() }
            email = ""
            accountGone()
            _screen.value = Screen.Welcome(SIGNED_OUT_HERE)
        }
    }

    fun loadDevices() {
        tabs?.let { it.loadDevices(); return }
        io({ _screen.value = Screen.Devices(error = it) }) {
            val token = secrets.getString(Secrets.TOKEN) ?: throw ApiError(401, "unauthorized", "You're signed out.")
            val list = api.listDevices(token)
            (_screen.value as? Screen.Devices)?.let { _screen.value = it.copy(list = list) }
        }
    }

    fun claimTyped(typed: String) {
        val code = PairQr.normalise(typed)
        if (code == null) {
            _screen.value = Screen.TypeCode(error = "A code is 8 letters and numbers, like ABCD-2345.")
            return
        }
        _screen.value = Screen.TypeCode(busy = true)
        claim(code, null, null) { _screen.value = Screen.TypeCode(error = it) }
    }

    /** From the scanner. False keeps it scanning (not one of our codes). */
    fun scanned(text: String): Boolean {
        if (_screen.value !is Screen.Scan) return true
        val qr = PairQr.parse(text)
        if (qr == null) {
            _screen.value = Screen.Scan(error = "That isn't a OneLifeStack code. Scan the code shown on the new device.")
            return false
        }
        _screen.value = Screen.TypeCode(busy = true)
        claim(qr.code, qr.newPub, qr.id) { _screen.value = Screen.Scan(error = it) }
        return true
    }

    private fun claim(code: String, newPub: ByteArray?, id: String?, onError: (String) -> Unit) {
        cancelJobs()
        job = io(onError) {
            // an unconfirmed code can't be shared ([AccountFlows.rootToShare]): say so before the other device waits
            if (flows.codePending()) throw FlowError(CODE_PENDING, CODE_PENDING_TEXT)
            val token = secrets.getString(Secrets.TOKEN) ?: throw ApiError(401, "unauthorized", "You're signed out.")
            val c = ClaimerDriver(api, token, newPub, id)
            claimer = c
            val cmp = c.start(code)
            _screen.value = Screen.Approve(cmp.digits, cmp.deviceName)
        }
    }

    fun approve(s: Screen.Approve) {
        val c = claimer ?: return
        _screen.value = s.copy(busy = true)
        job = io({ _screen.value = s.copy(error = it) }) { // Back cancels it, like the claim
            c.approve(flows.rootToShare()) // refused while the code is unconfirmed
            claimer = null
            _screen.value = Screen.Devices(note = "${s.deviceName.ifBlank { "The new device" }} was added. It finishes on its own screen.")
            loadDevices()
        }
    }

    fun lostSeen() { _screen.value = Screen.Welcome() }

    /**
     * The app came to the front: read screen time, and notice Usage Access turned on in settings meanwhile. Back
     * from the browser without a redirect (closed, or Back): the sign-in screen offers it again.
     */
    fun onStart() {
        when (val s = _screen.value) {
            is Screen.Home -> refreshHome()
            is Screen.Onboard -> if (s.step == Onboarding.Step.USAGE && !s.busy) usageCheck(quiet = true)
            // compare-and-set: a redirect being handled (busy) is never undone by this (PR #10 review 3)
            is Screen.SignIn -> _screen.update { cur -> if (cur is Screen.SignIn && cur.waiting && !cur.busy) cur.copy(waiting = false) else cur }
            else -> Unit
        }
    }

    /** A sync round (the app's or the job's) merged records: the Reminders list, if showing, reads again. */
    fun syncedChanges() {
        tabs?.syncedChanges()
    }

    fun clear() = cancelJobs()

    private fun cancelJobs() {
        job?.cancel()
        job = null
        claimer?.cancel()
        claimer = null
    }

    /** Runs [block] off the main thread; failures become a message for [onError], or move to another screen. */
    private fun io(onError: (String) -> Unit = {}, block: suspend () -> Unit): Job = scope.launch(dispatcher) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecretsLost) {
            runCatching { withContext(NonCancellable) { tokenLock.locked { secrets.clear() } } }
            accountGone()
            _screen.value = Screen.Lost
        } catch (e: FlowError) {
            if (e.code == "unlinked" || e.code == ACCOUNT_CHANGED) {
                accountGone() // the account left this phone
                _screen.value = Screen.Welcome(e.message)
            } else {
                onError(e.message ?: e.code)
            }
        } catch (e: ApiError) {
            val s = _screen.value
            if (e.status == 401 && signedInHere()) signedOut() else onError(Nav.message(e, s is Screen.TypeCode || s is Screen.Scan))
        } catch (e: PairingFailed) {
            if (e.reason == "unauthorized" && signedInHere()) signedOut() else onError(e.plain)
        } catch (e: Exception) { // never crash the app over one step; say so and let the person retry
            log("step failed", e)
            onError("Something went wrong. Try again.")
        }
    }

    // last, so every field is set before the watch can answer (it runs on another thread in the app)
    init {
        screenTime?.let { st ->
            scope.launch(dispatcher) {
                try {
                    st.handedOverChanges().collect { on ->
                        // the gap is read with the flip, so the moved block says it at once (review of the fixes, 6)
                        if (on) syncGap = runCatching { st.syncGap() }.onFailure { log("sync gap not read", it) }.getOrDefault(syncGap)
                        handOver(on)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) { // the next Home read reads the mark again
                    log("handover not watched", e)
                }
            }
        }
    }

    internal companion object {
        // This app has no "remove device" yet, so the copy names no screen for it.
        const val KEY_MISMATCH = "This phone's key doesn't match your account, so your other devices can't read " +
            "what it saves. Remove this phone from your account, then sign in on it again with your recovery code."
        const val NO_BROWSER = "No browser on this phone could open the sign-in page. Install or turn on a browser, then try again."
        const val SIGN_IN_CANCELLED = "Sign-in was cancelled. Try again when you're ready."
        const val SIGN_IN_REFUSED = "That sign-in didn't work. Try again."
        const val SIGN_IN_STALE = "That sign-in page was out of date. Sign in again."
        const val USAGE_NOT_ON = "Usage Access isn't on yet. Turn it on for OneLifeStack, or skip this for now."
        const val USAGE_ON = "Usage Access is already on for OneLifeStack. Tap \"I turned it on\" to go on."
        const val LAST_GROUP_WRONG = "That isn't the last group of your code. Check it and try again."
        const val FILE_NOT_THIS_CODE = "That file doesn't hold this code. Pick the file you just saved."
        const val FILE_UNREADABLE = "That file couldn't be opened. Pick it again, or type the code."
        const val UNLINKED = "This phone was removed from your account. Sign in again to add it back."
        const val REMOVED_HERE = "This phone was removed from your account and its data was cleared. Your other devices keep theirs."
        const val SIGNED_OUT_HERE = "You're signed out of this phone and its copy of your data was cleared. Your other devices keep theirs."
    }

    /**
     * A 401 means "sign in again" when this phone holds a sign-in, or held one a moment ago: the token holder drops
     * the tokens itself when a refresh is refused or its answer can't be stored (PR #10 review 4), and the root stays.
     */
    private fun signedInHere() = runCatching {
        secrets.get(Secrets.TOKEN) != null || secrets.get(Secrets.ROOT) != null
    }.getOrDefault(false)

    /**
     * The server ended this sign-in (even a refresh was refused): keep the root and device, sign in again. A late 401
     * from another call while a browser redirect is being handled ([exchanging]) leaves it alone (its tokens are the
     * new ones); the redirect's own failure arrives after it ends.
     */
    private suspend fun signedOut() {
        if (exchanging.get()) {
            log("a 401 while a sign-in redirect is handled: left to it", null)
            return
        }
        cancelJobs() // may cancel the very job this runs in (a claim, an approve): the rest must still happen
        withContext(NonCancellable) {
            // a failed commit leaves a dead token behind; the next call answers 401 again, which is harmless
            try {
                tokenLock.locked { secrets.remove(Secrets.TOKEN, Secrets.REFRESH, Secrets.ACCESS_UNTIL) }
            } catch (e: Exception) {
                log("token not removed", e)
            }
        }
        // the token holder kept why when this phone was unlinked elsewhere (its own round, or another app's report);
        // a reason already known stays (a late plain 401 after another account's discard cleared the holder's)
        signInUnlinked = signInUnlinked || runCatching { Session.removed(secrets) }.getOrDefault(false)
        _screen.value = Screen.SignIn(again = true, email = email, error = "You were signed out. Sign in again.", unlinked = signInUnlinked)
    }
}
