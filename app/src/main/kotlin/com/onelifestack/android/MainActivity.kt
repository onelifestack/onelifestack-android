package com.onelifestack.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.onelifestack.android.ui.AppModel
import com.onelifestack.android.ui.AppScreens
import com.onelifestack.android.ui.Screen

class MainActivity : ComponentActivity() {
    private val vm: AppModel by viewModels()
    private val model get() = vm.controller

    override fun onCreate(savedInstanceState: Bundle?) {
        // The sprout stays up until the stored sign-in has been read (Keystore, off the main thread).
        installSplashScreen().setKeepOnScreenCondition { model.screen.value == Screen.Loading }
        super.onCreate(savedInstanceState)
        // Debug builds log any disk read or write on the main thread (PR #18 review follow-up 4), next to
        // LocalDb.get's own check, so a device run shows a caller that slips without crashing on first open.
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyLog().build(),
            )
        }
        enableEdgeToEdge()
        setContent {
            MaterialTheme(if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Scaffold { inner ->
                    val screen by model.screen.collectAsStateWithLifecycle()
                    androidx.compose.foundation.layout.Box(Modifier.padding(inner)) { AppScreens(model, screen) }
                }
            }
        }
    }

    // A pairing code stops rotating and polling in the background and comes back fresh (AppController.onStop).
    override fun onStart() {
        super.onStart()
        model.onStart()
    }

    override fun onStop() {
        model.onStop(changingConfigurations = isChangingConfigurations)
        super.onStop()
    }
}
