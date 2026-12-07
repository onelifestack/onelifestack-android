package com.onelifestack.core.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Phase 1b: the bearer comes from the token holder (fresh before a call) and a 401 is retried once, renewed. */
class HttpBearerTest {
    private class Holder(var current: String) : Bearers {
        val renewed = mutableListOf<String>()
        var renewTo: String? = "A2"
        var refreshFails = false

        override suspend fun fresh(token: String): String {
            if (refreshFails) throw IOException("offline")
            return if (token == "A1-old") current else token
        }

        override suspend fun renew(failed: String): String? {
            renewed += failed
            return renewTo?.also { current = it }
        }
    }

    /** A plain in-memory [com.onelifestack.account.Secrets] (the app's tests have their own, which core can't see). */
    private class MapSecrets : com.onelifestack.account.Secrets {
        private val values = LinkedHashMap<String, ByteArray>()
        override fun get(name: String): ByteArray? = values[name]?.copyOf()
        override fun putAll(values: Map<String, ByteArray>) {
            values.forEach { (k, v) -> this.values[k] = v.copyOf() }
        }
        override fun remove(vararg names: String) {
            names.forEach { values.remove(it) }
        }
        override fun clear() = values.clear()
    }

    /** Secrets whose writes fail on demand, as `SecretStore` does when its commit fails. */
    private class FailingWrites(
        private val inner: MapSecrets = MapSecrets(),
    ) : com.onelifestack.account.Secrets by inner {
        var failWrites = false
        override fun putAll(values: Map<String, ByteArray>) {
            check(!failWrites) { "secret_store_write_failed" }
            inner.putAll(values)
        }
    }

    private fun http(w: FakeWire, h: Holder) = Http("https://ols.test", w.client, ServerClock { 0 }, h)

    @Test fun aTokenHeldTooLongIsSwappedForTheHoldersFreshOne() = runBlocking {
        val w = FakeWire().answer(200, "{}")
        http(w, Holder("A1")).send("GET", "/api/devices", bearer = "A1-old")
        assertEquals("Bearer A1", w.seen.single().header("Authorization"))
    }

    @Test fun a401IsRetriedOnceWithTheRenewedToken() = runBlocking {
        val w = FakeWire().answer(401).answer(200, """{"ok":true}""")
        val h = Holder("A1")
        val r = http(w, h).send("GET", "/api/devices", bearer = "A1")
        assertEquals(200, r.status)
        assertEquals(listOf("A1"), h.renewed)
        assertEquals(listOf("Bearer A1", "Bearer A2"), w.seen.map { it.header("Authorization") })
    }

    @Test fun onlyOneRetry() = runBlocking {
        val w = FakeWire().answer(401).answer(401)
        val h = Holder("A1")
        try {
            http(w, h).send("GET", "/api/devices", bearer = "A1")
            fail()
        } catch (e: ApiError) {
            assertEquals(401, e.status)
        }
        assertEquals(2, w.seen.size)
        assertEquals(1, h.renewed.size)
    }

    @Test fun nothingToRenewWithLeavesThe401() = runBlocking {
        val w = FakeWire().answer(401)
        val h = Holder("A1").apply { renewTo = null }
        try {
            http(w, h).send("GET", "/api/devices", bearer = "A1")
            fail()
        } catch (e: ApiError) {
            assertEquals(401, e.status)
        }
        assertEquals(1, w.seen.size)
    }

    /** This phone was unlinked from another device: no refresh can help, so the answer stands as it came. */
    @Test fun aDeviceUnlinked401IsNotRenewed() = runBlocking {
        val w = FakeWire().answer(401, """{"status":401,"code":"device_unlinked","detail":"This device was unlinked"}""")
        val h = Holder("A1")
        try {
            http(w, h).send("GET", "/api/devices", bearer = "A1")
            fail()
        } catch (e: ApiError) {
            assertEquals(401, e.status)
            assertEquals(ApiError.DEVICE_UNLINKED, e.code)
            assertEquals("the token this call sent", "A1", e.refusedBearer)
            assertEquals("ApiError(401, device_unlinked)", e.toString())
        }
        assertEquals(1, w.seen.size)
        assertEquals(emptyList<String>(), h.renewed)
    }

