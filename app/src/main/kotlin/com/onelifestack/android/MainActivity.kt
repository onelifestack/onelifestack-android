package com.onelifestack.android

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import com.onelifestack.account.SignIn
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import com.onelifestack.android.ui.ThemeChoice
import com.onelifestack.android.ui.screenLockIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val vm: AppModel by viewModels()
    private val model get() = vm.controller

    /**
     * Settings → App lock: the content stays hidden until this phone's screen lock is confirmed. It starts covered
     * ([AppLock.Gate.CHECKING]) so nothing shows before the Keystore read says whether the lock is on.
     */
    private var gate by mutableStateOf(AppLock.Gate.FIRST)

    private val confirm = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            vm.unlockedAt = SystemClock.elapsedRealtime()
            moveGate(AppLock.Gate.OPEN)
        }
    }

    /** Every gate change goes through here: the ViewModel keeps the gate for an activity recreated after this one. */
    private fun moveGate(g: AppLock.Gate) {
        gate = g
        vm.lockHeld = g
    }

    private fun deviceSecure() = getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** FLAG_SECURE while App lock is on: Recents shows no thumbnail of Home (screenshots are blocked too). */
    private fun applySecure(on: Boolean) {
        if (AppLock.secureWindow(on, deviceSecure())) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    /** Edge to edge with transparent bars; icons dark on light, light on dark, so they stay readable. */
    private fun applyBars(dark: Boolean) {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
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
        // light unless dark was chosen; the bars follow the choice, not the phone's own night mode
        ThemeChoice.load(this)
        applyBars(ThemeChoice.dark.value)
        lifecycleScope.launch { ThemeChoice.dark.collect(::applyBars) }
        // the last known setting at once (kept across rotation); the read in onStart and Settings keep it current
        vm.appLockOn.value?.let(::applySecure)
        lifecycleScope.launch {
            vm.appLockOn.collect { on -> if (on != null) applySecure(on) }
        }
        // phase 1b: Sign in opens the accounts page in the browser (a Custom Tab where the browser has them)
        lifecycleScope.launch {
            model.browserLaunch.collect { i ->
                try {
                    startActivity(i as Intent)
                } catch (_: ActivityNotFoundException) {
                    model.browserMissing()
                }
            }
        }
        // a recreated activity (after process death) or a launch from Recents gets the old redirect again: not taken
        val fresh = savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
        if (fresh) takeRedirect(intent)
        setContent {
            MaterialTheme(Theme.colors(ThemeChoice.dark.collectAsStateWithLifecycle().value)) {
                Scaffold { inner ->
                    val screen by model.screen.collectAsStateWithLifecycle()
                    androidx.compose.foundation.layout.Box(Modifier.padding(inner)) {
                        when (gate) {
                            AppLock.Gate.CHECKING -> Page {} // a blank cover for the moment the setting takes to read
                            AppLock.Gate.LOCKED -> Page {
                                Title("OneLifeStack is locked")
                                Body("Unlock with this phone's screen lock.")
                                Primary("Unlock", onClick = ::askToUnlock)
                            }
                            AppLock.Gate.OPEN -> AppScreens(model, screen)
                        }
                    }
                }
            }
        }
    }

    private fun askToUnlock() {
        val i = screenLockIntent(this, "Unlock OneLifeStack", "Confirm it's you")
        if (i == null) { // the screen lock was removed meanwhile: nothing to ask for
            moveGate(AppLock.Gate.OPEN)
            return
        }
        confirm.launch(i)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRedirect(intent)
    }

    /**
     * The sign-in page's redirect, forwarded by [SignInRedirectActivity]. Taken once: the data is cleared so a
     * recreated activity doesn't complete it twice.
     */
    private fun takeRedirect(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != SignIn.REDIRECT_URI.substringBefore(':')) return
        i.data = null
        model.browserReturned(data.toString())
    }

    // Back from the browser without a redirect: the sign-in screen stops waiting (AppController.onStart).
    override fun onStart() {
        super.onStart()
        model.onStart()
        // known off (read or set earlier in this process): never covered, so the screens keep their unsaved fields
        // recreated (a rotation or theme change) while the confirm covered it or during the read: starts from the gate
        // the ViewModel held, so the seconds-old stoppedAt can't open it (PR #21 review, minor 2)
        moveGate(AppLock.onStart(gate, vm.appLockOn.value, deviceSecure(), vm.unlockedAt, vm.stoppedAt, SystemClock.elapsedRealtime(), vm.lockHeld))
        lifecycleScope.launch {
            // the Keystore: off the main thread. A failed read keeps it locked if the lock could be on (never opens it)
            val on = withContext(Dispatchers.IO) { runCatching { vm.appLock() }.getOrDefault(gate != AppLock.Gate.OPEN) }
            vm.appLockOn.value = on
            val was = gate
            moveGate(AppLock.afterRead(was, on, deviceSecure(), vm.unlockedAt, vm.stoppedAt, SystemClock.elapsedRealtime(), vm.lockHeld))
            if (gate == AppLock.Gate.LOCKED && was != AppLock.Gate.LOCKED) askToUnlock()
        }
    }

    override fun onStop() {
        if (!isChangingConfigurations) vm.stoppedAt = SystemClock.elapsedRealtime()
        super.onStop()
    }
}
