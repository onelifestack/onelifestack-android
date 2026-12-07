package com.onelifestack.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
 * - A refresh that failed (offline, 429, 5xx) is not tried again before a cool-down (30 s, doubling up to 8 min):
 *   meanwhile a token with time left is handed out, else the call fails fast as offline. The server allows 60 calls
 *   per IP per 10 minutes on `/oauth2/token`.
 * - Every write to the tokens takes the refresh lock ([TokenLock]), so a refresh's older answer never lands over a
 *   newer sign-in or a sign-out.
 * - Building it reads nothing (it is built on the main thread; the Keystore is slow on some phones): [state] is
 *   [AccountState.SignedOut] until the first read ([load], or any token asked for), all off the main thread.
 */
class TokenHolder(
    private val secrets: Secrets,
    private val tokenEndpoint: () -> TokenEndpoint,
    private val now: () -> Long = System::currentTimeMillis,
    /** `DELETE /api/auth/session` with the access token: ends this phone's session and its refresh token. */
    private val endSession: suspend (String) -> Unit = {},
) : TokenLock {
    private val lock = Mutex()
    private val _state = MutableStateFlow<AccountState>(AccountState.SignedOut)

    /** Refresh failures in a row, and the time ([now]) before which none is tried again; under [lock]. */
    private var failures = 0
    private var coolUntil = 0L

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

    /** Reads the stored sign-in off the main thread and publishes it to [state]. */
    suspend fun load(): AccountState = withContext(Dispatchers.IO) { reload() }

    /** Runs [block] (a write to the tokens: a sign-in, a sign-out, a wipe) under the refresh lock. */
    override suspend fun <T> locked(block: () -> T): T = lock.withLock { block() }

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
            } catch (e: IOException) { // offline, or cooling down after a failure: the current one while it lasts
                if (c.until != null && c.until > now()) c.access else throw e
            }
        }
    }

    /**
     * [accessToken], but a sign-in that ended because this device was unlinked elsewhere ([unlinked]) is
     * [DeviceUnlinked] rather than null, so the app erases instead of only asking to sign in again.
     */
    suspend fun checkedAccessToken(): String? = accessToken() ?: if (unlinked()) throw DeviceUnlinked() else null

    /** [renew], with [checkedAccessToken]'s [DeviceUnlinked]. */
    suspend fun checkedRenew(failed: String): String? = renew(failed) ?: if (unlinked()) throw DeviceUnlinked() else null

    /**
     * The API itself answered 401 `device_unlinked` (no refresh was tried: none can help): this sign-in is over, as if
     * the refresh had been refused for that reason. Tokens dropped locally (the server already ended the session),
     * [unlinked] kept. Nothing stored: nothing to do.
     */
    suspend fun signOutUnlinked() {
        lock.withLock {
            if (runCatching { secrets.getString(Secrets.ACCESS) }.getOrNull() != null) discard(unlinked = true)
        }
    }

    /**
     * Another OneLifeStack app borrowing this sign-in ([AccountService]) was answered 401 `device_unlinked` for [token]:
     * as [signOutUnlinked], but only while [token] is still this holder's access token, so a late report never ends a
     * newer sign-in. True when it ended the sign-in.
     */
    suspend fun signOutUnlinked(token: String): Boolean = lock.withLock {
        val held = runCatching { secrets.getString(Secrets.ACCESS) }.getOrNull()
        if (held == null || held != token) return@withLock false
        discard(unlinked = true)
        true
    }

    /**
     * The last sign-in ended because this device was unlinked on another device or browser (the refresh was refused
     * with [TokenRefused.DEVICE_UNLINKED]), and nobody signed in or out since. Kept across restarts. Off the main thread.
     */
    fun unlinked(): Boolean = runCatching {
        secrets.getString(Secrets.UNLINKED) != null && secrets.getString(Secrets.ACCESS) == null
    }.getOrDefault(false)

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
     * already did: take theirs. Null: signed out, or nothing to refresh with (the 401 stands). An `IOException` when
     * the refresh can't be made now (offline, or cooling down after a failure). A trade-off: inside a cool-down a
     * session the server really ended is said as "can't reach" until the cool-down ends (at most 8 minutes).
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

    /** A new sign-in's tokens (the browser's code traded), under the refresh lock; says who is signed in. */
    internal suspend fun store(t: Tokens): AccountState = lock.withLock {
        failures = 0
        coolUntil = 0
        storeLocked(t)
    }

    /** Keeps a new set of tokens (all in one write). Under [lock]. Throws if the write failed. */
    private fun storeLocked(t: Tokens): AccountState {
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
        forgetUnlinked()
        return read().also { publish(it) }
    }

    /** A sign-in is held again (stored here, or written by another path of the app): an old unlink no longer counts. */
    private fun forgetUnlinked() {
        runCatching { if (secrets.get(Secrets.UNLINKED) != null) secrets.remove(Secrets.UNLINKED) }
    }

    /** The tokens were changed or removed by someone else in this process (the app's own sign-out, a wipe). */
    fun reload(): AccountState = read().also { publish(it) }

    /**
     * Not cancellable: once sent, the server may already have rotated the refresh token, so its answer is waited for
     * and stored even if the caller went away (Back, a tab change, a stopped job). Otherwise the next refresh would
     * send the rotated-out token and the server would end the whole sign-in.
     */
    private suspend fun refreshLocked(refresh: String): String? = withContext(NonCancellable) {
        val at = now()
        // inside the cool-down nothing is sent (a clock set back by more than the longest step ends it)
        if (at < coolUntil && coolUntil - at <= MAX_COOL_MS) throw IOException("token endpoint: cooling down")
        val t = try {
            endpoint().refresh(refresh)
        } catch (e: TokenRefused) {
            failures = 0
            coolUntil = 0
            discard(unlinked = e.error == TokenRefused.DEVICE_UNLINKED)
            return@withContext null
        } catch (e: IOException) {
            failures++
            coolUntil = now() + minOf(FIRST_COOL_MS shl minOf(failures - 1, 10), MAX_COOL_MS)
            throw e
        }
        failures = 0
        coolUntil = 0
        // wiped meanwhile without the lock (a reset): this answer must not bring the sign-in back
        if (secrets.getString(Secrets.REFRESH) != refresh) return@withContext current()?.access
        try {
            // a refresh without a new refresh token keeps the old one (the server rotates, so this is only defensive)
            storeLocked(t)
            t.access
        } catch (e: SecretsLost) {
            throw e // the app wipes and says so
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // `secret_store_write_failed`: the server rotated, this phone couldn't keep the new refresh token, and the
            // old one is dead. The sign-in is over here: "Sign in again" (the root and the device stay)
            discard()
            null
        }
    }

    /**
     * Drops the tokens and says signed out, even if the write fails (the in-memory copy is gone anyway). [unlinked]:
     * the server said this device was unlinked elsewhere, kept as [Secrets.UNLINKED]; any other end clears it. Under [lock].
     */
    private fun discard(unlinked: Boolean = false) {
        // the tokens first: while one is still stored, a caller outside the lock ([current]) clears the reason
        try {
            secrets.remove(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL, Secrets.PENDING_SIGN_IN)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // `secret_store_write_failed`: SharedPreferences has already dropped them in memory
        }
        try {
            if (unlinked) secrets.putAll(mapOf(Secrets.UNLINKED to "1".encodeToByteArray()))
            else secrets.remove(Secrets.UNLINKED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // not kept (`secret_store_write_failed`): this end then reads as a plain sign-out and nothing is erased;
            // the tokens are gone anyway, so nothing more is sent from this sign-in
        }
        publish(AccountState.SignedOut)
    }

    private class Current(val access: String, val refresh: String?, val until: Long?)

    /** The stored tokens; [state] follows them (the app also writes them: an old sign-in, a wipe). */
    private fun current(): Current? {
        val access = secrets.getString(Secrets.ACCESS)
        if ((access == null) != (_state.value == AccountState.SignedOut)) publish(read())
        if (access == null) return null
        forgetUnlinked() // signed in by a path that doesn't go through [store] (a pairing): a later sign-out is plain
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

        /** The cool-down after a failed refresh: 30 s, doubling with each failure in a row, at most 8 minutes. */
        const val FIRST_COOL_MS = 30_000L
        const val MAX_COOL_MS = 8 * 60_000L
    }
}
