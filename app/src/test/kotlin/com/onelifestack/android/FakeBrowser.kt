package com.onelifestack.android

import com.onelifestack.account.AccountState
import com.onelifestack.account.SignInFailed
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.ui.AppController
import com.onelifestack.android.ui.BrowserSignIn

/**
 * The accounts pages in the browser, over [FakeServerApi] (phase 1b): the person signs in as [email] (the account is
 * made if it is new), and the session's token is stored where the real [com.onelifestack.account.SignIn] stores it.
 * [answer] replaces that: a decline, a refusal, no network.
 */
class FakeBrowser(private val server: FakeServerApi, private val secrets: Secrets) : BrowserSignIn {
    var email = "a@b.c"
    var answer: (suspend () -> AccountState)? = null
    var prepared = 0
        private set
    val discarded = mutableListOf<String?>()

    /** A request is out (kept across process death in the real one). */
    var pending = false

    override suspend fun prepare(): Any {
        prepared++
        pending = true
        return LAUNCH
    }

    override suspend fun pending(): Boolean = pending

    /** Holds the code exchange until completed (a slow network), so a test can act mid-exchange. */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** Redirects taken to the code exchange. */
    var completed = 0
        private set

    override suspend fun complete(redirect: String): AccountState {
        if (!pending) throw SignInFailed(SignInFailed.NONE_PENDING) // as the real one: nothing was asked
        completed++
        gate?.await()
        pending = false
        answer?.let { return it() }
        val r = server.mint(email)
        secrets.putAll(mapOf(Secrets.ACCESS to r.token.encodeToByteArray()))
        secrets.remove(Secrets.UNLINKED) // as the real TokenHolder: a new sign-in clears the stored unlink reason
        return AccountState.SignedIn(r.user.id, email)
    }

    override suspend fun discard() {
        pending = false
        val t = secrets.getString(Secrets.ACCESS)
        discarded += t
        t?.let { server.endSession(it) }
        // as the real TokenHolder's discard (not unlinked): the stored unlink reason goes too
        secrets.remove(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL, Secrets.PENDING_SIGN_IN, Secrets.UNLINKED)
    }

    companion object {
        const val LAUNCH = "the sign-in page"
        const val REDIRECT = "com.onelifestack.app:/oauth2redirect?code=c&state=s"
        val declined: suspend () -> AccountState = { AccountState.SignedOut }
        fun refused(code: String = "invalid_grant"): suspend () -> AccountState = { throw SignInFailed(code) }
        val offline: suspend () -> AccountState = { throw java.io.IOException("offline") }
    }
}

/** Sign in from the screen showing (Welcome, or "Sign in again") as [FakeBrowser.email]; the caller runs the scheduler. */
fun AppController.browserSignIn() {
    signInWithBrowser()
    browserReturned(FakeBrowser.REDIRECT)
}
