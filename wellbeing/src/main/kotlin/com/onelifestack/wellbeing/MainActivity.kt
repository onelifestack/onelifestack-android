package com.onelifestack.wellbeing

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.onelifestack.account.AccountClient
import com.onelifestack.account.SignIn
import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.ui.AppModel
import com.onelifestack.wellbeing.ui.AppScreens
import com.onelifestack.wellbeing.ui.Theme
import com.onelifestack.wellbeing.ui.Device
import com.onelifestack.wellbeing.ui.OnTv
import com.onelifestack.wellbeing.ui.ThemeChoice
import com.onelifestack.wellbeing.ui.openUsageAccess
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppModel by viewModels()
    private val model get() = vm.controller

    /** Edge to edge with transparent bars; icons dark on light, light on dark, so they stay readable. */
    private fun applyBars(dark: Boolean) {
        val clear = android.graphics.Color.TRANSPARENT
        val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    /** The phone's own night mode (read only when Appearance is "Same as phone"). */
    private fun systemDark() =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Debug builds log any disk read or write on the main thread, next to LocalDb.get's own check.
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().penaltyLog().build(),
            )
        }
        Device.measure(resources.configuration.smallestScreenWidthDp, Device.isTv(this))
        // light unless dark was chosen; the bars follow the choice, not the phone's own night mode
        ThemeChoice.load(this)
        applyBars(ThemeChoice.isDark(ThemeChoice.mode.value, systemDark()))
        lifecycleScope.launch { ThemeChoice.mode.collect { applyBars(ThemeChoice.isDark(it, systemDark())) } }
        // system pages the controller asks for, only after the screen that explains them
        lifecycleScope.launch {
            model.launches.collect { l ->
                when (l) {
                    AppController.Launch.USAGE_ACCESS_SETTINGS -> openUsageAccess(this@MainActivity)
                    AppController.Launch.MAIN_APP -> openMainApp()
                }
            }
        }
        // this app's own sign-in (no main app): the accounts page in the browser (a Custom Tab where it has them)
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
            val mode by ThemeChoice.mode.collectAsStateWithLifecycle()
            MaterialTheme(Theme.colors(ThemeChoice.isDark(mode, isSystemInDarkTheme())), shapes = Theme.shapes) {
                Scaffold(contentWindowInsets = WindowInsets.systemBars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)) { inner ->
                    val screen by model.screen.collectAsStateWithLifecycle()
                    OnTv { Box(Modifier.padding(inner)) { AppScreens(model, screen) } }
                }
            }
        }
    }

    // Back from system settings: Usage Access may have been turned on meanwhile; back from the main app: signed in
    // there meanwhile (AppController.onStart).
    override fun onStart() {
        super.onStart()
        model.onStart()
    }

    // Resumed without a stop (a dialog, another window): Settings reads a not-known account again (AppController.onResume).
    override fun onResume() {
        super.onResume()
        model.onResume()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeRedirect(intent)
    }

    /**
     * The sign-in page's redirect, forwarded by [com.onelifestack.wellbeing.account.SignInRedirectActivity]. Taken
     * once: the data is cleared so a recreated activity doesn't complete it twice.
     */
    private fun takeRedirect(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme != SignIn.REDIRECT_URI.substringBefore(':')) return
        i.data = null
        model.browserReturned(data.toString())
    }

    /**
     * "Sign in" / "Open OneLifeStack" with the main app holding the sign-in: it opens. Gone meanwhile (removed, or
     * mid-update): never a dead button; Settings says so and reads the account again ([AppController.mainAppMissing]).
     */
    private fun openMainApp() {
        val i = packageManager.getLaunchIntentForPackage(AccountClient.HOLDER_PACKAGE)
        if (i == null) {
            model.mainAppMissing()
            return
        }
        try {
            startActivity(i)
        } catch (_: ActivityNotFoundException) {
            model.mainAppMissing()
        }
    }
}
