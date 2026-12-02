package com.onelifestack.android.net

import com.onelifestack.android.account.ServerCheck
import com.onelifestack.android.contract.B64
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** A server in an interceptor: records each request and answers from [answers] in order (no sockets). */
class FakeWire {
    class Seen(val request: Request, val body: String) {
        val json get() = JSONObject(body)
        fun header(name: String): String? = request.header(name)
    }

    class Answer(
        val code: Int,
        val body: String = "",
        val headers: Map<String, String> = emptyMap(),
        val fail: Boolean = false,
        val dropBody: Boolean = false,
    )

    /** The status line arrives, then the connection drops while the body is read. */
    fun dropMidBody() = apply { answers += Answer(200, dropBody = true) }

    val seen = mutableListOf<Seen>()
    val answers = ArrayDeque<Answer>()

    /** Called on OkHttp's thread as each request arrives, before it is answered. */
    @Volatile var onRequest: ((Seen) -> Unit)? = null

    fun answer(code: Int, body: String = "", headers: Map<String, String> = emptyMap()) = apply { answers += Answer(code, body, headers) }
    fun dropConnection() = apply { answers += Answer(0, fail = true) }

    val client: OkHttpClient = OkHttpClient.Builder().addInterceptor(
        Interceptor { chain ->
            val req = chain.request()
            val text = req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            seen += Seen(req, text)
            onRequest?.invoke(seen.last())
            val a = answers.removeFirstOrNull() ?: Answer(500, """{"code":"no_answer"}""")
            if (a.fail) throw IOException("dropped")
            val body = if (a.dropBody) {
                object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): okio.BufferedSource = object : okio.Source {
                        override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("reset")
                        override fun timeout() = okio.Timeout.NONE
                        override fun close() = Unit
                    }.buffer()
                }
            } else {
                a.body.toResponseBody("application/json".toMediaType())
            }
            val b = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(a.code).message("x").body(body)
            a.headers.forEach { (k, v) -> b.addHeader(k, v) }
            b.build()
        },
    ).build()

    fun api(clock: ServerClock = ServerClock { 0 }) = OlsApi(Http("https://ols.test/", client, clock))
}

class OlsApiTest {
    private val pub = ByteArray(32) { 3 }

    @Test fun tokenSendsTheDeviceNameWithoutBearerAndReadsALenientUser() = runBlocking {
        val w = FakeWire().answer(
            200,
            """{"token":"T","expiresAt":"2027-01-01T00:00:00Z","user":{"id":"u1","email":"a@b.c","settings":{"x":1.5,"y":null}}}""",
        )
        val r = w.api().token("a@b.c", "pw", "Pixel 8")
        assertEquals("T", r.token)
        assertEquals(User("u1", "a@b.c"), r.user)
        val s = w.seen.single()
        assertEquals("POST", s.request.method)
        assertEquals("https://ols.test/api/auth/token", s.request.url.toString())
        assertNull(s.header("Authorization"))
        assertEquals("Pixel 8", s.json.getString("deviceName"))
    }

    @Test fun registerFetchesCsrfAndSendsItAsHeaderAndCookieThenEndsTheCookieSession() = runBlocking {
        val w = FakeWire()
            .answer(200, """{"headerName":"X-XSRF-TOKEN","token":"abc"}""")
            .answer(201, """{"id":"u1","email":"a@b.c"}""", mapOf("Set-Cookie" to "ols_session=JWT; Path=/; HttpOnly"))
            .answer(204)
        w.api().register("a@b.c", "pw", "A", inviteToken = " inv ")
        assertEquals("/api/auth/csrf", w.seen[0].request.url.encodedPath)
        val reg = w.seen[1]
        assertEquals("abc", reg.header("X-XSRF-TOKEN"))
        assertEquals("XSRF-TOKEN=abc", reg.header("Cookie"))
        assertEquals("inv", reg.json.getString("inviteToken"))
        assertEquals("/api/auth/logout", w.seen[2].request.url.encodedPath)
        assertTrue(w.seen[2].header("Cookie")!!.contains("ols_session=JWT"))
    }

