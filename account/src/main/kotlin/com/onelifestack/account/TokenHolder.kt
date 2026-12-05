package com.onelifestack.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The phone's sign-in: the access and refresh tokens in [Secrets]. One per process (the app, its jobs and the
 * service other apps bind share it).
 */
class TokenHolder(
    private val secrets: Secrets,
    private val tokenEndpoint: () -> TokenEndpoint,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AccountState> = _state

    internal fun endpoint(): TokenEndpoint = tokenEndpoint()

    /** Keeps a new set of tokens (all in one write) and says who is signed in. */
    internal fun store(t: Tokens): AccountState {
        val values = mutableMapOf(
            Secrets.ACCESS to t.access.encodeToByteArray(),
            Secrets.ACCESS_UNTIL to (now() + t.expiresInSec * 1000).toString().encodeToByteArray(),
        )
        t.refresh?.let { values[Secrets.REFRESH] = it.encodeToByteArray() }
        secrets.putAll(values)
        return read().also { _state.value = it }
    }

    private fun read(): AccountState {
        val access = runCatching { secrets.getString(Secrets.ACCESS) }.getOrNull() ?: return AccountState.SignedOut
        val email = runCatching { secrets.getString(Secrets.EMAIL) }.getOrNull().orEmpty()
        return AccountState.SignedIn(subjectOf(access) ?: runCatching { secrets.getString(Secrets.USER_ID) }.getOrNull() ?: "", email)
    }
}
