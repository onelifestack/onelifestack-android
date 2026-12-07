package com.onelifestack.android.usage

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.onelifestack.android.BuildConfig
import com.onelifestack.android.account.SecretStore
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomLocalStore
import com.onelifestack.android.handover.HandedOver
import com.onelifestack.android.handover.HandoverExport
import com.onelifestack.android.handover.HandoverProvider
import com.onelifestack.core.handover.Handover
import com.onelifestack.account.Discovery
import com.onelifestack.account.HttpTokenEndpoint
import com.onelifestack.account.SignIn
import com.onelifestack.account.TokenHolder
import com.onelifestack.core.net.Bearers
import com.onelifestack.core.net.Http
import com.onelifestack.android.net.OlsApi
import com.onelifestack.android.net.ServerApi
import com.onelifestack.core.net.ServerClock
import com.onelifestack.android.account.StoredAccount
import com.onelifestack.core.contract.DataKey
import com.onelifestack.core.contract.Presence
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.reminders.Due
import com.onelifestack.android.reminders.ReminderAlarm
import com.onelifestack.android.reminders.ReminderNotifier
import com.onelifestack.android.reminders.ReminderRunner
import com.onelifestack.android.reminders.phoneInUse
import com.onelifestack.android.sync.SyncRunner
import com.onelifestack.android.ui.AppController
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The one screen-time reader and sync runner of this process, shared by the app (on open) and the 15-minute job, so
 * their reads and rounds never overlap ([UsageReader] and [SyncRunner] are single-flight; the store's version check
 * covers anything else).
 */