    /** PR #38 review 2: unlinked on the retry, the error is about the renewed token, the one that call sent. */
    @Test fun aDeviceUnlinkedOnTheRetryIsAboutTheRenewedToken() = runBlocking {
        val w = FakeWire().answer(401).answer(401, """{"status":401,"code":"device_unlinked"}""")
        val h = Holder("A1")
        try {
            http(w, h).send("GET", "/api/devices", bearer = "A1")
            fail()
        } catch (e: ApiError) {
            assertEquals(ApiError.DEVICE_UNLINKED, e.code)
            assertEquals("A2", e.refusedBearer)
        }
    }

    @Test fun anyOther401CarriesNoToken() = runBlocking {
        val w = FakeWire().answer(401)
        val h = Holder("A1").apply { renewTo = null }
        try {
            http(w, h).send("GET", "/api/devices", bearer = "A1")
            fail()
        } catch (e: ApiError) {
            assertEquals(null, e.refusedBearer)
        }
    }

    @Test fun aRefreshThatCantReachTheServerIsANetworkError() = runBlocking {
        val w = FakeWire()
        val h = Holder("A1").apply { refreshFails = true }
        try {
            http(w, h).send("GET", "/api/devices", bearer = "A1-old")
            fail()
        } catch (e: ApiError) {
            assertEquals(ApiError.NETWORK, e.code)
        }
        assertEquals(0, w.seen.size)
    }

    /**
     * PR #10 review 4: the real token holder refreshes, the server rotates, and this phone can't store the answer
     * (`secret_store_write_failed`). The call ends as a 401 (the app's "Sign in again"), never an exception out of Http.
     */
    @Test fun aRotatedTokenThatCantBeStoredEndsAsA401() = runBlocking {
        val secrets = FailingWrites()
        secrets.putAll(mapOf(
            com.onelifestack.account.Secrets.ACCESS to "A1".encodeToByteArray(),
            com.onelifestack.account.Secrets.REFRESH to "R1".encodeToByteArray(),
            com.onelifestack.account.Secrets.ACCESS_UNTIL to "0".encodeToByteArray(), // ran out
        ))
        val endpoint = object : com.onelifestack.account.TokenEndpoint {
            override suspend fun exchange(code: String, verifier: String, redirectUri: String) = error("not here")
            override suspend fun refresh(refreshToken: String) = com.onelifestack.account.Tokens("A2", "R2", 900)
        }
        val holder = com.onelifestack.account.TokenHolder(secrets, { endpoint }, now = { 1_000_000L })
        secrets.failWrites = true
        val w = FakeWire().answer(401)
        val http = Http("https://ols.test", w.client, ServerClock { 0 }, object : Bearers {
            override suspend fun fresh(token: String) = holder.freshFor(token)
            override suspend fun renew(failed: String) = holder.renew(failed)
        })
        try {
            http.send("GET", "/api/devices", bearer = "A1")
            fail()
        } catch (e: ApiError) {
            assertEquals(401, e.status)
        }
        assertEquals(com.onelifestack.account.AccountState.SignedOut, holder.state.value)
        assertEquals(null, secrets.get(com.onelifestack.account.Secrets.REFRESH))
    }

    @Test fun callsWithoutABearerAreLeftAlone() = runBlocking {
        val w = FakeWire().answer(401)
        val h = Holder("A1")
        try {
            http(w, h).send("POST", "/api/pair")
            fail()
        } catch (e: ApiError) {
            assertEquals(401, e.status)
        }
        assertEquals(emptyList<String>(), h.renewed)
    }
}