    @Test fun theCsrfValueComesFromTheXsrfCookieWhenTheServerSetsOne() = runBlocking {
        val w = FakeWire()
            .answer(200, """{"headerName":"X-XSRF-TOKEN","token":"masked"}""", mapOf("Set-Cookie" to "XSRF-TOKEN=raw123; Path=/"))
            .answer(201, """{"id":"u1","email":"a@b.c"}""")
        w.api().register("a@b.c", "pw", "A", null)
        assertEquals("raw123", w.seen[1].header("X-XSRF-TOKEN"))
        assertEquals("XSRF-TOKEN=raw123", w.seen[1].header("Cookie"))
        assertFalse(w.seen[1].json.has("inviteToken"))
    }

    @Test fun pairCreateAndPollSendNoBearerAndPollCarriesTheSecret() = runBlocking {
        val w = FakeWire()
            .answer(200, """{"id":"p 1","code":"ABCD2345","secret":"S","expiresAt":"x"}""")
            .answer(200, """{"status":"claimed","claimerCommit":"C","nonce":null,"accountEmail":"a@b.c","expiresAt":"x"}""")
            .answer(204)
        val api = w.api()
        val c = api.pairCreate(pub, "Phone", replaces = "old" to "oldsecret")
        assertEquals("ABCD2345", c.code)
        val create = w.seen[0]
        assertNull(create.header("Authorization"))
        assertNull(create.header("X-Pair-Secret"))
        assertEquals(B64.encode(pub), create.json.getString("newPub"))
        assertEquals("android", create.json.getString("kind"))
        assertEquals("oldsecret", create.json.getJSONObject("replaces").getString("secret"))

        val p = api.pairPoll(c.id, c.secret)
        assertEquals("C", p.claimerCommit)
        assertNull(p.nonce) // JSON null is absent, not the string "null"
        assertEquals("a@b.c", p.accountEmail)
        assertEquals("/api/pair/p%201", w.seen[1].request.url.encodedPath)
        assertEquals("S", w.seen[1].header("X-Pair-Secret"))
        assertNull(w.seen[1].header("Authorization"))

        api.pairReady(c.id, c.secret, ByteArray(32) { 1 })
        assertEquals("S", w.seen[2].header("X-Pair-Secret"))
        assertEquals(B64.encode(ByteArray(32) { 1 }), w.seen[2].json.getString("nonce"))
    }

    @Test fun claimerCallsUseTheBearerAndNeverThePairSecret() = runBlocking {
        val w = FakeWire()
            .answer(200, """{"id":"p1","newPub":"N","name":"Phone","kind":"android"}""")
            .answer(200, """{"status":"ready","nonce":"Tm9uY2U=","expiresAt":"x"}""")
            .answer(204).answer(204)
        val api = w.api()
        api.pairClaim("TOK", "ABCD-2345", "COMMIT")
        api.pairClaimerView("TOK", "p1")
        api.pairReveal("TOK", "p1", pub)
        api.pairApprove("TOK", "p1", "SEALED")
        for (s in w.seen) {
            assertEquals("Bearer TOK", s.header("Authorization"))
            assertNull(s.header("X-Pair-Secret"))
        }
        assertEquals("COMMIT", w.seen[0].json.getString("claimerCommit"))
        assertEquals("SEALED", w.seen[3].json.getString("sealedRoot"))
    }

    @Test fun bodylessClaimConflictsAreRenamedButServerCodesStay() = runBlocking {
        val w = FakeWire().answer(409).answer(410).answer(409, """{"status":409,"code":"no_device","detail":"Register first"}""")
        val api = w.api()
        assertEquals("already_claimed", codeOf { api.pairClaim("T", "X", "C") })
        assertEquals("expired", codeOf { api.pairClaim("T", "X", "C") })
        assertEquals("no_device", codeOf { api.pairClaim("T", "X", "C") })
    }

