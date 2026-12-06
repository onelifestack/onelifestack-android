package com.onelifestack.wellbeing.ui

import android.app.Application
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.Dispatchers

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
        // an edit re-arms the next reminder check soon (the job runs a check after its read)
        changed = { ScreenTimeService.checkSoon(app) },
    )

    val controller = AppController(
        scope = viewModelScope,
        dispatcher = Dispatchers.IO,
        onboarding = Onboarding(screenTime.secrets, Build.VERSION.SDK_INT, reminders, zone = { java.time.ZoneId.systemDefault().id }),
        screenTime = screenTime,
        tabsData = AndroidTabsData(app, screenTime, reminders),
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        resetNotice = screenTime.historyReset,
    )

    init {
        controller.start()
        ScreenTimeService.schedule(app)
    }

    private companion object {
        const val TAG = "MyDigitalWellBeing"
    }
}
