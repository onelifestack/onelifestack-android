package com.onelifestack.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * The phone's sign-in: the access token (15 minutes) and the refresh token (365 days, rotated on every use) in
 * [Secrets]. **One per process**: the app, its jobs and [AccountService] (other OneLifeStack apps) share it, since a
 * rotated-out refresh token sent again ends the whole sign-in on the server.
 *
 * - Refreshes are serialised: one `refresh_token` request in flight, every other caller waits for it and then takes
 *   its result.
 * - The new refresh token is stored (with the access token, in one write) before the access token is handed out.
 * - Only a refusal ([TokenRefused]) signs out; a network failure or a server error keeps every token.
 * - A token without a refresh token (an old device token from `POST /api/auth/token`) is handed out as it is.
 */
class TokenHolder(
    private val secrets: Secrets,
    private val tokenEndpoint: () -> TokenEndpoint,
    private val now: () -> Long = System::currentTimeMillis,
    /** `DELETE /api/auth/session` with the access token: ends this phone's session and its refresh token. */
    private val endSession: suspend (String) -> Unit = {},
) {
    private val lock = Mutex()
    private val _state = MutableStateFlow(read())

    /** Who is signed in; every bound app hears a sign-out through it ([AccountService]). */
    val state: StateFlow<AccountState> = _state

    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(AccountState) -> Unit>()

    /** Called on the changing thread with each new [state] (for [AccountService], which has no coroutine scope). */
    fun onChange(listener: (AccountState) -> Unit) { listeners += listener }

    fun removeOnChange(listener: (AccountState) -> Unit) { listeners -= listener }

    private fun publish(s: AccountState) {
        val before = _state.value
        _state.value = s
        if (before != s) listeners.forEach { runCatching { it(s) } }
    }

    internal fun endpoint(): TokenEndpoint = tokenEndpoint()

    /**
     * An access token with at least a minute left, refreshed if needed; null when signed out (nothing stored, or the
     * server refused the refresh token). An `IOException` when it ran out and the accounts host can't be reached.
     * Off the main thread (the Keystore).
     */
    suspend fun accessToken(): String? {
        current()?.let { if (fresh(it)) return it.access }
        return lock.withLock {
            val c = current() ?: return@withLock null
            if (fresh(c)) return@withLock c.access // another caller refreshed while this one waited
            if (c.refresh == null) return@withLock c.access
            try {
                refreshLocked(c.refresh)
            } catch (e: IOException) {
                if (c.until != null && c.until > now()) c.access else throw e
            }
        }
    }

    /**
     * For a caller that read a token a while ago (a sync round, a screen held open): this phone's current access
     * token, refreshed if needed, when [token] is it or one it replaced in this process; anything else (a pairing's
     * token) as it is. An `IOException` as [accessToken].
     */
    suspend fun freshFor(token: String): String {
        val c = current() ?: return token
        if (token != c.access && token !in retired) return token
        return accessToken() ?: token
    }

    /** Access tokens this process replaced (the last few), so a stale copy still maps to the current one. */
    private val retired = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    /**
     * The API answered 401 to [failed]. If it is still the current token, refresh once; otherwise another caller
     * already did: take theirs. Null: signed out, or nothing to refresh with (the 401 stands).
     */
    suspend fun renew(failed: String): String? = lock.withLock {
        val c = current() ?: return@withLock null
        if (c.access != failed) return@withLock if (failed in retired) c.access else null
        refreshLocked(c.refresh ?: return@withLock null)
    }

    /**
     * Server first (`DELETE /api/auth/session` ends this session and its refresh token), then the local discard.
     * Offline it discards anyway; the session then stays listed until ended from the account's devices page.
     */
    suspend fun signOut() {
        val token = try {
            accessToken()
        } catch (e: IOException) {
            current()?.access
        }
        if (token != null) {
            try {
                endSession(token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // signed out here anyway
            }
        }
        lock.withLock { discard() }
    }

    /** Keeps a new set of tokens (all in one write) and says who is signed in. */
    internal fun store(t: Tokens): AccountState {
        runCatching { secrets.getString(Secrets.ACCESS) }.getOrNull()?.let { old ->
            synchronized(retired) {
                retired += old
                while (retired.size > 8) retired.remove(retired.first())
            }
        }
        val values = mutableMapOf(
            Secrets.ACCESS to t.access.encodeToByteArray(),
            Secrets.ACCESS_UNTIL to (now() + t.expiresInSec * 1000).toString().encodeToByteArray(),
        )
        t.refresh?.let { values[Secrets.REFRESH] = it.encodeToByteArray() }
        secrets.putAll(values)
        return read().also { publish(it) }
    }

    /** The tokens were changed or removed by someone else in this process (the app's own sign-out, a wipe). */
    fun reload(): AccountState = read().also { publish(it) }

    /**
     * Not cancellable: once sent, the server may already have rotated the refresh token, so its answer is waited for
     * and stored even if the caller went away (Back, a tab change, a stopped job). Otherwise the next refresh would
     * send the rotated-out token and the server would end the whole sign-in.
     */
    private suspend fun refreshLocked(refresh: String): String? = withContext(NonCancellable) {
        try {
            val t = endpoint().refresh(refresh)
            // a refresh without a new refresh token keeps the old one (the server rotates, so this is only defensive)
            store(t)
            t.access
        } catch (e: TokenRefused) {
            discard()
            null
        }
    }

    private fun discard() {
        secrets.remove(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL, Secrets.PENDING_SIGN_IN)
        publish(AccountState.SignedOut)
    }

    private class Current(val access: String, val refresh: String?, val until: Long?)

    /** The stored tokens; [state] follows them (the app also writes them: an old sign-in, a wipe). */
    private fun current(): Current? {
        val access = secrets.getString(Secrets.ACCESS)
        if ((access == null) != (_state.value == AccountState.SignedOut)) publish(read())
        if (access == null) return null
        return Current(access, secrets.getString(Secrets.REFRESH), secrets.getString(Secrets.ACCESS_UNTIL)?.toLongOrNull())
    }

    private fun fresh(c: Current) = c.until == null || c.until - now() >= MARGIN_MS

    private fun read(): AccountState {
        val access = runCatching { secrets.getString(Secrets.ACCESS) }.getOrNull() ?: return AccountState.SignedOut
        val email = runCatching { secrets.getString(Secrets.EMAIL) }.getOrNull().orEmpty()
        return AccountState.SignedIn(subjectOf(access) ?: runCatching { secrets.getString(Secrets.USER_ID) }.getOrNull() ?: "", email)
    }

    private companion object {
        /** Refreshed when less than this is left, so a call never starts with a token about to run out. */
        const val MARGIN_MS = 60_000L
    }
}
