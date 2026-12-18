package com.onelifestack.account

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** A browser sign-in that can't finish: [code] is the server's `error`, or one of the codes below. */
class SignInFailed(val code: String) : Exception(code) {
    companion object {
        /** A redirect with another `state` than the one this phone sent: someone else's, refused. */
        const val STATE_MISMATCH = "state_mismatch"

        /** A redirect when no sign-in is under way here (already finished, or never started). */
        const val NONE_PENDING = "none_pending"

        /** The request was made more than [Pending.TTL_MS] ago: the person signs in again. */
        const val EXPIRED = "expired"
        const val NO_CODE = "no_code"
    }
}

/**
 * The request sent to the browser, kept in [Secrets] so it survives the process dying meanwhile. It lives [TTL_MS]
 * from [at] (this phone's clock, ms): an older one, one dated in the future by more than that, or one without a time
 * (the first phase 1b build) is expired.
 */
internal class Pending(val state: String, val verifier: String, val at: Long) {
    fun write(secrets: Secrets) = secrets.putAll(
        mapOf(Secrets.PENDING_SIGN_IN to JSONObject().put("state", state).put("verifier", verifier).put("at", at).toString().encodeToByteArray()),
    )

    companion object {
        /** A sign-in left in the browser longer than this starts again. */
        const val TTL_MS = 15 * 60_000L

        /** The request if one is kept and still live at [now]; null otherwise. */
        fun read(secrets: Secrets, now: Long): Pending? {
            val o = secrets.getString(Secrets.PENDING_SIGN_IN)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
            val at = o.optLong("at", -1)
            if (at < 0 || now - at > TTL_MS || at - now > TTL_MS) return null
            return Pending(o.optString("state").ifEmpty { return null }, o.optString("verifier").ifEmpty { return null }, at)
        }
    }
}

/**
 * Sign in with the OneLifeStack account in the browser: OAuth 2.0 authorization code with PKCE (S256), client
 * `ols-android`, redirect `com.onelifestack.app:/oauth2redirect` (spec 4.1). No library: the request is a URL and the
 * answer a form post ([TokenEndpoint]).
 *
 * [intent] keeps the state and verifier in [Secrets] before the browser opens, so a redirect that arrives after the
 * process died still finishes ([complete] in a new process). The tokens go to [tokens], the one holder per process.
 */
class SignIn(
    private val secrets: Secrets,
    private val discovery: suspend () -> Endpoints,
    private val tokens: TokenHolder,
    private val deviceName: String,
    private val redirectUri: String = REDIRECT_URI,
    private val clientId: String = CLIENT_ID,
    private val random: SecureRandom = SecureRandom(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * The browser's intent: a Custom Tab where the browser has them (the session extra), else the browser itself.
     * Off the main thread (discovery and the Keystore).
     */
    suspend fun intent(): Intent {
        val e = discovery()
        val p = Pending(state = token(16), verifier = token(32), at = now())
        p.write(secrets)
        val uri = Uri.parse(e.authorization).buildUpon()
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("redirect_uri", redirectUri)
            .appendQueryParameter("scope", "openid profile")
            .appendQueryParameter("state", p.state)
            .appendQueryParameter("code_challenge", challenge(p.verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("device_name", deviceName.take(80))
            .build()
        return Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .putExtras(Bundle().apply { putBinder(CUSTOM_TABS_SESSION, null) })
    }

    /**
     * True while a request is kept (the browser may still come back), expired or not: a redirect for an expired one
     * is then said as such by [complete] rather than ignored.
     */
    fun pending(): Boolean = secrets.get(Secrets.PENDING_SIGN_IN) != null

    /** The person gave up on the browser (Back on the sign-in screen): a late redirect is then refused. */
    fun cancel() = secrets.remove(Secrets.PENDING_SIGN_IN)

    /**
     * The redirect. `access_denied` (the person declined) is [AccountState.SignedOut]; any other server error, a
     * refused code, a state that isn't ours, or a request older than 15 minutes ([SignInFailed.EXPIRED]: no code is
     * traded) is [SignInFailed]. A network failure throws an `IOException`; the redirect itself is not kept, so the
     * person signs in again (the request stays until it expires, so a redirect the system delivers again still
     * matches it). Off the main thread.
     */
    suspend fun complete(result: Intent): AccountState = complete(result.data ?: throw SignInFailed(SignInFailed.NO_CODE))

    suspend fun complete(uri: Uri): AccountState {
        val p = Pending.read(secrets, now()) ?: run {
            if (!pending()) throw SignInFailed(SignInFailed.NONE_PENDING)
            cancel()
            throw SignInFailed(SignInFailed.EXPIRED)
        }
        // a redirect for another request (or forged by another app) never touches this one
        if (uri.getQueryParameter("state") != p.state) throw SignInFailed(SignInFailed.STATE_MISMATCH)
        uri.getQueryParameter("error")?.let { err ->
            cancel()
            if (err == "access_denied") return AccountState.SignedOut
            throw SignInFailed(err)
        }
        val code = uri.getQueryParameter("code")?.ifEmpty { null } ?: run {
            cancel()
            throw SignInFailed(SignInFailed.NO_CODE)
        }
        // a code is good once: its tokens are stored even if the caller goes away meanwhile
        return kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            val t = try {
                tokens.endpoint().exchange(code, p.verifier, redirectUri)
            } catch (e: TokenRefused) {
                cancel()
                throw SignInFailed(e.error)
            }
            // before the store publishes the sign-in, so the card never reads a stale email; display only, so a
            // failed write never fails the sign-in, and an exchange without an email never erases the one kept
            t.email?.let { e -> runCatching { secrets.putAll(mapOf(Secrets.EMAIL to e.encodeToByteArray())) } }
            val state = tokens.store(t)
            cancel()
            state
        }
    }

    private fun token(bytes: Int): String = B64URL.encodeToString(ByteArray(bytes).also(random::nextBytes))

    companion object {
        const val CLIENT_ID = "ols-android"
        const val REDIRECT_URI = "com.onelifestack.app:/oauth2redirect"

        /** androidx.browser's `CustomTabsIntent.EXTRA_SESSION`: present (even null) asks for a Custom Tab. */
        const val CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION"

        private val B64URL = Base64.getUrlEncoder().withoutPadding()

        fun challenge(verifier: String): String =
            B64URL.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }
}
