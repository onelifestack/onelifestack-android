package com.onelifestack.wellbeing.sync

import com.onelifestack.account.Secrets
import com.onelifestack.account.TokenEndpoint
import com.onelifestack.account.TokenHolder
import com.onelifestack.account.TokenRefused
import com.onelifestack.account.Tokens
import com.onelifestack.core.net.ApiError
import com.onelifestack.core.net.Bearers
import com.onelifestack.core.net.Http
import com.onelifestack.core.net.ServerClock
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * 401 `device_unlinked` through the real pieces: the account's [TokenHolder] (its refresh refused as unlinked), [Http]
 * and [HttpEverydayApi] over a wire, and the [EverydayRunner]. Whether the API or the refresh says it, the phone's
 * everyday data is erased, sync goes off and Settings says so once; a plain 401 erases nothing.
 */
class DeviceUnlinkedTest {
    private val now = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli()
    private val wire = FakeWire()
    private val secrets = MemorySecrets()
    private var refreshAnswer: suspend () -> Tokens = { throw TokenRefused(TokenRefused.DEVICE_UNLINKED) }
    private val endpoint = object : TokenEndpoint {
        override suspend fun exchange(code: String, verifier: String, redirectUri: String) = error("not used")
        override suspend fun refresh(refreshToken: String) = refreshAnswer()
    }
    private val holder = TokenHolder(secrets, { endpoint }, now = { now })

    // as ScreenTimeService wires its own sign-in (AccountClient's own path calls the same checked methods)
    private val http = Http("https://ols.test", wire.client, ServerClock { 0L }, object : Bearers {
        override suspend fun fresh(token: String) = token
        override suspend fun renew(failed: String) = holder.checkedRenew(failed)
    })
    private val api = HttpEverydayApi(http) { holder.checkedAccessToken() }

    private val db = MemoryLocalStore()
    private val store = NoOutbox(db)
    // as ScreenTimeService: the erase also drops this app's own sign-in, so Settings offers Sign in, not the switch
    private val runner = EverydayRunner({ store }, api, { "Pixel" }, { now }, { ZoneId.of("UTC") }, forgetSignIn = holder::signOutUnlinked)
    private val device = "0f8fad5b-d9cb-469f-a165-70867728950e"

    private fun signedIn(until: Long) = secrets.putAll(
        mapOf(
            Secrets.ACCESS to "A1".encodeToByteArray(),
            Secrets.REFRESH to "R1".encodeToByteArray(),
            Secrets.ACCESS_UNTIL to until.toString().encodeToByteArray(),
        ),
    )

    /** Synced: the server's device id, sync on, rows and a queued change. */
    private fun synced() {
        db.setKv(Everyday.DEVICE, device)
        db.setKv(Everyday.SYNC, "on")
        db.setKv(Everyday.CURSOR, "12")
        store.tx { Own.hour(store, device, "com.a", now - 3_600_000, 600, now) }
    }

    private suspend fun roundFails(): ApiError {
        try {
            runner.round()
        } catch (e: ApiError) {
            return e
        }
        fail("the round went through")
        throw AssertionError()
    }

    private fun assertErased() {
        assertTrue(db.hours.isEmpty())
        assertTrue(db.outboxRows.isEmpty())
        assertNull(db.kv(Everyday.DEVICE))
        assertNull(db.kv(Everyday.CURSOR))
        assertFalse(Everyday.syncChoice(db))
        assertEquals(EverydayRunner.UNLINKED, Everyday.notice(db))
    }

    @Test fun deviceUnlinkedOnTheApiErases() = runBlocking {
        signedIn(until = now + 600_000)
        synced()
        wire.answer(401, """{"status":401,"title":"Unauthorized","code":"device_unlinked","detail":"This device was unlinked from your account"}""")

        val e = roundFails()

        assertEquals(ApiError.DEVICE_UNLINKED, e.code)
        assertEquals("not renewed: no refresh can help", 1, wire.seen.size)
        assertErased()
        // review 5: the sign-in goes too (as the web forgets it), so the switch can't turn sync on and erase again
        assertEquals(com.onelifestack.account.AccountState.SignedOut, holder.load())
        assertNull(secrets.getString(Secrets.REFRESH))
        assertTrue(holder.unlinked())
    }

    @Test fun deviceUnlinkedOnTheRefreshErases() = runBlocking {
        signedIn(until = now - 1) // ran out: the first call refreshes, and the refresh is refused as unlinked
        synced()

        val e = roundFails()

        assertEquals(ApiError.DEVICE_UNLINKED, e.code)
        assertTrue("nothing reached the API", wire.seen.isEmpty())
        assertNull(secrets.getString(Secrets.REFRESH))
        assertErased()
    }

    @Test fun deviceUnlinkedOnTheRefreshAfterA401Erases() = runBlocking {
        signedIn(until = now + 600_000)
        synced()
        wire.answer(401) // the access token was revoked: renewed, and the refresh says unlinked

        val e = roundFails()

        assertEquals(ApiError.DEVICE_UNLINKED, e.code)
        assertErased()
    }

    @Test fun aPlain401ErasesNothing() = runBlocking {
        signedIn(until = now - 1)
        synced()
        refreshAnswer = { throw TokenRefused("invalid_grant") } // signed out (a password change, sign out everywhere)

        val e = roundFails()

        assertEquals(401, e.status)
        assertEquals(HttpEverydayApi.SIGNED_OUT, e.code)
        assertEquals(device, db.kv(Everyday.DEVICE))
        assertTrue(Everyday.syncChoice(db))
        assertTrue(db.hours.isNotEmpty())
        assertTrue(db.outboxRows.isNotEmpty())
        assertNull(Everyday.notice(db))
    }
}
