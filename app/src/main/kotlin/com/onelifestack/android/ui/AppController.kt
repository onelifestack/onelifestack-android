package com.onelifestack.android.ui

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
import com.onelifestack.android.contract.BadCode
import com.onelifestack.android.contract.RecoveryFile
import com.onelifestack.android.net.ApiError
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.usage.Today
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.pairing.ClaimerDriver
import com.onelifestack.android.pairing.NewDeviceDriver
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
    private val flows: AccountFlows = AccountFlows(api, secrets, name),
    /** Null: no onboarding (the phase 2 tests); the app always passes one. */
    private val onboarding: Onboarding? = null,
    /** Null: no screen time (the phase 2 tests); the app always passes one. */
    private val screenTime: ScreenTime? = null,
    /** The account left this phone: its local data goes too (the app deletes the screen-time database). */
    private val onAccountGone: () -> Unit = {},
    /** Null: no tabs (the phase 2–4 tests); the app always passes one. */
    tabsData: TabsData? = null,
) {
    /** The signed-in tabs: Home's summary, Screen time, Reminders, Devices, Settings. */
    val tabs: TabsController? = tabsData?.let { d ->
        TabsController(
            d, api, secrets,
            show = { _screen.value = it },
            current = { _screen.value },
            io = { onError, block -> io(onError, block) },
            email = { email },
            removedHere = {
                accountGone()
                runCatching { secrets.clear() }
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
        return Screen.Home(email, homeNote, today, usageOff, readFailed, notCountedYet, summary)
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
        runCatching(onAccountGone).onFailure { log("local data not deleted", it) }
    }

    private var job: Job? = null
    @Volatile private var newDevice: NewDeviceDriver? = null
    private var claimer: ClaimerDriver? = null

    /** Reads the stored sign-in; a failure that isn't a lost key wipes nothing and offers "Try again". */
    fun retryStart() {
        _screen.value = Screen.Loading
        io({ _screen.value = Screen.StartFailed }) { _screen.value = start() }
    }

    private suspend fun start(): Screen = when (val s = Session.start(secrets)) {
        Session.Start.Welcome -> Screen.Welcome()
        Session.Start.Lost -> Screen.Lost
        is Session.Start.SignInAgain -> Screen.SignIn(again = true, email = s.email.orEmpty().also { email = it })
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
                SyncRunner.Outcome.SignedOut -> if (hasToken()) signedOut()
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
                b.abandon?.let { s -> io { flows.abandon(s) } }
                when (val to = b.screen) {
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

    /** A join is being stored: nothing may leave its screen or cancel it (a stale tap from the screen before). */
    private fun finishing() = _screen.value == Screen.Finishing

    fun goCreate() { if (!finishing()) _screen.value = Screen.Create() }
    fun goSignIn() { if (!finishing()) _screen.value = Screen.SignIn(again = false) }
    fun goDevices() { if (finishing()) return; _screen.value = Screen.Devices(); loadDevices() }
    fun goTypeCode() { if (finishing()) return; cancelJobs(); _screen.value = Screen.TypeCode() }
    fun goScan() { if (!finishing()) _screen.value = Screen.Scan() }

    /** From "Sign in again": drop this phone's copy of the old account (its data stays on the account's other devices). */
    fun forgetAccount() {
        io({ _screen.value = Screen.Welcome(it) }) {
            secrets.clear()
            email = ""
            accountGone()
            _screen.value = Screen.Welcome()
        }
    }

    // ---- create account ----

    fun create(email: String, password: String, displayName: String, invite: String) {
        _screen.value = Screen.Create(busy = true)
        io({ _screen.value = Screen.Create(error = it) }) {
            val acc = flows.createAccount(email, password, displayName, invite.ifBlank { null })
            this.email = acc.user.email
            _screen.value = Screen.ShowRecovery(acc)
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

    // ---- sign in with email ----

    fun signIn(again: Boolean, email: String, password: String) {
        _screen.value = Screen.SignIn(again, email, busy = true)
        io({ _screen.value = Screen.SignIn(again, email, error = it) }) {
            if (again) {
                flows.signInAgain(email, password)
                // a new account's code still unconfirmed: back to it, never Home (the confirm step claims the account)
                val pending = flows.pendingAccount()
                if (pending == null) beginOnboarding(Onboarding.Path.ACCOUNT) // an unfinished onboarding resumes
                _screen.value = if (pending != null) Screen.ShowRecovery(pending) else home()
                if (pending == null) refreshHome()
                return@io
            }
            val s = flows.signIn(email, password)
            this.email = s.reply.user.email
            _screen.value = Screen.EnterRecovery(s, empty = flows.isEmpty(s))
        }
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

    // ---- this phone joins by showing a code ----

    /**
     * Shows a code for another device to scan. An account already on this phone is resumed instead (a pairing would
     * have to wipe it). Once the root and token arrive, [Screen.Finishing] stores them; Back, leaving the app and
     * [cancelJobs] can't stop that step half way.
     */
    fun showCode() {
        if (_screen.value == Screen.Finishing) return
        cancelJobs()
        _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting)
        job = io({ _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting, error = it) }) {
            if (flows.hasStoredRoot()) {
                _screen.value = start()
                return@io
            }
            val d = NewDeviceDriver(api, name, elapsedMs) { st -> _screen.value = Screen.ShowCode(st) }
            newDevice = d
            val joined = d.run() ?: return@io // expired: the screen says so
            // from here to the screen after it, nothing may cancel: the root and the once-only token are in hand
            withContext(NonCancellable) { finishJoin(joined) }
        }
    }

    private suspend fun finishJoin(joined: NewDeviceDriver.Joined) {
        newDevice = null
        email = joined.accountEmail
        homeNote = null
        _screen.value = Screen.Finishing
        val failed: Exception? = try {
            val record = onboarding?.record(Onboarding.Path.PAIRED).orEmpty()
            if (flows.joinedByPairing(joined.root, joined.token, joined.accountEmail, record) == CheckResult.MISMATCH) keyMismatch()
            null
        } catch (e: Exception) {
            e
        }
        // joined by QR: name and permissions only (spec 5.7); the join's own wipe ran before this
        val kept = failed == null || runCatching { flows.hasStoredRoot() }.getOrDefault(false)
        if (kept) runCatching { beginOnboarding(Onboarding.Path.PAIRED) }.onFailure { log("onboarding not begun", it) }
        when {
            failed == null -> {
                _screen.value = home()
                refreshHome()
            }
            // wiped (unlinked, set up elsewhere) or the store broke: the usual handling
            failed is SecretsLost || failed is FlowError && (failed.code == "unlinked" || failed.code == ACCOUNT_CHANGED) -> throw failed
            // the root and token are kept (the token is minted once): never a cancellable error over them. Resume,
            // as the next start would: Home, finishing registration and the check in the background (a 401
            // there asks for the password).
            kept -> {
                log("join finishes later", failed)
                _screen.value = start()
            }
            else -> throw failed // nothing was kept: show the error with "Start again"
        }
    }

    fun useEmailInstead() {
        if (finishing()) return
        cancelJobs()
        _screen.value = Screen.SignIn(again = false)
    }

    fun confirmJoin() { newDevice?.confirm() }

    // ---- Devices: approve another device ----

    /** The bottom bar: each tab opens fresh (a claim or approve waiting is cancelled, as Back does). */
    fun goTab(tab: Tab) {
        if (finishing()) return
        if (_screen.value.tab == null) return // only between the tabs (never out of onboarding or sign-in)
        cancelJobs()
        val t = tabs
        when (tab) {
            Tab.HOME -> {
                _screen.value = home()
                refreshHome()
            }
            Tab.DEVICES -> goDevices()
            Tab.TIME -> t?.goTime()
            Tab.REMINDERS -> t?.goReminders()
            Tab.SETTINGS -> t?.goSettings()
        }
    }

    /** Settings → Sign out of this phone: the sign-in ends on the server and this phone's copy goes (root included). */
    fun signOutHere() {
        if (finishing()) return
        io({ (_screen.value as? Screen.Settings)?.let { s -> _screen.value = s.copy(error = it) } }) {
            secrets.getString(Secrets.TOKEN)?.let { token ->
                try {
                    api.endSession(token)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("sign-in not ended on the server", e) // signed out here anyway; Devices elsewhere can unlink it
                }
            }
            secrets.clear()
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

    /** A code was showing when the app left the foreground; [onStart] shows a fresh one. */
    @Volatile private var pairingStopped = false

    /**
     * The app left the foreground: a code that is showing (claimed or not) stops rotating and polling. A rotation
     * ([changingConfigurations]) keeps it. Not stopped: comparing the digits (no calls), collecting the root (seconds,
     * and the one-time token must not be lost mid-answer; the session cap ends it) and Finishing.
     */
    fun onStop(changingConfigurations: Boolean) {
        if (changingConfigurations) return
        val s = _screen.value as? Screen.ShowCode ?: return
        val showing = s.error == null &&
            (s.state is NewDeviceDriver.State.Starting || s.state is NewDeviceDriver.State.ShowCode)
        if (!showing) return
        cancelJobs()
        pairingStopped = true
        // the dead code is not shown on return (Recents may still hold a thumbnail taken before onStop; harmless,
        // since nothing answers for it any more)
        _screen.value = Screen.ShowCode(NewDeviceDriver.State.Starting)
    }

    /** The app came to the front: read screen time, and notice Usage Access turned on in settings meanwhile. */
    fun onStart() {
        when (val s = _screen.value) {
            is Screen.Home -> refreshHome()
            is Screen.Onboard -> if (s.step == Onboarding.Step.USAGE && !s.busy) usageCheck(quiet = true)
            else -> Unit
        }
        if (!pairingStopped) return
        pairingStopped = false
        if (_screen.value is Screen.ShowCode) showCode()
    }

    /** A sync round (the app's or the job's) merged records: the Reminders list, if showing, reads again. */
    fun syncedChanges() {
        tabs?.syncedChanges()
    }

    fun clear() = cancelJobs()

    private fun cancelJobs() {
        job?.cancel()
        job = null
        newDevice = null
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
            runCatching { secrets.clear() }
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
            if (e.status == 401 && hasToken()) signedOut() else onError(Nav.message(e, s is Screen.TypeCode || s is Screen.Scan))
        } catch (e: PairingFailed) {
            if (e.reason == "unauthorized" && hasToken()) signedOut() else onError(e.plain)
        } catch (e: Exception) { // never crash the app over one step; say so and let the person retry
            log("step failed", e)
            onError("Something went wrong. Try again.")
        }
    }

    private companion object {
        // This app has no "remove device" yet, so the copy names no screen for it.
        const val KEY_MISMATCH = "This phone's key doesn't match your account, so your other devices can't read " +
            "what it saves. Remove this phone from your account, then add it again with \"Sign in with another device\"."
        const val USAGE_NOT_ON = "Usage Access isn't on yet. Turn it on for OneLifeStack, or skip this for now."
        const val USAGE_ON = "Usage Access is already on for OneLifeStack. Tap \"I turned it on\" to go on."
        const val LAST_GROUP_WRONG = "That isn't the last group of your code. Check it and try again."
        const val FILE_NOT_THIS_CODE = "That file doesn't hold this code. Pick the file you just saved."
        const val FILE_UNREADABLE = "That file couldn't be opened. Pick it again, or type the code."
        const val UNLINKED = "This phone was removed from your account. Sign in again to add it back."
        const val REMOVED_HERE = "This phone was removed from your account and its data was cleared. Your other devices keep theirs."
        const val SIGNED_OUT_HERE = "You're signed out of this phone and its copy of your data was cleared. Your other devices keep theirs."
    }

    private fun hasToken() = runCatching { secrets.getString(Secrets.TOKEN) != null }.getOrDefault(false)

    /** The server ended this sign-in: keep the root and device, ask for the password again. */
    private fun signedOut() {
        cancelJobs()
        // a failed commit leaves a dead token behind; the next call answers 401 again, which is harmless
        runCatching { secrets.remove(Secrets.TOKEN) }.onFailure { log("token not removed", it) }
        _screen.value = Screen.SignIn(again = true, email = email, error = "You were signed out. Sign in again.")
    }
}