    @Test fun errorsMapToTheApiCodes() = runBlocking {
        val w = FakeWire()
            .answer(401)
            .answer(429, """{"code":"rate_limited","detail":"Slow down"}""", mapOf("Retry-After" to "30"))
            .answer(400, """{"code":"validation","detail":"Check","fieldErrors":{"email":"Taken"}}""")
            .dropConnection()
        val api = w.api()
        val e401 = errorOf { api.me("T") }
        assertEquals(401 to "unauthorized", e401.status to e401.code)
        val e429 = errorOf { api.me("T") }
        assertEquals(30L, e429.retryAfterSeconds)
        assertEquals("Slow down", e429.message)
        assertEquals("Taken", errorOf { api.me("T") }.fieldErrors["email"])
        val net = errorOf { api.me("T") }
        assertEquals(0 to ApiError.NETWORK, net.status to net.code)
    }

    /** Review M4: a drop while reading the body, or a reply missing a part, is an ApiError, never a crash. */
    @Test fun aDropMidBodyAndAMalformedReplyAreApiErrors() = runBlocking {
        val w = FakeWire().dropMidBody().answer(200, """{"token":"T"}""").answer(200, "[1]")
        val api = w.api()
        assertEquals(0 to "network", errorOf { api.me("T") }.let { it.status to it.code })
        assertEquals("bad_reply", codeOf { api.token("a", "b", "c") })
        assertEquals("bad_reply", codeOf { api.listDevices("T") })
    }

    /** Minor (phase 2c): no redirect is followed (a bearer or pair secret must not be replayed elsewhere). */
    @Test fun redirectsAreNeverFollowed() {
        val http = Http("https://ols.test", OkHttpClient(), ServerClock { 0 })
        assertFalse(http.client.followRedirects)
        assertFalse(http.client.followSslRedirects)
    }

    /** Minor (phase 2c): a reply over 1 MB is refused, not read into memory or cut short silently. */
    @Test fun aReplyOverOneMegabyteIsRefused() = runBlocking {
        val big = "\"" + "a".repeat(1 shl 20) + "\""
        val ok = "\"" + "a".repeat((1 shl 20) - 2) + "\""
        val w = FakeWire().answer(200, big).answer(200, ok)
        val http = Http("https://ols.test", w.client, ServerClock { 0 })
        val e = runCatching { http.send("GET", "/x") }.exceptionOrNull() as ApiError
        assertEquals(200 to "bad_reply", e.status to e.code)
        assertEquals(ok.length - 2, (http.send("GET", "/x").body as String).length)
    }

    /**
     * Phase 4 review (high 1): a relay page over the 1 MiB answer cap (two sealed batches of 600 KB) is asked for
     * again in smaller pages, never refused for good (the cursor would never move).
     */
    @Test fun aRelayPageOverTheCapIsFetchedInSmallerPages() = runBlocking {
        fun env(n: Int) = """{"v":1,"from":"dev-b","seq":$n,"sealed":"${"A".repeat(600_000)}","sig":"c2ln"}"""
        val w = FakeWire()
            .answer(200, """{"items":[{"id":1,"from":"dev-b","envelope":${env(1)}},{"id":2,"from":"dev-b","envelope":${env(2)}}],"more":false}""")
            .answer(200, """{"items":[{"id":1,"from":"dev-b","envelope":${env(1)}}],"more":true}""")
        val page = w.api().fetchBatches("T", 0)
        assertEquals(listOf(1L), page.items.map { it.id })
        assertEquals(1L, page.items.single().envelope!!.seq)
        assertTrue(page.more)
        assertEquals(listOf("limit=200", "limit=100"), w.seen.map { it.request.url.query!!.substringAfter("&") })
    }

    /** Review follow-up 8 (PR #11): an oversized error body is dropped, but its status still says what failed. */
    @Test fun anOversizedErrorBodyKeepsItsStatusAndCode() = runBlocking {
        val big = "x".repeat((1 shl 20) + 2)
        val w = FakeWire().answer(401, big).answer(410, big).answer(429, big, mapOf("Retry-After" to "9"))
        val http = Http("https://ols.test", w.client, ServerClock { 0 })
        val e401 = runCatching { http.send("GET", "/x") }.exceptionOrNull() as ApiError
        assertEquals(401 to "unauthorized", e401.status to e401.code)
        val e410 = runCatching { http.send("GET", "/x") }.exceptionOrNull() as ApiError
        assertEquals(410 to "gone", e410.status to e410.code)
        val e429 = runCatching { http.send("GET", "/x") }.exceptionOrNull() as ApiError
        assertEquals(Triple(429, "rate_limited", 9L), Triple(e429.status, e429.code, e429.retryAfterSeconds))
    }

