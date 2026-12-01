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
import com.onelifestack.android.net.Http
import com.onelifestack.android.net.OlsApi
import com.onelifestack.android.net.ServerClock
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.sync.SyncRunner
import com.onelifestack.android.ui.AppController
import okhttp3.OkHttpClient
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The one screen-time reader and sync runner of this process, shared by the app (on open) and the 15-minute job, so
 * their reads and rounds never overlap ([UsageReader] and [SyncRunner] are single-flight; the store's version check
 * covers anything else).
 */
class ScreenTimeService private constructor(context: Context, private val secrets: Secrets) : AppController.ScreenTime {
    private val app = context.applicationContext
    private val source = AndroidUsageSource(app)
    private val info = AppInfo(app)
    @Volatile private var current: UsageReader? = null

    /** The server, for the app's screens too (one HTTP client per process). */
    val api = OlsApi(
        Http(BuildConfig.SERVER_URL, OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(), ServerClock(SystemClock::elapsedRealtime)),
    )

    private fun store() = RoomLocalStore(LocalDb.get(app, secrets))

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
            secrets.clear() // every Keystore-wrapped value and the wrapping key
            reset(app)
        },
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
    )

    val appInfo: AppInfo get() = info

    override fun hasAccess() = source.hasAccess()

    /** Reads what's new, then today. Null while no account is on this phone (nothing to count for). */
    override suspend fun refresh(): Today? {
        if (secrets.get(Secrets.ROOT) == null) return null
        val r = reader()
        r.read()
        return r.today()
    }

    /** One sync round (after a read: app open, the job). */
    override suspend fun sync(): SyncRunner.Outcome {
        if (secrets.get(Secrets.ROOT) == null) return SyncRunner.Outcome.NotReady
        return sync.round()
    }

    /** One read, then one sync round, for the job. */
    suspend fun readAndSync() {
        if (secrets.get(Secrets.ROOT) == null) return
        try {
            reader().read()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { // a failed read still lets others' data arrive
            Log.w(TAG, "usage read failed", e)
        }
        sync.round()
    }

    companion object {
        private const val TAG = "OneLifeStack"

        // holds the application context only (never an Activity), which lives as long as the process anyway
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ScreenTimeService? = null

        fun get(context: Context): ScreenTimeService = instance ?: synchronized(this) {
            instance ?: ScreenTimeService(context, SecretStore(context.applicationContext)).also { instance = it }
        }

        /** The account left: the next one gets a new reader over a new database. */
        fun reset(context: Context) = synchronized(this) {
            instance?.let { s -> synchronized(s) { s.current = null } }
            LocalDb.wipe(context)
        }

        private const val WORK = "usage-read"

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
