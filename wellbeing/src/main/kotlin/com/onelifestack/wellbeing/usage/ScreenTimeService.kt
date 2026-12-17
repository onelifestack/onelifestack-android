package com.onelifestack.wellbeing.usage

import android.content.Context
import android.os.Build
import androidx.core.net.toUri
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.onelifestack.account.AccountClient
import com.onelifestack.account.AccountState
import com.onelifestack.account.Discovery
import com.onelifestack.account.HttpTokenEndpoint
import com.onelifestack.account.SecretStore
import com.onelifestack.account.Secrets
import com.onelifestack.account.SignIn
import com.onelifestack.account.TokenHolder
import com.onelifestack.core.net.Bearers
import com.onelifestack.core.net.Http
import com.onelifestack.core.net.ServerClock
import com.onelifestack.wellbeing.BuildConfig
import com.onelifestack.wellbeing.account.OwnRedirect
import com.onelifestack.wellbeing.account.UnlinkedSignIn
import com.onelifestack.wellbeing.data.HistoryReset
import com.onelifestack.wellbeing.data.LocalDb
import com.onelifestack.wellbeing.data.ResetOnLoss
import com.onelifestack.wellbeing.data.RoomLocalStore
import com.onelifestack.wellbeing.handover.AndroidMainApp
import com.onelifestack.wellbeing.handover.HandoverOffer
import com.onelifestack.wellbeing.handover.ImportFromMainApp
import com.onelifestack.wellbeing.handover.MainApp
import com.onelifestack.wellbeing.handover.MainAppAsk
import com.onelifestack.wellbeing.handover.MainAppImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.reminders.Due
import com.onelifestack.wellbeing.reminders.ReminderAlarm
import com.onelifestack.wellbeing.reminders.ReminderNotifier
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.reminders.phoneInUse
import com.onelifestack.wellbeing.reminders.zoneThenTick
import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.EverydayApi
import com.onelifestack.wellbeing.sync.EverydayRunner
import com.onelifestack.wellbeing.sync.HttpEverydayApi
import com.onelifestack.wellbeing.sync.LocalDevice
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.sync.Ping
import com.onelifestack.wellbeing.sync.Retention
import com.onelifestack.wellbeing.ui.AccountView
import com.onelifestack.wellbeing.ui.AppController
import okhttp3.OkHttpClient
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The one screen-time reader, reminder host and everyday sync of this process, shared by the app (on open), the
 * 15-minute job, "sync soon" and the reminder receivers, so their reads never overlap ([UsageReader] is single-flight;
 * the store's version check covers anything else) and their rounds never either ([EverydayRunner]). Nothing leaves the
 * phone until the person signs in and turns sync on in Settings.
 */
class ScreenTimeService private constructor(context: Context) : AppController.ScreenTime {
    private val app = context.applicationContext

    /**
     * This app's own Keystore-wrapped store (its own file and Keystore alias): the database key, onboarding's progress,
     * and this app's own sign-in when the main app is absent ([ownTokens]; the account's names only, which a sign-out
     * removes one by one, so signing out never takes the local data with it). A lost Keystore key clears all of it.
     */
    val secrets: Secrets = ResetOnLoss(SecretStore(app, SECRETS_FILE, SECRETS_ALIAS), reset = { historyReset.mark() })

    /** One HTTP client per process: every call ends after 30 s, redirects are never followed. */
    private val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    /** The accounts host's addresses, read once per process. */
    private val discovery = Discovery(client, BuildConfig.ACCOUNTS_URL)

    /**
     * This app's own sign-in, used only when the main app (the phone's sign-in holder) is absent: one holder per
     * process, so a refresh is never sent twice. Built without reading anything (this service is built on the main
     * thread); its state is read off it ([AccountClient.connect]).
     */
    private val ownTokens = TokenHolder(secrets, tokenEndpoint = { HttpTokenEndpoint(client, discovery::endpoints) })

    /** The phone's account: the main app's sign-in when it is installed (bound), else [ownTokens]. */
    val account = AccountClient(app, ownTokens)

    /**
     * The account's server, with a fresh token from [account] for every call; after a 401 this app's own sign-in
     * refreshes once, the main app's is asked again (it refreshes on its side). A refresh refused because this phone
     * was unlinked elsewhere comes back as 401 `device_unlinked` ([HttpEverydayApi]), and the sync runner erases.
     */
    private val api: EverydayApi = HttpEverydayApi(
        Http(
            BuildConfig.SERVER_URL, client, ServerClock(SystemClock::elapsedRealtime),
            bearers = object : Bearers {
                override suspend fun fresh(token: String) = token // just asked of the account for this call
                override suspend fun renew(failed: String): String? = account.renew(failed)
            },
        ),
    ) { account.accessToken() }

    /**
     * This app's own record of a 401 `device_unlinked` ([UnlinkedSignIn]): signed out here even while the main app's
     * sign-in still says signed in (it learns of the unlink only on its own next call), and the main app is asked to
     * drop the same session, by the token the refused call sent ([AccountClient.signOutUnlinked]).
     */
    private val unlinkedSignIn = UnlinkedSignIn(
        secrets,
        accountSignedIn = { account.state() is AccountState.SignedIn },
        token = account::accessToken,
        forget = account::signOutUnlinked,
        io = kotlinx.coroutines.Dispatchers.IO,
    )

    /** Everyday sync: Settings turns it on or off, the job and "sync soon" run its rounds. */
    val everyday = EverydayRunner(
        store = ::store,
        api = api,
        deviceName = ::deviceName,
        ping = { ping() },
        forgetSignIn = unlinkedSignIn::unlinked,
        // the reminders went with the erase or delete (the job's round, app closed too): their notifications go, and
        // the alarm is set again
        erased = {
            ReminderNotifier.cancelAll(app)
            checkSoon(app)
        },
    )

    /**
     * This phone's presence for a round: in use (screen on and unlocked) since the app in front opened, or idle. A
     * failed read (the database, the screen state) sends no ping rather than failing the round.
     */
    private fun ping(): Ping? = try {
        val now = System.currentTimeMillis()
        val db = store()
        val open = db.tx { db.tracker()?.open(now) }
        Ping.of(phoneInUse(app), open?.start, now)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "presence not read", e)
        null
    }

    /** This app's own browser sign-in (the main app absent), named after this phone in the account's devices. */
    private fun signIn() = SignIn(secrets, discovery::endpoints, ownTokens, deviceName())

    /** Told once when this phone's history was reset (the Keystore key lost: [ResetOnLoss], [LocalDb]). */
    val historyReset = HistoryReset(app)

    private val source = AndroidUsageSource(app)
    private val info = AppInfo(app)
    @Volatile private var current: UsageReader? = null

    /**
     * The database, looked up on every call; own writes stamp HLCs but queue nothing until the phone has an account
     * device ([NoOutbox]).
     */
    fun store(): LocalStore = NoOutbox(RoomLocalStore(LocalDb.get(app, secrets)))

    /** This phone's device id before any account (made once, kept in the store). Off the main thread. */
    fun deviceId(): String = LocalDevice.id(store())

    private fun deviceName() = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80)

    private fun reader(): UsageReader = current ?: synchronized(this) {
        current ?: UsageReader(
            source = source,
            store = object : UsageStore {
                private fun s() = ScreenTimeStore(store())
                override fun state() = s().state()
                override fun apply(expectedVersion: Long?, batch: Batch) = s().apply(expectedVersion, batch)
                override fun setTracking(t: Tracking, initial: TrackerState) = s().setTracking(t, initial)
                override fun sessions(from: Long, to: Long) = s().sessions(from, to)
                override fun pickups(day: String) = s().pickups(day)
                override fun apps() = s().apps()
            },
            deviceId = ::deviceId,
            nowMs = System::currentTimeMillis,
            bootMs = { System.currentTimeMillis() - SystemClock.elapsedRealtime() },
            zone = { ZoneId.systemDefault().id },
            appName = info::name,
            ignored = info::ignored,
        ).also { current = it }
    }

    val appInfo: AppInfo get() = info

    /** Whether the signed-in account can use Family (the server says so). False on any failure. Blocks: off the main thread. */
    fun familyAvailable(): Boolean = api.familyAvailable()

    /**
     * The person's sync choice (Settings). With it on, other devices' synced sessions count towards continuous use;
     * there are no peers' pings yet (the reminder host has no presence routing), so clock reminders still show here.
     * Off the main thread; unreadable counts as off.
     */
    fun syncOn(): Boolean = try {
        val db = store()
        db.tx { Everyday.syncChoice(db) }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "sync choice not read", e)
        false
    }

    /** The phone's reminder host over the current database (looked up per call, like the reader). */
    val reminders = ReminderRunner(
        store = ::store,
        self = ::deviceId,
        now = System::currentTimeMillis,
        screenInUse = { phoneInUse(app) },
        syncOn = ::syncOn,
        canShow = { ReminderNotifier.canShow(app) },
        notify = { ReminderNotifier.show(app, it) },
        arm = { ReminderAlarm.arm(app, it) },
        changed = { syncSoon(app) }, // a reminder shown or answered: its event goes up soon
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        leftToMainApp = ::leftToMainApp,
    )

    // ---- the handover from the main app (p2b Task 4) ----

    /** The main app (com.onelifestack.app), through its handover provider. */
    private val mainApp: MainApp = AndroidMainApp(app, syncOn = { runCatching { syncOn() }.getOrNull() })

    /**
     * The reminders the main app still shows here, asked once per check with a 3 s limit ([MainAppAsk]). No answer in
     * time, or none at all, leaves it none: this app shows its own (a rare duplicate, never silence). A main app that
     * forgot the handover (reinstalled, data cleared) is imported from and told again ([MainAppReminders.check]).
     */
    private val ask = MainAppAsk(
        store = ::store,
        lookup = mainApp::lookup,
        asking = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO),
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
    )

    private suspend fun leftToMainApp(): (String) -> Boolean = ask.leftToMainApp()

    private val syncToMainApp = com.onelifestack.wellbeing.handover.MainAppSync(
        store = ::store,
        mainApp,
        syncOn = ::syncOn,
        log = { msg, e -> Log.w(TAG, msg, e) },
    )
    private val telling = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /**
     * This app's sync was just turned on or off (Settings or the handover card): a main app that was handed over hears
     * it now ([com.onelifestack.wellbeing.handover.MainAppSync]), in the background, so the switch never waits on it.
     */
    fun syncChangedSoon() {
        telling.launch { syncToMainApp.tell() }
    }

    /** This app can count screen time and show reminders: only then is the main app told to stop both. */
    private fun readyToTakeOver(): Boolean = source.hasAccess() && ReminderNotifier.canShow(app)

    /**
     * Brings the main app's screen time and reminders over once ([ImportFromMainApp]), after onboarding; then the main
     * app is told and stops its own. Run on the job ([readAndCheck]) and once in the background after the person's
     * yes, never on Home's refresh (review #6); one at a time, with an overall deadline. Done once, told once.
     */
    val imports = MainAppImport(
        importer = {
            if (!Onboarding.finished(secrets)) null
            else ImportFromMainApp(
                ::store, mainApp, ::deviceId, System::currentTimeMillis, zone = { Retention.zone(store()) }, ready = ::readyToTakeOver,
                agreed = { store().let { db -> db.tx { db.kv(ImportFromMainApp.AGREED) != null } } },
            )
        },
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO),
        done = { r ->
            if (r is ImportFromMainApp.Result.Imported) {
                Log.i(TAG, "imported ${r.rows} rows from the main app (told: ${r.told})")
                checkSoon(app) // the imported reminders: re-armed here
                syncSoon(app) // and sent, when sync is on
            } else if (r == ImportFromMainApp.Result.TooSlow) {
                Log.w(TAG, "the main app's pages took too long: importing again on the next job")
            }
            importDone?.let { l -> runCatching(l).onFailure { Log.w(TAG, "Home not refreshed after the import", it) } }
        },
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
    )

    /**
     * Home's handover card ([HandoverOffer]): asks the main app (at most 3 s) only until the person said yes; after
     * that it reads this app's marks and its sync. Null: nothing to show. Not before onboarding.
     */
    override suspend fun handoverOffer(): HandoverOffer? {
        if (!Onboarding.finished(secrets)) return null
        val (marks, mainSynced) = withContext(Dispatchers.IO) {
            val db = store()
            db.tx {
                ((db.kv(ImportFromMainApp.AGREED) != null) to (db.kv(ImportFromMainApp.DONE) != null)) to (db.kv(ImportFromMainApp.MAIN_SYNC) == "true")
            }
        }
        val (agreed, done) = marks
        val lookup = if (agreed || done) null else ask.lookupWithin()
        val (sync, ready) = withContext(Dispatchers.IO) { syncOn() to readyToTakeOver() }
        return HandoverOffer.of(agreed, done, mainSynced, sync, ready, lookup)
    }

    /** Not known (the main app didn't answer): an `IOException`, so Home's card keeps what it offered ("Turn sync on"). */
    override suspend fun signedIn(): Boolean = accountView().signedIn ?: throw java.io.IOException(AccountClient.UNREACHABLE)

    /** The open screen's listener for a finished import (Home reads its card again); the latest replaces the last. */
    private val importListener = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)
    private val importDone: (() -> Unit)? get() = importListener.get()

    override fun onImportDone(listener: () -> Unit) {
        importListener.set(listener)
    }

    override fun clearImportDone(listener: () -> Unit) {
        importListener.compareAndSet(listener, null)
    }

    /** The person's yes on the card: kept, with whether the main app synced; then the import runs in the background. */
    override suspend fun agreeHandover(mainSyncOn: Boolean) {
        withContext(Dispatchers.IO) {
            val db = store()
            db.tx {
                db.setKv(ImportFromMainApp.AGREED, System.currentTimeMillis().toString())
                if (mainSyncOn) db.setKv(ImportFromMainApp.MAIN_SYNC, "true")
            }
        }
        imports.start()
    }

    // ---- the account ----

    /**
     * Settings' view of the account: binds the main app's account service when it is there, else reads this app's;
     * after a `device_unlinked` answer signed out until a new sign-in ([UnlinkedSignIn]).
     */
    suspend fun accountView(): AccountView {
        val holder = account.connect() == AccountClient.Source.Holder
        val signedIn = try {
            unlinkedSignIn.signedIn()
        } catch (e: java.io.IOException) {
            // the main app is there but didn't answer (slow start, auto-start block): not known, so Settings shows neither
            // Sign in (this app's own would hold a second account next to the main app's) nor signed out
            if (!holder || e.message != AccountClient.UNREACHABLE) throw e
            null
        }
        return AccountView(signedIn, holder)
    }

    /**
     * Settings' Sign in. The main app installed: null (it holds the phone's sign-in, so it opens). Absent: this app's
     * own request is kept and its redirect switched on ([OwnRedirect]) until the browser comes back.
     */
    suspend fun startSignIn(): Any? {
        if (account.connect() == AccountClient.Source.Holder) return null
        OwnRedirect.set(app, true)
        return try {
            signIn().intent()
        } catch (e: Exception) {
            OwnRedirect.set(app, false)
            throw e
        }
    }

    /**
     * The browser's redirect: true when signed in, false when declined. The redirect goes off again once no request is
     * kept (a redirect that isn't this phone's leaves the real one waiting).
     */
    suspend fun finishSignIn(redirect: String): Boolean {
        val s = signIn()
        return try {
            (s.complete(redirect.toUri()) is AccountState.SignedIn).also { if (it) unlinkedSignIn.signedInHere() }
        } finally {
            if (!s.pending()) OwnRedirect.set(app, false)
        }
    }

    /** No browser opened: the request and the redirect go. */
    fun cancelSignIn() {
        signIn().cancel()
        OwnRedirect.set(app, false)
    }

    /**
     * At start: this app's redirect stays on only while its own sign-in is under way and the main app is absent (the
     * process may have died with it on, or the main app been installed since).
     */
    suspend fun tidySignIn() {
        if (!signIn().pending() || account.connect() == AccountClient.Source.Holder) OwnRedirect.set(app, false)
    }

    /**
     * One everyday round (the job, "sync soon"), when sync is on; not before onboarding. Failures are logged. A 401
     * `device_unlinked` has already erased this phone's everyday data and left the phone without a device, so later
     * rounds make no call at all (they don't retry it forever).
     */
    suspend fun syncNow() {
        if (!Onboarding.finished(secrets)) return
        try {
            everyday.round()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { // the next period tries again
            Log.w(TAG, "sync round failed", e)
        }
    }

    /** One read of this phone's use, then its own `device_meta` (pickups, counted until). */
    private suspend fun readNow() {
        reader().read()
        val db = store()
        // named as the account names this phone (chosen in the main app), the model until that is known
        LocalDevice.meta(db, deviceId(), LocalDevice.name(db, deviceName()), ZoneId.systemDefault().id, System.currentTimeMillis())
        // the server's 13-month line, kept here too whether sync is on or not
        Retention.pruneHere(db, System.currentTimeMillis(), ZoneId.systemDefault())
    }

    /** One reminder check now; [read] this phone's use first (so a screen-use count is current). Not before onboarding. */
    suspend fun remindersNow(read: Boolean): List<Due> {
        if (!Onboarding.finished(secrets)) return emptyList()
        if (read) {
            try {
                readNow()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "usage read failed", e)
            }
        }
        // the job, not only an app open: an install from before #20 gets this phone's zone, so this check already arms
        // in it (a guess; nothing once a zone is stored, nor with sync on: zoneFromAccount)
        return zoneThenTick(::store, ::deviceId, reminders, { ZoneId.systemDefault().id }, ::log)
    }

    private fun log(msg: String, e: Throwable?) {
        if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e)
    }

    override suspend fun checkReminders() {
        remindersNow(read = false)
    }

    /** Done, Snooze or Skip from a notification. */
    suspend fun reminderAction(reminderId: String, slot: String, action: String): Boolean =
        reminders.act(reminderId, slot, action)

    /** This app's own Usage Access, asked of the system every time (a grant to the main app never counts here). */
    override fun hasAccess() = source.hasAccess()

    /** Reads what's new, then today. Never waits on the main app: the import runs on the job ([imports]). */
    override suspend fun refresh(): Today {
        readNow()
        return reader().today()
    }

    /** One read and one reminder check, then the import from the main app while it isn't done, for the job. */
    suspend fun readAndCheck() {
        try {
            readNow()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { // a failed read still lets the clock reminders show
            Log.w(TAG, "usage read failed", e)
        }
        runCatching { remindersNow(read = false) }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "reminder check failed", it)
        }
        // after the check, so a slow main app never delays a reminder; the import re-arms the check itself
        runCatching { imports.runNow() }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            Log.w(TAG, "import from the main app failed", it)
        }
    }

    companion object {
        private const val TAG = "MyDigitalWellBeing"

        /** This app's secrets store: its prefs file and Keystore alias (data_extraction_rules.xml names the file). */
        const val SECRETS_FILE = "wellbeing_db"
        const val SECRETS_ALIAS = "wellbeing-db-v1"

        // holds the application context only (never an Activity), which lives as long as the process anyway
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ScreenTimeService? = null

        fun get(context: Context): ScreenTimeService = instance ?: synchronized(this) {
            instance ?: ScreenTimeService(context).also { instance = it }
        }

        private const val WORK = "usage-read"
        private const val SOON = "check-soon"
        private const val SYNC_SOON = "sync-soon"

        /**
         * A local change (a reminder answered or edited, quiet hours): one read and reminder check soon, no round
         * ([UsageWorker.CHECK_ONLY]: a later change REPLACEs this job, which would stop a round half-way; "sync soon"
         * sends the change).
         */
        fun checkSoon(context: Context) {
            val req = androidx.work.OneTimeWorkRequestBuilder<UsageWorker>()
                .setInputData(androidx.work.Data.Builder().putBoolean(UsageWorker.CHECK_ONLY, true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, androidx.work.ExistingWorkPolicy.REPLACE, req)
        }

        /**
         * A local change to send: one round soon (nothing when sync is off). Its own unique work, kept if one is
         * already waiting or running (REPLACE would stop a round half-way, and a reminder shown inside the check job
         * asks for this too); a change made while a round runs goes up with the next one.
         */
        fun syncSoon(context: Context) {
            val req = androidx.work.OneTimeWorkRequestBuilder<SyncWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(SYNC_SOON, androidx.work.ExistingWorkPolicy.KEEP, req)
        }

        /**
         * [syncSoon] for the app coming to the front: false when a round is already running (KEEP then ignores the
         * request, and that round began before), so the caller doesn't count it. One waiting to start counts: it runs
         * after now. Blocking (reads WorkManager's state): off the main thread.
         */
        fun syncSoonFresh(context: Context): Boolean {
            val running = try {
                WorkManager.getInstance(context).getWorkInfosForUniqueWork(SYNC_SOON).get()
                    .any { it.state == androidx.work.WorkInfo.State.RUNNING }
            } catch (e: Exception) {
                if (e is InterruptedException) Thread.currentThread().interrupt()
                false
            }
            if (running) return false
            syncSoon(context)
            return true
        }

        /** The 15-minute read (WorkManager's shortest period). Kept if already scheduled; no input data. */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UsageWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

/**
 * Reads screen time and checks reminders every 15 minutes, then, with sync on, one everyday round; a late run (Doze)
 * catches up from the system's history. No network constraint (it would need another permission): offline, the round
 * fails fast and the next period tries again.
 */
class UsageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val s = ScreenTimeService.get(applicationContext)
        s.readAndCheck()
        if (!inputData.getBoolean(CHECK_ONLY, false)) s.syncNow()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e // WorkManager stopped the job: not a failure (the transaction rolls back)
    } catch (e: Exception) { // the next period tries again; never retry-storm
        Log.w("MyDigitalWellBeing", "usage read failed", e)
        Result.success()
    }

    companion object {
        /** Input of the one-off check ([ScreenTimeService.checkSoon]): read and check only, no round. */
        const val CHECK_ONLY = "checkOnly"
    }
}

/** "Sync soon" after a local change: one everyday round (nothing when sync is off). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ScreenTimeService.get(applicationContext).syncNow() // logs its own failure; the 15-minute job tries again
        return Result.success()
    }
}
