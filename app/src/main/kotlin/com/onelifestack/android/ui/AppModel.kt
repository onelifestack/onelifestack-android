package com.onelifestack.android.ui

import android.app.Application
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

    val controller = AppController(
        api = screenTime.api,
        secrets = secrets,
        name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80),
        elapsedMs = SystemClock::elapsedRealtime,
        scope = viewModelScope,
        dispatcher = Dispatchers.IO,
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        onboarding = Onboarding(secrets, Build.VERSION.SDK_INT, reminders, zone = { java.time.ZoneId.systemDefault().id }),
        screenTime = screenTime,
        onAccountGone = { ScreenTimeService.reset(app) },
    )

    init {
        controller.retryStart()
        ScreenTimeService.schedule(app)
    }

    override fun onCleared() = controller.clear()

    private companion object {
        const val TAG = "OneLifeStack"
    }
}
