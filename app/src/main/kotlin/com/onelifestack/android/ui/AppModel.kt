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
import com.onelifestack.android.net.Http
import com.onelifestack.android.net.OlsApi
import com.onelifestack.android.net.ServerClock
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Builds [AppController] with the Android pieces and keeps it across rotation. All behaviour lives there. */
class AppModel(app: Application) : AndroidViewModel(app) {
    val controller = AppController(
        api = OlsApi(
            Http(
                BuildConfig.SERVER_URL,
                OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build(),
                ServerClock(SystemClock::elapsedRealtime),
            ),
        ),
        secrets = SecretStore(app),
        name = "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(80),
        wordList = { WordList.english(app.assets.open(WordList.ASSET).bufferedReader().use { it.readText() }) },
        elapsedMs = SystemClock::elapsedRealtime,
        scope = viewModelScope,
        dispatcher = Dispatchers.IO,
        log = { msg, e -> if (e == null) Log.i(TAG, msg) else Log.w(TAG, msg, e) },
    )

    init {
        controller.retryStart()
    }

    override fun onCleared() = controller.clear()

    private companion object {
        const val TAG = "OneLifeStack"
    }
}
