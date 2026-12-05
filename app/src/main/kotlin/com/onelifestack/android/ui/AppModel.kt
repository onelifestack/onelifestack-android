package com.onelifestack.android.ui

import android.app.Application
import androidx.core.net.toUri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onelifestack.android.account.SecretStore
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomLocalStore
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.ScreenTimeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Builds [AppController] with the Android pieces and keeps it across rotation. All behaviour lives there. */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val secrets = SecretStore(app)

    val screenTime = ScreenTimeService.get(app)

    /**
     * The reminders, in the encrypted database (stamped and queued for sync). The database is looked up on every
     * call, never kept: after an account leaves, it is a new one.
     */
    val reminders = SyncedReminders(
        db = { RoomLocalStore(LocalDb.get(app, secrets)) },
        self = { secrets.getString(Secrets.DEVICE_ID) },
        now = System::currentTimeMillis,
        // an edit goes out soon, and the next reminder check is re-armed (the job runs a check after its round)
        changed = { ScreenTimeService.syncSoon(app) },
    )

    private val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80)

    /** Phase 1b: the accounts sign-in page in the browser; the pending request is in Secrets, so a new [SignIn] reads it. */
    private val browser = object : BrowserSignIn {
        override suspend fun prepare(): Any = screenTime.signIn(deviceName).intent()
        override suspend fun pending() = screenTime.signIn(deviceName).pending()
        override suspend fun complete(redirect: String) = screenTime.signIn(deviceName).complete(redirect.toUri())
        override suspend fun discard() {
            screenTime.signIn(deviceName).cancel()
            screenTime.account.signOut()
        }
    }

    val controller = AppController(
        api = screenTime.api,
        secrets = secrets,
        browser = browser,
        name = deviceName,
        elapsedMs = SystemClock::elapsedRealtime,
        scope = viewModelScope,
        dispatcher = Dispatchers.IO,
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        tokenLock = screenTime.account, // the process's one refresh lock, for the controller's and flows' token writes
        onboarding = Onboarding(secrets, Build.VERSION.SDK_INT, reminders, zone = { java.time.ZoneId.systemDefault().id }),
        screenTime = screenTime,
        onAccountGone = { ScreenTimeService.reset(app) },
        tabsData = AndroidTabsData(app, secrets, screenTime, reminders, onAppLock = { appLockOn.value = it }),
    )

    /** App lock as last read or set (null: not read yet); MainActivity hides the window from Recents while it's on. */
    val appLockOn = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)

    /** App lock: the last unlock and the last time the app left (elapsed ms), kept across rotation. */
    @Volatile var unlockedAt: Long? = null
    @Volatile var stoppedAt: Long? = null

    /**
     * App lock: the activity's gate, kept here too so an activity recreated while the screen-lock confirm covers it
     * (or during the read) starts from it ([AppLock.onStart] `held`), not from a fresh, openable one (PR #21 review,
     * minor 2).
     */
    @Volatile var lockHeld: AppLock.Gate = AppLock.Gate.OPEN

    /** Settings → App lock, read off the main thread by MainActivity. */
    fun appLock(): Boolean = secrets.get(AppLock.KEY)?.let { it.isNotEmpty() && it[0] == 1.toByte() } ?: false

    init {
        controller.retryStart()
        ScreenTimeService.schedule(app)
        // a round that merged others' edits (the job's included) reloads the Reminders list while it shows
        viewModelScope.launch { screenTime.syncedChanges.collect { controller.syncedChanges() } }
    }

    override fun onCleared() = controller.clear()

    private companion object {
        const val TAG = "OneLifeStack"
    }
}
