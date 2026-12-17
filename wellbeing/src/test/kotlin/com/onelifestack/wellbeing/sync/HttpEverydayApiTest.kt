package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.net.ApiError
import com.onelifestack.core.net.Http
import com.onelifestack.core.net.ServerClock
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** The everyday endpoints on the wire, as docs/API.md has them: paths, methods, bodies, answers and errors. */
class HttpEverydayApiTest {
    private val wire = FakeWire()
    private var token: String? = "T1"
    private var tokenFails = false
    private val api = HttpEverydayApi(Http("https://example.invalid", wire.client, ServerClock { 0L })) {
        if (tokenFails) throw IOException("holder can't refresh")
        token
    }

    private val hlc = "1764928800000-0000-0f8fad5b-d9cb-469f-a165-70867728950e"

    private fun failsWith(status: Int, code: String? = null, block: suspend () -> Unit): ApiError {
        try {
            runBlocking { block() }
        } catch (e: ApiError) {
            assertEquals(status, e.status)
            code?.let { assertEquals(it, e.code) }
            return e
        }
        fail("expected ApiError $status")
        throw AssertionError()
    }

    @Test fun devicesAreListedWithTheBearer() = runBlocking {
        wire.answer(200, """[{"id":"d1","name":"Pixel","kind":"android","boxPub":null,"signPub":null,"sync":true,"lastSeenAt":"2026-12-05T10:00:00Z","current":true,"live":true},
            {"id":"d2","name":"Laptop","kind":"web","sync":false,"lastSeenAt":null,"current":false,"live":false}]""")
        val d = api.devices()
        val s = wire.seen.single()
        assertEquals("GET", s.request.method)
        assertEquals("/api/devices", s.path)
        assertEquals("Bearer T1", s.request.header("Authorization"))
        assertEquals(DeviceView("d1", "Pixel", "android", sync = true, current = true, live = true, lastSeenAt = "2026-12-05T10:00:00Z"), d[0])
        assertEquals(DeviceView("d2", "Laptop", "web", sync = false, current = false, live = false, lastSeenAt = null), d[1])
    }

    @Test fun registerIsAKeylessEverydayAndroidDevice() = runBlocking {
        wire.answer(201, """{"id":"d1","name":"Pixel","kind":"android","sync":true,"current":true,"live":true}""")
        val d = api.register("Pixel")
        val s = wire.seen.single()
        assertEquals("POST", s.request.method)
        assertEquals("/api/devices", s.path)
        assertEquals("Pixel", s.json.getString("name"))
        assertEquals("android", s.json.getString("kind"))
        assertTrue(s.json.getBoolean("everyday"))
        assertFalse("no keys at all", s.json.has("boxPub") || s.json.has("signPub"))
        assertEquals("d1", d.id)
    }

    @Test fun alreadyRegisteredKeepsItsCode() {
        wire.answer(409, """{"code":"already_registered","detail":"one device per sign-in"}""")
        failsWith(409, "already_registered") { api.register("Pixel") }
    }

    @Test fun theSyncSwitchIsAPatch() = runBlocking {
        wire.answer(200, """{"id":"d1","name":"Pixel","kind":"android","sync":false,"current":true,"live":true}""")
        val d = api.setSync("d1", false)
        val s = wire.seen.single()
        assertEquals("PATCH", s.request.method)
        assertEquals("/api/devices/d1", s.path)
        assertEquals(false, s.json.getBoolean("sync"))
        assertFalse(d.sync)
    }

    @Test fun pushSendsTheChangesAsTheyAre() = runBlocking {
        wire.answer(200, """{"accepted":1,"skipped":1}""")
        val body = JsonObject.of("deviceId" to JsonString("d1"), "seconds" to JsonNumber(600L))
        val r = api.push("d1", listOf(Change("usage_hour", "d1|com.a|1764928800000", hlc, body), Change("reminder", "r1", hlc, JsonObject.of())))
        val s = wire.seen.single()
        assertEquals("POST", s.request.method)
        assertEquals("/api/everyday/changes", s.path)
        assertEquals("d1", s.json.getString("deviceId"))
        val c = s.json.getJSONArray("changes")
        assertEquals(2, c.length())
        assertEquals("usage_hour", c.getJSONObject(0).getString("t"))
        assertEquals(hlc, c.getJSONObject(0).getString("hlc"))
        assertEquals(600, c.getJSONObject(0).getJSONObject("body").getInt("seconds"))
        assertEquals(PushResult(1, 1), r)
    }

    @Test fun aPushToAnUnknownDeviceIs404AndPausedIs409() {
        wire.answer(404, """{"code":"not_found"}""")
        failsWith(404) { api.push("d1", listOf(Change("reminder", "r1", hlc, JsonObject.of()))) }
        wire.answer(409, """{"code":"sync_paused"}""")
        failsWith(409, "sync_paused") { api.push("d1", listOf(Change("reminder", "r1", hlc, JsonObject.of()))) }
    }

