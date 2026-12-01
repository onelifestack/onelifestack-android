package com.onelifestack.android.ui

import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.onelifestack.android.BuildConfig
import com.onelifestack.android.account.SecretStore
import com.onelifestack.android.account.WordList
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomReminderStore
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.ReminderStore
import com.onelifestack.android.usage.ScreenTimeService
import com.onelifestack.android.net.Http
import com.onelifestack.android.net.OlsApi
import com.onelifestack.android.net.ServerClock
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Builds [AppController] with the Android pieces and keeps it across rotation. All behaviour lives there. */
class AppModel(app: Application) : AndroidViewModel(app) {
    private val secrets = SecretStore(app)

    /**
     * The local reminders, in the encrypted database, opened only when onboarding stores the starters. Looked up on
     * every call, never kept: after an account leaves, the database is a new one.
     */
    private val reminders = object : ReminderStore {
        private fun store() = RoomReminderStore(LocalDb.get(app, secrets))
        override fun put(reminders: List<Reminder>) = store().put(reminders)
        override fun all() = store().all()
    }

    val screenTime = ScreenTimeService.get(app)

    val controller = AppController(
        api = OlsApi(
            Http(
                BuildConfig.SERVER_URL,
                OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(),
                ServerClock(SystemClock::elapsedRealtime),
            ),
        ),
        secrets = secrets,
        name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80),
        wordList = { WordList.english(app.assets.open(WordList.ASSET).bufferedReader().use { it.readText() }) },
        elapsedMs = SystemClock::elapsedRealtime,
        scope = viewModelScope,
        dispatcher = Dispatchers.IO,
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
        onboarding = Onboarding(secrets, Build.VERSION.SDK_INT, reminders),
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
