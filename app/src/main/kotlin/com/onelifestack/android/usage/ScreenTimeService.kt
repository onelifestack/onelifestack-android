package com.onelifestack.android.usage

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.onelifestack.android.account.SecretStore
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomLocalStore
import com.onelifestack.android.ui.AppController
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The one screen-time reader of this process, shared by the app (read on open) and the 15-minute job, so their
 * reads never overlap ([UsageReader] is single-flight; the store's version check covers anything else).
 */
class ScreenTimeService private constructor(context: Context, private val secrets: Secrets) : AppController.ScreenTime {
    private val app = context.applicationContext
    private val source = AndroidUsageSource(app)
    private val info = AppInfo(app)
    @Volatile private var current: UsageReader? = null

    /** Over the current database; a new one after [reset]. */
    private fun reader(): UsageReader = current ?: synchronized(this) {
        current ?: UsageReader(
            source = source,
            store = ScreenTimeStore(RoomLocalStore(LocalDb.get(app, secrets))),
            deviceId = { secrets.getString(Secrets.DEVICE_ID) },
            nowMs = System::currentTimeMillis,
            bootMs = { System.currentTimeMillis() - SystemClock.elapsedRealtime() },
            zone = { ZoneId.systemDefault().id },
            appName = info::name,
            ignored = info::ignored,
        ).also { current = it }
    }

    val appInfo: AppInfo get() = info

    override fun hasAccess() = source.hasAccess()

    /** Reads what's new, then today. Null while no account is on this phone (nothing to count for). */
    override suspend fun refresh(): Today? {
        if (secrets.get(Secrets.ROOT) == null) return null
        val r = reader()
        r.read()
        return r.today()
    }

    /** One read, for the job. */
    suspend fun read(): UsageReader.Outcome? {
        if (secrets.get(Secrets.ROOT) == null) return null
        return reader().read()
    }

    companion object {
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

        /** The 15-minute read (WorkManager's shortest period). Kept if already scheduled; no input data. */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UsageWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

/** Reads screen time every 15 minutes; a late run (Doze) catches up from the system's history. */
class UsageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        ScreenTimeService.get(applicationContext).read()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e // WorkManager stopped the job: not a failure (the transaction rolls back)
    } catch (e: Exception) { // the next period tries again; never retry-storm
        Log.w("OneLifeStack", "usage read failed", e)
        Result.success()
    }
}
