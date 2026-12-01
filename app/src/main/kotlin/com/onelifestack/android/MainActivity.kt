package com.onelifestack.android

import android.app.KeyguardManager
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.onelifestack.android.ui.AppLock
import com.onelifestack.android.ui.AppModel
import com.onelifestack.android.ui.AppScreens
import com.onelifestack.android.ui.Body
import com.onelifestack.android.ui.Page
import com.onelifestack.android.ui.Primary
import com.onelifestack.android.ui.Screen
import com.onelifestack.android.ui.Title
import com.onelifestack.android.ui.Theme
import com.onelifestack.android.ui.screenLockIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm: AppModel by viewModels()
    private val model get() = vm.controller

    /** Settings → App lock: the content stays hidden until this phone's screen lock is confirmed. */
    private var locked by mutableStateOf(false)

    private val confirm = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            vm.unlockedAt = SystemClock.elapsedRealtime()
            locked = false
        }
    }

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
            MaterialTheme(Theme.colors(isSystemInDarkTheme())) {
                Scaffold { inner ->
                    val screen by model.screen.collectAsStateWithLifecycle()
                    androidx.compose.foundation.layout.Box(Modifier.padding(inner)) {
                        if (locked) {
                            Page {
                                Title("OneLifeStack is locked")
                                Body("Unlock with this phone's screen lock.")
                                Primary("Unlock", onClick = ::askToUnlock)
                            }
                        } else {
                            AppScreens(model, screen)
                        }
                    }
                }
            }
        }
    }

    private fun askToUnlock() {
        val i = screenLockIntent(this, "Unlock OneLifeStack", "Confirm it's you")
        if (i == null) { // the screen lock was removed meanwhile: nothing to ask for
            locked = false
            return
        }
        confirm.launch(i)
    }

    // A pairing code stops rotating and polling in the background and comes back fresh (AppController.onStart).
    override fun onStart() {
        super.onStart()
        model.onStart()
        lifecycleScope.launch {
            val on = withContext(Dispatchers.IO) { runCatching { vm.appLock() }.getOrDefault(false) } // the Keystore
            val secure = getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
            if (AppLock.needsUnlock(on, secure, vm.unlockedAt, vm.stoppedAt, SystemClock.elapsedRealtime())) {
                if (!locked) {
                    locked = true
                    askToUnlock()
                }
            }
        }
    }

    override fun onStop() {
        model.onStop(changingConfigurations = isChangingConfigurations)
        if (!isChangingConfigurations) vm.stoppedAt = SystemClock.elapsedRealtime()
        super.onStop()
    }
}
