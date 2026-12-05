package com.onelifestack.android.net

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
