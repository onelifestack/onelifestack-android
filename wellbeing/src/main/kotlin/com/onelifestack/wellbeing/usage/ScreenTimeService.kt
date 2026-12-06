package com.onelifestack.wellbeing.usage

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.onelifestack.account.SecretStore
import com.onelifestack.account.Secrets
import com.onelifestack.wellbeing.data.HistoryReset
import com.onelifestack.wellbeing.data.LocalDb
import com.onelifestack.wellbeing.data.ResetOnLoss
import com.onelifestack.wellbeing.data.RoomLocalStore
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.reminders.Due
import com.onelifestack.wellbeing.reminders.ReminderAlarm
import com.onelifestack.wellbeing.reminders.ReminderNotifier
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.reminders.phoneInUse
import com.onelifestack.wellbeing.sync.LocalDevice
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.sync.Retention
import com.onelifestack.wellbeing.ui.AppController
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * The one screen-time reader and reminder host of this process, shared by the app (on open), the 15-minute job and the
 * reminder receivers, so their reads never overlap ([UsageReader] is single-flight; the store's version check covers
 * anything else). No account and no network in this version: everything stays on this phone.
 */
class ScreenTimeService private constructor(context: Context) : AppController.ScreenTime {
    private val app = context.applicationContext

    /**
     * This app's own Keystore-wrapped store (its own file and Keystore alias): the database key and onboarding's
     * progress. The account's tokens (Task 3) are kept apart, so signing out never takes the local data with it.
     */
    val secrets: Secrets = ResetOnLoss(SecretStore(app, SECRETS_FILE, SECRETS_ALIAS), reset = { historyReset.mark() })

    /** Told once when this phone's history was reset (the Keystore key lost: [ResetOnLoss], [LocalDb]). */
    val historyReset = HistoryReset(app)

    private val source = AndroidUsageSource(app)
    private val info = AppInfo(app)
    @Volatile private var current: UsageReader? = null

    /** The database, looked up on every call; own writes stamp HLCs but queue nothing while there is no account. */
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

    /** Sync is off in this version (Task 3 wires it): clock reminders always show here, peers are ignored. */
    fun syncOn(): Boolean = false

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
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
    )

    /** One read of this phone's use, then its own `device_meta` (pickups, counted until). */
    private suspend fun readNow() {
        reader().read()
        val db = store()
        LocalDevice.meta(db, deviceId(), deviceName(), ZoneId.systemDefault().id, System.currentTimeMillis())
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
        return reminders.tick()
    }

    override suspend fun checkReminders() {
        remindersNow(read = false)
    }

    /** Done, Snooze or Skip from a notification. */
    suspend fun reminderAction(reminderId: String, slot: String, action: String): Boolean =
        reminders.act(reminderId, slot, action)

    /** This app's own Usage Access, asked of the system every time (a grant to the main app never counts here). */
    override fun hasAccess() = source.hasAccess()

    /** Reads what's new, then today. */
    override suspend fun refresh(): Today {
        readNow()
        return reader().today()
    }

    /** One read and one reminder check, for the job. */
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

        /** A local change (a reminder answered or edited, quiet hours): one read and reminder check soon. */
        fun checkSoon(context: Context) {
            val req = androidx.work.OneTimeWorkRequestBuilder<UsageWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(SOON, androidx.work.ExistingWorkPolicy.REPLACE, req)
        }

        /** The 15-minute read (WorkManager's shortest period). Kept if already scheduled; no input data. */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<UsageWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

/**
 * Reads screen time and checks reminders every 15 minutes; a late run (Doze) catches up from the system's history. No
 * network.
 */
class UsageWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        ScreenTimeService.get(applicationContext).readAndCheck()
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e // WorkManager stopped the job: not a failure (the transaction rolls back)
    } catch (e: Exception) { // the next period tries again; never retry-storm
        Log.w("MyDigitalWellBeing", "usage read failed", e)
        Result.success()
    }
}