    @Test fun pullReadsThePageAndTheWipePoint() = runBlocking {
        wire.answer(200, """{"items":[{"seq":7,"deviceId":"d2","change":{"t":"usage_hour","id":"d2|com.b|1","hlc":"$hlc","body":{"deviceId":"d2","seconds":60}}},
            {"seq":8,"deviceId":"d2","change":{"t":"some_new_type","id":"x","hlc":"$hlc","body":{}}}],"more":true,"wipedAt":"1764928800000-0001-server"}""")
        val p = api.pull(6)
        val s = wire.seen.single()
        assertEquals("GET", s.request.method)
        assertEquals("/api/everyday/changes?after=6&limit=500", s.path)
        assertEquals(listOf(7L, 8L), p.items.map { it.seq })
        val c = p.items[0].change
        assertEquals("usage_hour", c.t)
        assertEquals(JsonObject.of("deviceId" to JsonString("d2"), "seconds" to JsonNumber(60L)), c.body)
        assertEquals("a type this version doesn't know still moves the cursor (the merge ignores it)", "some_new_type", p.items[1].change.t)
        assertTrue(p.more)
        assertEquals("1764928800000-0001-server", p.wipedAt)
    }

    @Test fun aNullWipePointIsNull() = runBlocking {
        wire.answer(200, """{"items":[],"more":false,"wipedAt":null}""")
        assertNull(api.pull(0).wipedAt)
    }

    @Test fun anUnreadablePageIsABadReply() {
        wire.answer(200, """{"items":[{"deviceId":"d2"}],"more":false,"wipedAt":null}""")
        failsWith(200, "bad_reply") { api.pull(0) }
    }

    @Test fun deleteAllAnswersTheWipePoint() = runBlocking {
        wire.answer(200, """{"wipedAt":"1764928800000-0000-server"}""")
        assertEquals("1764928800000-0000-server", api.deleteAll())
        assertEquals("DELETE", wire.seen.single().request.method)
        assertEquals("/api/everyday", wire.seen.single().path)
    }

    @Test fun presenceIsPutAndRead() = runBlocking {
        wire.answer(204)
        api.putPresence("d1", 1_764_928_800_000, null)
        val s = wire.seen.single()
        assertEquals("PUT", s.request.method)
        assertEquals("/api/everyday/presence", s.path)
        assertEquals("d1", s.json.getString("deviceId"))
        assertEquals(1_764_928_800_000, s.json.getLong("usageUntil"))
        assertTrue("null is sent as null", s.json.isNull("inUseSince"))
        assertFalse("no fired unless one was shown", s.json.has("fired"))

        wire.answer(200, """[{"deviceId":"d2","usageUntil":null,"inUseSince":null,"fired":null,"at":1764928800000},
            {"deviceId":"d3","usageUntil":1764928800000,"inUseSince":1764928000000,"fired":"r1|2026-12-05@09:00","at":1764928800001}]""")
        val p = api.presence()
        assertEquals(PresenceView("d2", null, null, null, 1_764_928_800_000), p[0])
        assertEquals(PresenceView("d3", 1_764_928_800_000, 1_764_928_000_000, "r1|2026-12-05@09:00", 1_764_928_800_001), p[1])
    }

    @Test fun signedOutIs401WithoutACall() {
        token = null
        failsWith(401, "signed_out") { api.devices() }
        assertTrue(wire.seen.isEmpty())
    }

    @Test fun aTokenThatCantBeRefreshedIsNoAnswer() {
        tokenFails = true
        failsWith(0, ApiError.NETWORK) { api.devices() }
        assertTrue(wire.seen.isEmpty())
    }

    @Test fun noAnswerIsStatus0() {
        wire.dropConnection()
        failsWith(0, ApiError.NETWORK) { api.devices() }
    }

    @Test fun familyIsAvailableWhenTheServerSaysSo() {
        wire.answer(200, """{"available":true,"name":"Home","people":3}""")
        assertTrue(runBlocking { api.familyAvailable() })
        val s = wire.seen.single()
        assertEquals("GET", s.request.method)
        assertEquals("/api/family/summary", s.path)
        assertEquals("Bearer T1", s.request.header("Authorization"))
    }

    @Test fun familyIsNotAvailableWhenTheServerSaysNo() {
        wire.answer(200, """{"available":false}""")
        assertFalse(runBlocking { api.familyAvailable() })
    }

    @Test fun familyIsFalseOnAnyError() {
        wire.answer(500, """{"code":"internal"}""")
        assertFalse("server error", runBlocking { api.familyAvailable() })
        wire.answer(403, """{"code":"forbidden"}""")
        assertFalse("refused", runBlocking { api.familyAvailable() })
        wire.answer(200, """[1,2]""")
        assertFalse("an answer it can't read", runBlocking { api.familyAvailable() })
        wire.answer(200, """{"name":"Home"}""")
        assertFalse("no available field", runBlocking { api.familyAvailable() })
        wire.dropConnection()
        assertFalse("no answer at all", runBlocking { api.familyAvailable() })
    }

    @Test fun familyIsFalseSignedOutWithoutACall() {
        token = null
        assertFalse(runBlocking { api.familyAvailable() })
        assertTrue(wire.seen.isEmpty())
    }

    @Test fun familyIsFalseWhenTheTokenCantBeRefreshed() {
        tokenFails = true
        assertFalse(runBlocking { api.familyAvailable() })
        assertTrue(wire.seen.isEmpty())
    }

    @Test fun aCancelledFamilyCheckIsCancelledNotAnsweredNo() = runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<String?>()
        val slow = HttpEverydayApi(Http("https://example.invalid", wire.client, ServerClock { 0L })) { gate.await() }
        val check = this.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { slow.familyAvailable() }
        check.cancel()
        try {
            check.await()
            fail("a cancelled check must not answer")
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            // freed: no answer, no call
        }
        assertTrue(check.isCancelled)
        assertTrue(wire.seen.isEmpty())
    }
}
