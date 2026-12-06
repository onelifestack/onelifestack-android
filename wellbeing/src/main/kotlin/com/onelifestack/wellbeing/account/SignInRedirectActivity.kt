package com.onelifestack.wellbeing.account

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import com.onelifestack.wellbeing.MainActivity

/**
 * The accounts page's redirect for this app's own sign-in, made only when the main app is absent. The server knows one
 * redirect for Android, `com.onelifestack.app:/oauth2redirect` (the main app's), so this activity claims that scheme
 * too, but it is off in the manifest and switched on ([OwnRedirect]) only while this app's own sign-in is under way
 * with the main app absent: the main app's redirect never gets a second claimant. It only forwards the URI to
 * [MainActivity], which completes the sign-in; the `state` check there refuses a redirect this phone didn't ask for.
 */
class SignInRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { uri ->
            startActivity(
                Intent(this, MainActivity::class.java)
                    .setData(uri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
        }
        finish()
    }
}

/**
 * Switches [SignInRedirectActivity] on, or back to the manifest's off (the system keeps the setting across restarts;
 * this app's own component only).
 */
object OwnRedirect {
    fun set(context: Context, on: Boolean) {
        val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, SignInRedirectActivity::class.java), state, PackageManager.DONT_KILL_APP,
        )
    }
}
