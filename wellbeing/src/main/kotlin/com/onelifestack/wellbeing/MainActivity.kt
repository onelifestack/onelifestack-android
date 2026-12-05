package com.onelifestack.wellbeing

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.ui.AppModel
import com.onelifestack.wellbeing.ui.AppScreens
import com.onelifestack.wellbeing.ui.Theme
import com.onelifestack.wellbeing.ui.openUsageAccess
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppModel by viewModels()
    private val model get() = vm.controller

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug builds log any disk read or write on the main thread, next to LocalDb.get's own check.
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyLog().build(),
            )
        }
        enableEdgeToEdge()
        // system pages the controller asks for, only after the screen that explains them
        lifecycleScope.launch {
            model.launches.collect { l ->
                when (l) {
                    AppController.Launch.USAGE_ACCESS_SETTINGS -> openUsageAccess(this@MainActivity)
                }
            }
        }
        setContent {
            MaterialTheme(Theme.colors(isSystemInDarkTheme())) {
                Scaffold { inner ->
                    val screen by model.screen.collectAsStateWithLifecycle()
                    Box(Modifier.padding(inner)) { AppScreens(model, screen) }
                }
            }
        }
    }

    // Back from system settings: Usage Access may have been turned on meanwhile (AppController.onStart).
    override fun onStart() {
        super.onStart()
        model.onStart()
    }
}
