package com.onelifestack.android.account

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.onelifestack.android.MainActivity

/**
 * The accounts page's redirect (`com.onelifestack.app:/oauth2redirect?code=…&state=…`), phase 1b. It only forwards
 * the URI to [MainActivity], which is brought back over the browser tab (the tab closes) and completes the sign-in;
 * the `state` check there refuses a redirect this phone didn't ask for. No UI of its own.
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
