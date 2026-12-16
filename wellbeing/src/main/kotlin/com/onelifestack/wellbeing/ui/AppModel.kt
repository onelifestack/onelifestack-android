package com.onelifestack.wellbeing.ui

import com.onelifestack.wellbeing.BuildConfig

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.reminders.zoneFromAccount
import com.onelifestack.wellbeing.sync.ForegroundRound
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.sync.UnlinkedNotice
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Builds [AppController] with the Android pieces and keeps it across rotation. All behaviour lives there. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val screenTime = ScreenTimeService.get(app)

    /**
     * The reminders, in the encrypted database (stamped with this phone's local device id). The database is looked
     * up on every call, never kept.
     */
    private val reminders = SyncedReminders(
        db = { screenTime.store() },
        self = { screenTime.deviceId() },
        now = System::currentTimeMillis,
        // an edit re-arms the next reminder check soon (the job runs a check after its read), and goes up with sync on
        changed = {
            ScreenTimeService.checkSoon(app)
            ScreenTimeService.syncSoon(app)
        },
        // sync on: no zone guess at onboarding's end, start or a save; the account's zone wins (#20 ruling)
        synced = { zoneFromAccount(screenTime.store()) },
    )

    /** Sign in from Settings: the main app's (it opens), or this app's own in the browser. */
    private val account = object : AppController.Account {
        override suspend fun startSignIn() = screenTime.startSignIn()
        override suspend fun finishSignIn(redirect: String) = screenTime.finishSignIn(redirect)
        override suspend fun cancelSignIn() = screenTime.cancelSignIn()
    }

    /** Opening the app with sync on: one round soon, at most every 5 minutes (device pass finding 7). */
    private val foreground = ForegroundRound(
        now = System::currentTimeMillis,
        syncOn = { screenTime.syncOn() },
        kick = { ScreenTimeService.syncSoonFresh(app) },
    )

    val controller = AppController(
        scope = viewModelScope,
        dispatcher = Dispatchers.IO,
        onboarding = Onboarding(screenTime.secrets, Build.VERSION.SDK_INT, reminders, zone = { java.time.ZoneId.systemDefault().id }, reminds = !Device.isTv(app)),
        screenTime = screenTime,
        tabsData = AndroidTabsData(app, screenTime, reminders),
        // either way (a failed turn-on is off again), a main app that was handed over hears it at once
        turnOnSync = { try { screenTime.everyday.turnOn() } finally { screenTime.syncChangedSoon() } },
        turnOffSync = { try { screenTime.everyday.turnOff() } finally { screenTime.syncChangedSoon() } },
        account = account,
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        signInAvailable = BuildConfig.ACCOUNTS_URL.isNotBlank() && !Device.isTv(app),
        resetNotice = screenTime.historyReset,
        unlinkedNotice = UnlinkedNotice(screenTime::store),
        // a delete or erase that went through clears the reminder notifications and sets the alarm again itself
        // (EverydayRunner's `erased`, wired in ScreenTimeService)
        deleteEverything = {
            try {
                screenTime.everyday.deleteEverything()
            } finally {
                screenTime.syncChangedSoon() // unlinked elsewhere, the erase turned sync off: a handed-over main app hears it
            }
        },
        cameToFront = foreground::cameToFront,
        deleteLocal = { screenTime.everyday.deleteLocal() },
    )

    init {
        controller.start()
        ScreenTimeService.schedule(app)
        // this app's sign-in redirect on only while its own sign-in is under way (the Keystore and a bind: off main)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                screenTime.tidySignIn()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "sign-in redirect not tidied", e)
            }
        }
    }

    override fun onCleared() {
        controller.close()
        super.onCleared()
    }

    private companion object {
        const val TAG = "MyDigitalWellBeing"
    }
}