class ScreenTimeService private constructor(
    context: Context,
    private val secrets: Secrets,
    /** Null: the real server. A fake only in the instrumented tests ([installForTest]). */
    server: ServerApi? = null,
    /** Null: a local change plans the sync-soon job ([syncSoon]). The instrumented tests record it instead. */
    private val planSync: (() -> Unit)? = null,
) : AppController.ScreenTime {
    private val app = context.applicationContext
    private val source = AndroidUsageSource(app)
    private val info = AppInfo(app)
    @Volatile private var current: UsageReader? = null

    private val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    /** The accounts host's addresses (phase 1b), read once per process. */
    private val discovery = Discovery(client, BuildConfig.ACCOUNTS_URL)

    /**
     * This phone's sign-in: the one token holder of the process (the app, its jobs and [AccountService] for other
     * OneLifeStack apps), so refreshes are never sent twice. Sign-out ends the session on the server first. This
     * service is built on the main thread (AppModel, a cold bind from another app), so the holder reads nothing when
     * built; its state is read here off the main thread (PR #10 review 1).
     */
    val account: TokenHolder = TokenHolder(
        secrets,
        tokenEndpoint = { HttpTokenEndpoint(client, discovery::endpoints) },
        endSession = { api.endSession(it) },
    ).also { h ->
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                h.load()
            } catch (e: Exception) { // a lost key: the app finds it on its own start and says so
                Log.w(TAG, "sign-in not read", e)
            }
        }
    }

    /** A browser sign-in (PKCE) for this phone, named [deviceName] in the account's devices. */
    fun signIn(deviceName: String) = SignIn(secrets, discovery::endpoints, account, deviceName)

    /** The server, for the app's screens too (one HTTP client per process). Bearers come fresh from [account]. */
    val api: ServerApi = server ?: OlsApi(
        Http(
            BuildConfig.SERVER_URL, client, ServerClock(SystemClock::elapsedRealtime),
            bearers = object : Bearers {
                override suspend fun fresh(token: String) = account.freshFor(token)
                override suspend fun renew(failed: String) = account.renew(failed)
            },
        ),
    )

    private fun store() = RoomLocalStore(LocalDb.get(app, secrets))

    /**
     * My Digital Well Being imported this phone's screen time and reminders and is still installed (p2b Task 4): this
     * app then reads no usage and shows no reminder, and Home points there. Reads a file: off the main thread.
     */
    private val handedOverMark = HandedOver.of(app)

    override fun handedOver(): Boolean = handedOverMark.active()

    /** This phone's device id while an account is here; null otherwise (nothing to hand over, no database opened). */
    private fun ownDevice(): String? = if (secrets.get(Secrets.ROOT) == null) null else secrets.getString(Secrets.DEVICE_ID)

    /** What [HandoverProvider] answers the wellbeing app from. */
    val handover: HandoverProvider.Source = object : HandoverProvider.Source {
        override fun state(): Handover.State {
            val handed = handedOverMark.active()
            // handed over: asked on every wellbeing check, so answered without opening the database
            val me = ownDevice()
            if (handed || me == null) return Handover.State(remindersOn = false, reminderIds = emptySet(), hasData = false, handedOver = handed)
            val db = store()
            // the rule remindersNow and ReminderRunner.tick keep: shown here once onboarded, until handed over
            val on = Onboarding.finished(secrets)
            return Handover.State(
                remindersOn = on,
                reminderIds = if (on) HandoverExport.shownReminderIds(db) else emptySet(),
                hasData = HandoverExport.hasData(db, me),
                handedOver = handed,
            )
        }

        override fun page(kind: Handover.Kind, after: String?): String {
            val me = ownDevice() ?: return Handover.pageJson(emptyList(), null)
            return HandoverExport.page(store(), me, kind, after)
        }

        override fun imported() {
            handedOverMark.mark()
            // no alarm left armed and no reminder of this app left up; the next tick finds it handed over anyway
            runCatching { ReminderAlarm.arm(app, null) }.onFailure { Log.w(TAG, "alarm not cancelled", it) }
            runCatching { ReminderNotifier.dismissAll(app) }.onFailure { Log.w(TAG, "reminders not cleared", it) }
        }
    }

    /** Over the current database; a new one after [reset]. */
    private fun reader(): UsageReader = current ?: synchronized(this) {
        current ?: UsageReader(
            source = source,
            // the database looked up on every call (as the runner does): one closed under the reader by a cleared key
            // (KeyedOpener) is never used again
            store = object : UsageStore {
                private fun s() = ScreenTimeStore(store())
                override fun state() = s().state()
                override fun apply(expectedVersion: Long?, batch: Batch) = s().apply(expectedVersion, batch)
                override fun setTracking(t: Tracking, initial: TrackerState) = s().setTracking(t, initial)
                override fun sessions(from: Long, to: Long) = s().sessions(from, to)
                override fun pickups(day: String) = s().pickups(day)
                override fun apps() = s().apps()
            },
            deviceId = { secrets.getString(Secrets.DEVICE_ID) },
            nowMs = System::currentTimeMillis,
            bootMs = { System.currentTimeMillis() - SystemClock.elapsedRealtime() },
            zone = { ZoneId.systemDefault().id },
            appName = info::name,
            ignored = info::ignored,
        ).also { current = it }
    }

    private val sync = SyncRunner(
        secrets = secrets,
        api = api,
        store = ::store,
        now = System::currentTimeMillis,
        zone = { ZoneId.systemDefault().id },
        deviceName = { secrets.getString(Onboarding.DEVICE_NAME) ?: "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80) },
        onboarded = { Onboarding.finished(secrets) },
        pendingChoice = { Onboarding.pendingSyncChoice(secrets) },
        choiceSent = { secrets.remove(Onboarding.SYNC_PENDING) },
        wipe = {
            // every Keystore-wrapped value and the wrapping key; under the token lock, so a refresh can't bring one back
            account.locked { secrets.clear() }
            reset(app)
        },
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
    )

    val appInfo: AppInfo get() = info

    /** Sync on for this phone: the person's choice (onboarding, or Devices → pause); on unless they chose off. */
    fun syncOn(): Boolean = secrets.get(Onboarding.SYNC_ON)?.let { it.isNotEmpty() && it[0] == 1.toByte() } ?: true

    /** The phone's reminder host over the current database (looked up per call, like the reader). */
    val reminders = ReminderRunner(
        store = ::store,
        self = { if (secrets.get(Secrets.ROOT) == null) null else secrets.getString(Secrets.DEVICE_ID) },
        now = System::currentTimeMillis,
        screenInUse = { phoneInUse(app) },
        syncOn = ::syncOn,
        canShow = { ReminderNotifier.canShow(app) },
        fetchPresence = {
            val token = secrets.getString(Secrets.TOKEN)
            if (token == null) emptyList() else api.getPresence(token)
        },
        announce = { p ->
            val acc = StoredAccount.load(secrets)
            val token = acc?.token
            val me = acc?.deviceId
            if (acc != null && token != null && me != null) {
                try {
                    api.putPresence(token, Presence.seal(DataKey.derive(acc.root), me, p))
                } catch (e: com.onelifestack.core.net.ApiError) {
                    if (e.status != 409) throw e // 409 sync_paused: nothing to tell
                }
            }
        },
        dataKey = { StoredAccount.load(secrets)?.let { DataKey.derive(it.root) } },
        notify = { ReminderNotifier.show(app, it) },
        arm = { ReminderAlarm.arm(app, it) },
        changed = { planSync?.invoke() ?: syncSoon(app) },
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        handedOver = ::handedOver,
    )

    /** One reminder check now; [read] this phone's use first (so a screen-use count is current). */
    suspend fun remindersNow(read: Boolean): List<Due> {
        if (secrets.get(Secrets.ROOT) == null || !Onboarding.finished(secrets)) return emptyList()
        if (read && !handedOver()) {
            try {
                reader().read()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "usage read failed", e)
            }
        }
        return reminders.tick()
    }

    override suspend fun checkReminders() {
        remindersNow(read = false)
    }

    /** Done, Snooze or Skip from a notification. */
    suspend fun reminderAction(reminderId: String, slot: String, action: String): Boolean =
        reminders.act(reminderId, slot, action)

    override fun hasAccess() = source.hasAccess()

    /** Reads what's new, then today. Null while no account is on this phone (nothing to count for). */
    override suspend fun refresh(): Today? {
        if (secrets.get(Secrets.ROOT) == null) return null
        if (handedOver()) return null // counted by My Digital Well Being now
        val r = reader()
        r.read()
        return r.today()
    }

    /** One sync round (after a read: app open, the job). */
    override suspend fun sync(): SyncRunner.Outcome {
        if (secrets.get(Secrets.ROOT) == null) return SyncRunner.Outcome.NotReady
        return round()
    }

    /**
     * A round that merged something (the app's or the job's): the open screens read again ([AppController.syncedChanges]).
     * Dropped while nobody listens; one pending is enough.
     */
    val syncedChanges = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    private suspend fun round(): SyncRunner.Outcome = sync.round().also { o ->
        if (o is SyncRunner.Outcome.Done && o.result.changed) syncedChanges.tryEmit(Unit)
    }

    /** One read, one sync round (others' events and edits arrive), then one reminder check, for the job. */
    suspend fun readAndSync() {
        if (secrets.get(Secrets.ROOT) == null) return
        if (!handedOver()) try { // handed over: My Digital Well Being counts this phone's use
            reader().read()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { // a failed read still lets others' data arrive
            Log.w(TAG, "usage read failed", e)
        }
        try {
            round()
        } finally {
            // offline or signed out, reminders still show (clock reminders need no network)
            if (secrets.get(Secrets.ROOT) != null) runCatching { remindersNow(read = false) }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                Log.w(TAG, "reminder check failed", it)
            }
        }
    }

    companion object {
        private const val TAG = "OneLifeStack"

        // holds the application context only (never an Activity), which lives as long as the process anyway
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ScreenTimeService? = null

        fun get(context: Context): ScreenTimeService = instance ?: synchronized(this) {
            instance ?: ScreenTimeService(context, SecretStore(context.applicationContext)).also { instance = it }
        }

        /**
         * Instrumented tests only: this process's service over test [secrets] and a fake [server] (no network), so the
         * receivers ([com.onelifestack.android.reminders.ReminderActionReceiver]) reach it as they reach the real one.
         * [planSync] stands in for the sync-soon job, so no background round runs into the next test.
         */
        @androidx.annotation.VisibleForTesting
        fun installForTest(context: Context, secrets: Secrets, server: ServerApi, planSync: () -> Unit): ScreenTimeService =
            synchronized(this) { ScreenTimeService(context, secrets, server, planSync).also { instance = it } }

        /** Instrumented tests only: wipes the test's database and alarm, and drops the service installed for it. */
        @androidx.annotation.VisibleForTesting
        fun uninstallForTest(context: Context) = synchronized(this) {
            reset(context)
            instance = null
        }

        /** The account left: the next one gets a new reader over a new database, and no reminder check is armed. */
        fun reset(context: Context) = synchronized(this) {
            instance?.let { s -> synchronized(s) { s.current = null } }
            runCatching { ReminderAlarm.arm(context, null) }
            LocalDb.wipe(context)
        }

        private const val WORK = "usage-read"
        private const val SOON = "sync-soon"

        /** A local change (a reminder answered or edited): one read, sync round and check soon, in the background. */
        fun syncSoon(context: Context) {
            val req = androidx.work.OneTimeWorkRequestBuilder<UsageWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, androidx.work.ExistingWorkPolicy.REPLACE, req)
        }

        /** The 15-minute read and sync (WorkManager's shortest period). Kept if already scheduled; no input data. */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UsageWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

/**
 * Reads screen time and syncs every 15 minutes; a late run (Doze) catches up from the system's history and the
 * relay's mailbox (kept 30 days). No network constraint (no ACCESS_NETWORK_STATE): offline, the round fails and the
 * next period tries again.
 */
class UsageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        ScreenTimeService.get(applicationContext).readAndSync()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e // WorkManager stopped the job: not a failure (the transaction rolls back)
    } catch (e: Exception) { // the next period tries again; never retry-storm
        Log.w("OneLifeStack", "usage read or sync failed", e)
        Result.success()
    }
}