    /** Review follow-up 8 (PR #11): no build talks to a server in the clear. */
    @Test fun everyBuildsServerUrlIsHttpsOrEmpty() {
        assertTrue(com.onelifestack.android.BuildConfig.SERVER_URL.let { it.isEmpty() || it.startsWith("https://") })
        val gradle = java.io.File("build.gradle.kts").readText()
        val urls = Regex("""buildConfigField\("String",\s*"SERVER_URL",\s*"\\"([^"\\]*)\\""\)""").findAll(gradle).map { it.groupValues[1] }.toList()
        assertEquals("debug and release each set one", 2, urls.size)
        for (u in urls) assertTrue(u, u.isEmpty() || u.startsWith("https://"))
    }

    /** Minor (phase 2c): cancelling a sign-up during its best-effort logout cancels it, it isn't swallowed. */
    @Test fun aCancelDuringTheRegisterLogoutIsNotSwallowed() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<kotlinx.coroutines.Job>()
        val w = FakeWire()
            .answer(200, """{"headerName":"X-XSRF-TOKEN","token":"abc"}""")
            .answer(201, """{"id":"u1","email":"a@b.c"}""", mapOf("Set-Cookie" to "ols_session=JWT; Path=/"))
            .answer(204)
        w.onRequest = { if (it.request.url.encodedPath == "/api/auth/logout") runBlocking { started.await() }.cancel() }
        val after = java.util.concurrent.atomic.AtomicBoolean(false)
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            w.api().register("a@b.c", "pw", "A", null)
            after.set(true)
        }
        started.complete(job)
        job.join()
        assertFalse("register returned normally after the cancel", after.get())
    }

    @Test fun theVaultCheckReadsNoneOrABlobAndAConflictingPutIsFalse() = runBlocking {
        val w = FakeWire().answer(200, "{}").answer(200, """{"check":"QUJD"}""").answer(204).answer(409, """{"code":"exists"}""")
        val api = w.api()
        assertEquals(ServerCheck.None, api.getCheck("T"))
        assertEquals(ServerCheck.Blob("QUJD"), api.getCheck("T"))
        assertTrue(api.putCheck("T", "QUJD"))
        assertFalse(api.putCheck("T", "QUJD"))
        assertEquals("PUT", w.seen[2].request.method)
    }

    @Test fun aFailedCheckReadThrowsInsteadOfMeaningNone() = runBlocking {
        val w = FakeWire().answer(500)
        assertEquals("error", codeOf { w.api().getCheck("T") })
    }

    @Test fun registerDeviceSendsAndroidKeysAndTheRebindProof() = runBlocking {
        val w = FakeWire().answer(200, """{"id":"d1","name":"P","kind":"android","boxPub":"B","signPub":"S","current":true,"live":true}""")
        val d = w.api().registerDevice("T", "P", pub, pub, RebindBody("d1", 1234, "SIG"))
        assertEquals("d1", d.id)
        val body = w.seen.single().json
        assertEquals("android", body.getString("kind"))
        assertEquals(1234L, body.getJSONObject("rebind").getLong("at"))
        assertEquals("Bearer T", w.seen.single().header("Authorization"))
    }

    @Test fun theServerClockFollowsTheDateHeaderOnAMonotonicClock() = runBlocking {
        var elapsed = 1_000L
        val clock = ServerClock { elapsed }
        assertNull(clock.nowMs())
        val w = FakeWire().answer(200, """{"id":"u","email":"e"}""", mapOf("Date" to "Mon, 01 Dec 2025 00:00:00 GMT"))
        w.api(clock).me("T")
        elapsed += 2_500
        assertEquals(1_764_547_202_500, clock.nowMs())
    }

    private suspend fun errorOf(block: suspend () -> Unit): ApiError {
        try {
            block()
        } catch (e: ApiError) {
            return e
        }
        fail("no ApiError")
        throw AssertionError()
    }

    private suspend fun codeOf(block: suspend () -> Unit) = errorOf(block).code
}
