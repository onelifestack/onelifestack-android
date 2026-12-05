package com.onelifestack.android.ui

import com.onelifestack.account.AccountState

/**
 * The browser sign-in (phase 1b), as the controller needs it: pure, so the JVM tests drive it with a fake. The app's
 * is [com.onelifestack.account.SignIn] over the process's token holder.
 */
interface BrowserSignIn {
    /** Keeps the request (state, verifier) and gives what the activity starts: an `Intent` for the browser. */
    suspend fun prepare(): Any

    /** A request is out (kept across process death): only then is a redirect this phone's to complete. */
    suspend fun pending(): Boolean

    /**
     * The redirect (its URI as text). Signed in: the tokens are stored (`Secrets.ACCESS`). `SignedOut`: the person
     * declined. Throws `SignInFailed` (refused, someone else's redirect) or an `IOException` (offline).
     */
    suspend fun complete(redirect: String): AccountState

    /** Ends a sign-in this phone won't keep (server first, then its tokens go). */
    suspend fun discard()
}
