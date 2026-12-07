package com.onelifestack.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class TokenHolderTest {
    private val secrets = MemorySecrets()
    private val endpoint = FakeTokenEndpoint()
    private var now = 10_000_000L
    private val ended = mutableListOf<String>()
    private val events = mutableListOf<String>()
    private var endAnswer: suspend (String) -> Unit = { }

    private val holder = TokenHolder(secrets, { endpoint }, now = { now }, endSession = { t ->
        events += "end:${secrets.getString(Secrets.ACCESS) != null}"
        ended += t
        endAnswer(t)
    })

    private val a0 = FakeTokenEndpoint.jwt("user-1", n = 100)

    private fun signedIn(refresh: String? = "r0", until: Long = now + 900_000) {
        val v = mutableMapOf(Secrets.ACCESS to a0.encodeToByteArray(), Secrets.ACCESS_UNTIL to until.toString().encodeToByteArray())
        refresh?.let { v[Secrets.REFRESH] = it.encodeToByteArray() }
        secrets.putAll(v)
    }

    @Test fun aFreshTokenIsHandedOutWithoutACall() = runTest {
        signedIn()
        assertEquals(a0, holder.accessToken())
        assertTrue(endpoint.refreshes.isEmpty())
    }

    @Test fun refreshesNearExpiry() = runTest {
        signedIn(until = now + 59_000) // under a minute left
        val t = holder.accessToken()
        assertEquals(listOf("r0"), endpoint.refreshes)
        assertEquals(secrets.getString(Secrets.ACCESS), t)
        assertEquals("the rotated refresh token is kept", "r1", secrets.getString(Secrets.REFRESH))
        assertEquals((now + 900_000).toString(), secrets.getString(Secrets.ACCESS_UNTIL))
    }

    @Test fun theRotatedRefreshTokenIsStoredBeforeTheAccessTokenIsHandedOut() = runTest {
        signedIn(until = now)
        endpoint.refreshAnswer = { Tokens("a-new", "r-new", 900) }
        val t = holder.accessToken()
        assertEquals("a-new", t)
        assertEquals("r-new", secrets.getString(Secrets.REFRESH))
    }

    @Test fun concurrentCallersShareOneRefresh() = runTest {
        signedIn(until = now - 1)
        val gate = CompletableDeferred<Unit>()
        endpoint.gate = gate
        val calls = (1..10).map { async { holder.accessToken() } }
        runCurrent()
        gate.complete(Unit)
        val got = calls.awaitAll()
        assertEquals("one refresh_token request for ten callers", 1, endpoint.refreshes.size)
        assertEquals(1, got.toSet().size)
        assertEquals(secrets.getString(Secrets.ACCESS), got.first())
    }

    /**
     * Review (phase 1b, Important 1): the caller is cancelled (Back, a tab change, WorkManager) after the server
     * rotated the refresh token. The rotated one must still be stored, or the next refresh reuses the old one and the
     * server ends the whole sign-in.
     */
    @Test fun aCallerCancelledMidRefreshStillKeepsTheRotatedToken() = runTest {
        signedIn(until = now - 1)
        val gate = CompletableDeferred<Unit>()
        endpoint.gate = gate // the server has rotated; its answer is on the way
        val caller = async { holder.accessToken() }
        runCurrent()
        caller.cancel()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals("r1", secrets.getString(Secrets.REFRESH))
        now += 1 // the next caller uses the rotated token, not r0 again
        assertEquals(listOf("r0"), endpoint.refreshes)
    }

    @Test fun refreshRefusedMeansSignedOut() = runTest {
        signedIn(until = now - 1)
        endpoint.refreshAnswer = { throw TokenRefused("invalid_grant") }
        assertNull(holder.accessToken())
        assertNull(secrets.getString(Secrets.ACCESS))
        assertNull(secrets.getString(Secrets.REFRESH))
        assertEquals(AccountState.SignedOut, holder.state.value)
    }

    /**
     * The accounts host refused the refresh because this phone was unlinked from another device: signed out like any
     * refusal, and the reason kept (across a restart) so the apps erase their data; a new sign-in clears it.
     */
    @Test fun aRefreshRefusedAsUnlinkedSignsOutAndKeepsTheReason() = runTest {
        signedIn(until = now - 1)
        endpoint.refreshAnswer = { throw TokenRefused(TokenRefused.DEVICE_UNLINKED) }
        assertNull(holder.accessToken())
        assertEquals(AccountState.SignedOut, holder.state.value)
        assertNull(secrets.getString(Secrets.REFRESH))
        assertTrue(holder.unlinked())
        try {
            holder.checkedAccessToken()
            fail("unlinked was said as signed out")
        } catch (e: DeviceUnlinked) {
            // the apps erase on it
        }
        try {
            holder.checkedRenew(a0)
            fail("unlinked was said as signed out")
        } catch (e: DeviceUnlinked) {
        }
        val restarted = TokenHolder(secrets, { endpoint }, now = { now })
        assertTrue("kept across a restart", restarted.unlinked())

        restarted.store(Tokens(FakeTokenEndpoint.jwt("user-1", n = 7), "r9", 900))
        assertFalse("a new sign-in clears it", restarted.unlinked())
        assertEquals(secrets.getString(Secrets.ACCESS), restarted.checkedAccessToken())
    }

    /**
     * Another app that borrows this sign-in was answered 401 `device_unlinked` for [a0]: the session behind it is over,
     * so it ends here too (unlinked kept, as a refused refresh). A report about a token this holder no longer holds (a
     * newer sign-in since) changes nothing.
     */
    @Test fun anUnlinkedReportEndsOnlyTheSessionItWasAbout() = runTest {
        signedIn()
        assertFalse(holder.signOutUnlinked("an-older-token"))
        assertEquals(a0, secrets.getString(Secrets.ACCESS))
        assertFalse(holder.unlinked())

        assertTrue(holder.signOutUnlinked(a0))
        assertNull(secrets.getString(Secrets.ACCESS))
        assertNull(secrets.getString(Secrets.REFRESH))
        assertEquals(AccountState.SignedOut, holder.state.value)
        assertTrue("kept as after a refused refresh (an app that reads it can tell an unlink from a sign-out)", holder.unlinked())
    }

    @Test fun aPlainRefusalOrSignOutIsNotUnlinked() = runTest {
        signedIn(until = now - 1)
        endpoint.refreshAnswer = { throw TokenRefused("invalid_grant") }
        assertNull(holder.checkedAccessToken())
        assertFalse(holder.unlinked())

        // unlinked once, then signed in again some other way and signed out: an ordinary sign-out
        secrets.putAll(mapOf(Secrets.UNLINKED to "1".encodeToByteArray()))
        signedIn()
        holder.signOut()
        assertFalse(holder.unlinked())
        assertNull(holder.checkedAccessToken())
    }

    @Test fun aNetworkFailureIsNotSignedOut() = runTest {
        signedIn(until = now - 1)
        endpoint.refreshAnswer = { throw IOException("offline") }
        try {
            holder.accessToken()
            fail("an expired token was handed out")
        } catch (e: IOException) {
            // said as "can't reach", the sign-in is kept
        }
        assertEquals("r0", secrets.getString(Secrets.REFRESH))
        assertEquals(a0, secrets.getString(Secrets.ACCESS))
        assertTrue(holder.state.value is AccountState.SignedIn)
    }

    @Test fun aNetworkFailureWithTimeLeftHandsOutTheCurrentToken() = runTest {
        signedIn(until = now + 30_000)
        endpoint.refreshAnswer = { throw IOException("offline") }
        assertEquals(a0, holder.accessToken())
    }

    @Test fun anOldDeviceTokenWithoutRefreshIsHandedOutAsItIs() = runTest {
        secrets.putAll(mapOf(Secrets.ACCESS to "legacy".encodeToByteArray()))
        assertEquals("legacy", holder.accessToken())
        assertNull("no refresh token: nothing to renew with, the 401 is the caller's", holder.renew("legacy"))
        assertEquals("legacy", secrets.getString(Secrets.ACCESS))
        assertTrue(endpoint.refreshes.isEmpty())
    }

    @Test fun renewAfterA401RefreshesOnlyWhenTheFailedTokenIsStillCurrent() = runTest {
        signedIn()
        val renewed = holder.renew(a0)
        assertEquals(listOf("r0"), endpoint.refreshes)
        assertEquals(secrets.getString(Secrets.ACCESS), renewed)
        // a caller holding the old string, late: gets the new one, no second refresh
        assertEquals(renewed, holder.renew(a0))
        assertEquals(1, endpoint.refreshes.size)
    }

    @Test fun freshForSwapsOnlyTheHoldersOwnToken() = runTest {
        signedIn(until = now - 1)
        val fresh = holder.freshFor(a0)
        assertEquals(secrets.getString(Secrets.ACCESS), fresh)
        assertEquals(listOf("r0"), endpoint.refreshes)
        // a token that isn't this phone's sign-in (a pairing's, say) goes out as it is
        assertEquals("pair-token", holder.freshFor("pair-token"))
        // a caller still holding the rotated-out string gets the current one
        assertEquals(fresh, holder.freshFor(a0))
        assertEquals(1, endpoint.refreshes.size)
    }

    @Test fun signedOutWithNothingStored() = runTest {
        assertNull(holder.accessToken())
        assertEquals(AccountState.SignedOut, holder.state.value)
    }

    @Test fun signOutClearsSecrets() = runTest {
        signedIn()
        secrets.putAll(mapOf(Secrets.PENDING_SIGN_IN to "{}".encodeToByteArray()))
        holder.signOut()
        for (k in listOf(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL, Secrets.PENDING_SIGN_IN)) assertNull(k, secrets.get(k))
        assertEquals(AccountState.SignedOut, holder.state.value)
    }

    @Test fun signOutEndsTheServerSessionFirst() = runTest {
        signedIn()
        holder.signOut()
        assertEquals(listOf(a0), ended)
        assertEquals("DELETE /api/auth/session ran while the tokens were still here", listOf("end:true"), events)
    }

    @Test fun signOutOfflineStillDiscardsLocally() = runTest {
        signedIn()
        endAnswer = { throw IOException("offline") }
        holder.signOut()
        assertNull(secrets.getString(Secrets.ACCESS))
        assertEquals(AccountState.SignedOut, holder.state.value)
    }

    @Test fun signOutWithAnExpiredTokenRefreshesFirstSoTheServerCanEndIt() = runTest {
        signedIn(until = now - 1)
        holder.signOut()
        assertEquals(listOf("r0"), endpoint.refreshes)
        assertEquals(1, ended.size)
        assertTrue(ended[0] != a0)
    }

    // ---- PR #10 review ----

    /** Counts reads, so a test can tell whether building the holder touched the store (the Keystore, on main). */
    private class CountingSecrets(val inner: MemorySecrets = MemorySecrets()) : Secrets by inner {
        var gets = 0
        var failWrites = false
        override fun get(name: String): ByteArray? { gets++; return inner.get(name) }
        override fun putAll(values: Map<String, ByteArray>) {
            check(!failWrites) { "secret_store_write_failed" }
            inner.putAll(values)
        }
    }

    /**
     * Review 1: the holder is built on the main thread (AppModel, a cold bind from another app); the Keystore unwrap
     * is slow on some phones. Building it reads nothing; the state is published after the first read off main.
     */
    @Test fun buildingTheHolderReadsNothing() = runTest {
        val s = CountingSecrets()
        s.inner.putAll(mapOf(Secrets.ACCESS to a0.encodeToByteArray()))
        val h = TokenHolder(s, { endpoint }, now = { now })
        val heard = mutableListOf<AccountState>()
        h.onChange { heard += it }
        assertEquals("no Keystore read while building", 0, s.gets)
        assertEquals(AccountState.SignedOut, h.state.value)
        assertEquals(AccountState.SignedIn("user-1"), h.load())
        assertEquals(AccountState.SignedIn("user-1"), h.state.value)
        assertEquals(listOf<AccountState>(AccountState.SignedIn("user-1")), heard)
    }

    @Test fun theFirstTokenAskedForPublishesTheState() = runTest {
        signedIn()
        val h = TokenHolder(secrets, { endpoint }, now = { now })
        assertEquals(a0, h.accessToken())
        assertEquals(AccountState.SignedIn("user-1"), h.state.value)
    }

    /**
     * Review 2: after a failed refresh (offline, 429, 5xx) the next tries wait a cool-down that grows, so the phone stays
     * under the server's 60 calls per IP per 10 minutes. Inside it the current token is used, or the call fails fast.
     */
    @Test fun aFailedRefreshCoolsDownBeforeTheNextTry() = runTest {
        signedIn(until = now - 1)
        endpoint.refreshAnswer = { throw IOException("token endpoint 503") }
        repeat(5) { runCatching { holder.accessToken() } }
        assertEquals("one try, then the cool-down", 1, endpoint.refreshes.size)
        try {
            holder.renew(a0)
            fail("a renew inside the cool-down called out or signed out")
        } catch (e: IOException) {
            // fails fast, as offline; the sign-in is kept
        }
        assertEquals(1, endpoint.refreshes.size)
        assertEquals("r0", secrets.getString(Secrets.REFRESH))

        now += 30_000 // the first cool-down is over
        runCatching { holder.accessToken() }
        assertEquals(2, endpoint.refreshes.size)
        now += 30_000 // the second one is longer
        runCatching { holder.accessToken() }
        assertEquals(2, endpoint.refreshes.size)
        now += 30_000
        endpoint.refreshAnswer = { Tokens("a-new", "r-new", 900) }
        assertEquals("a-new", holder.accessToken())
        assertEquals(3, endpoint.refreshes.size)

        // a success ends the cool-down: the next failure waits only the first step again
        now += 900_000
        endpoint.refreshAnswer = { throw IOException("offline") }
        runCatching { holder.accessToken() }
        now += 30_000
        runCatching { holder.accessToken() }
        assertEquals(5, endpoint.refreshes.size)
    }

    @Test fun insideTheCoolDownATokenWithTimeLeftIsStillHandedOut() = runTest {
        signedIn(until = now + 50_000) // under the minute's margin: a refresh is due, but the token still works
        endpoint.refreshAnswer = { throw IOException("429") }
        assertEquals(a0, holder.accessToken())
        assertEquals(a0, holder.accessToken())
        assertEquals(1, endpoint.refreshes.size)
    }

    /**
     * Review 4: the server rotated the refresh token but this phone could not store it (`secret_store_write_failed`).
     * The next refresh would reuse the old one, so the sign-in is over here: signed out (the app says "Sign in again"),
     * never an exception out of the API call.
     */
    @Test fun aFailedStoreAfterRotationSignsOutInsteadOfThrowing() = runTest {
        val s = CountingSecrets(secrets.also { signedIn(until = now - 1) })
        val h = TokenHolder(s, { endpoint }, now = { now })
        s.failWrites = true
        assertNull(h.accessToken())
        assertEquals(AccountState.SignedOut, h.state.value)
        assertNull(secrets.getString(Secrets.REFRESH))
    }

    @Test fun aFailedStoreAfterA401SignsOutToo() = runTest {
        val s = CountingSecrets(secrets.also { signedIn() })
        val h = TokenHolder(s, { endpoint }, now = { now })
        s.failWrites = true
        assertNull(h.renew(a0))
        assertEquals(AccountState.SignedOut, h.state.value)
    }

    /**
     * Review 5: a write to the tokens from outside (a new sign-in, the app's sign-out) waits for a refresh in flight,
     * so the refresh's older answer never lands over it.
     */
    @Test fun aWriteFromOutsideWaitsForTheRefreshInFlight() = runTest {
        signedIn(until = now - 1)
        val gate = CompletableDeferred<Unit>()
        endpoint.gate = gate
        val refreshing = async { holder.accessToken() }
        runCurrent()
        val signingIn = async { holder.store(Tokens("a-newer", "r-newer", 900)) }
        runCurrent()
        assertEquals("the outside write waits", "r0", secrets.getString(Secrets.REFRESH))
        gate.complete(Unit)
        refreshing.await()
        signingIn.await()
        assertEquals("the newer sign-in wins", "r-newer", secrets.getString(Secrets.REFRESH))
        assertEquals("a-newer", secrets.getString(Secrets.ACCESS))
    }

    @Test fun lockedBlocksWaitForTheRefreshToo() = runTest {
        signedIn(until = now - 1)
        val gate = CompletableDeferred<Unit>()
        endpoint.gate = gate
        val refreshing = async { holder.accessToken() }
        runCurrent()
        val wipe = async { holder.locked { secrets.remove(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL) } }
        runCurrent()
        assertEquals("r0", secrets.getString(Secrets.REFRESH))
        gate.complete(Unit)
        refreshing.await()
        wipe.await()
        assertNull("the refresh's answer never brings a wiped sign-in back", secrets.getString(Secrets.REFRESH))
    }

    @Test fun aRefreshAnswerAfterAnUnlockedWipeIsNotStored() = runTest {
        signedIn(until = now - 1)
        endpoint.refreshAnswer = {
            secrets.clear() // the app wiped the phone meanwhile, without the lock
            Tokens("a-late", "r-late", 900)
        }
        assertNull(holder.accessToken())
        assertNull(secrets.getString(Secrets.REFRESH))
        assertNull(secrets.getString(Secrets.ACCESS))
    }
}
