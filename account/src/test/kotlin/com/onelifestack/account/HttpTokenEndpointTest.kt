package com.onelifestack.account

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** The token endpoint and discovery over OkHttp, answered by an interceptor (no network, no MockWebServer). */
class HttpTokenEndpointTest {
    private val seen = mutableListOf<Request>()
    private var answer: (Request) -> Pair<Int, String> = { 200 to "{}" }

    private val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val r = chain.request()
        seen += r
        val (code, body) = answer(r)
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun form(r: Request): Map<String, String> {
        val b = Buffer().also { r.body!!.writeTo(it) }.readUtf8()
        return b.split("&").associate { p ->
            val (k, v) = p.split("=", limit = 2)
            java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
        }
    }

    private val endpoint = HttpTokenEndpoint(client, { ENDPOINTS })

    @Test fun exchangeIsAFormPostAsAPublicClient() = runTest {
        answer = { 200 to """{"access_token":"a1","refresh_token":"r1","expires_in":899,"token_type":"Bearer"}""" }
        val t = endpoint.exchange("c1", "v".repeat(43), SignIn.REDIRECT_URI)
        assertEquals(Tokens("a1", "r1", 899), t)
        val r = seen.single()
        assertEquals("POST", r.method)
        assertEquals(ENDPOINTS.token, r.url.toString())
        assertEquals("application/x-www-form-urlencoded", r.body!!.contentType()!!.let { "${it.type}/${it.subtype}" })
        assertNull("no client secret", r.header("Authorization"))
        assertEquals(
            mapOf(
                "grant_type" to "authorization_code", "client_id" to "ols-android", "code" to "c1",
                "redirect_uri" to "com.onelifestack.app:/oauth2redirect", "code_verifier" to "v".repeat(43),
            ),
            form(r),
        )
    }

    @Test fun refreshSendsTheRefreshToken() = runTest {
        answer = { 200 to """{"access_token":"a2","refresh_token":"r2","expires_in":900}""" }
        assertEquals(Tokens("a2", "r2", 900), endpoint.refresh("r1"))
        assertEquals(mapOf("grant_type" to "refresh_token", "client_id" to "ols-android", "refresh_token" to "r1"), form(seen.single()))
    }

    private fun b64(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
    private fun idToken(payloadJson: String) = "${b64("""{"alg":"RS256"}""")}.${b64(payloadJson)}.sig"
    private fun answerWith(idToken: String?) {
        val id = idToken?.let { ""","id_token":"$it"""" }.orEmpty()
        answer = { 200 to """{"access_token":"a1","refresh_token":"r1","expires_in":899$id}""" }
    }

    @Test fun exchangeReadsTheEmailClaimFromTheIdToken() = runTest {
        answerWith(idToken("""{"email":"asha@example.com","name":"Asha"}"""))
        val t = endpoint.exchange("c1", "v".repeat(43), SignIn.REDIRECT_URI)
        assertEquals("asha@example.com", t.email)
        assertEquals("a1", t.access)
        assertEquals("r1", t.refresh)
    }

    @Test fun oddIdTokensGiveNoEmail() = runTest {
        val odd = listOf(
            null, "x", "a.b", "a.!!!not-base64!!!.c", idToken("[1,2]"), idToken("not json"),
            idToken("""{"email":42}"""), idToken("""{"email":"${"a".repeat(295)}@x.io"}"""), idToken("""{"name":"Asha"}"""),
        )
        for (id in odd) {
            answerWith(id)
            val t = endpoint.exchange("c1", "v".repeat(43), SignIn.REDIRECT_URI)
            assertNull("email from $id", t.email)
            assertEquals("a1", t.access)
            assertEquals("r1", t.refresh)
        }
    }

    @Test fun theEmailIsTrimmedAndOddOnesAreDropped() = runTest {
        fun email(v: String) = idToken("""{"email":${org.json.JSONObject.quote(v)}}""").let { answerWith(it); runBlocking { endpoint.exchange("c", "v", SignIn.REDIRECT_URI).email } }
        assertEquals("a@b.c", email("  a@b.c\n"))
        assertNull(email(""))
        assertNull(email("   "))
        assertNull(email("a@b\nc.d"))
        assertNull(email("a@b\u0000.c"))
        val at254 = "a".repeat(250) + "@b.c"
        assertEquals(254, at254.length)
        assertEquals(at254, email(at254))
        assertNull(email("a$at254"))
    }

    @Test fun anOversizedIdTokenFailsTheWholeExchange() = runTest {
        answerWith(idToken("""{"email":"a@b.c","pad":"${"x".repeat(70 * 1024)}"}"""))
        try {
            endpoint.exchange("c1", "v".repeat(43), SignIn.REDIRECT_URI)
            fail("an oversized answer was taken")
        } catch (e: IOException) {
            // same as any oversized token answer
        }
    }

    @Test fun refreshCarriesNoEmail() = runTest {
        answer = { 200 to """{"access_token":"a2","refresh_token":"r2","expires_in":900}""" }
        assertNull(endpoint.refresh("r1").email)
    }

    @Test fun aRefusedRefreshIsTokenRefused() = runTest {
        for (status in listOf(400, 401)) {
            answer = { status to """{"error":"invalid_grant"}""" }
            try {
                endpoint.refresh("r1")
                fail()
            } catch (e: TokenRefused) {
                assertEquals(if (status == 400) "invalid_grant" else "invalid_grant", e.error)
            }
        }
    }

    /**
     * Review (phase 1b, Important 2): only `invalid_grant` says the refresh token is dead. Another 400/401 (a bad
     * request, a proxy's HTML page during a deploy) says nothing about it: keep the tokens, try again later.
     */
    @Test fun onlyInvalidGrantRefusesARefresh() = runTest {
        for ((status, body) in listOf(400 to """{"error":"invalid_request"}""", 400 to "<html>Bad Request</html>", 401 to "")) {
            answer = { status to body }
            try {
                endpoint.refresh("r1")
                fail("$status $body")
            } catch (e: TokenRefused) {
                fail("$status $body signed out")
            } catch (e: IOException) {
                // kept: not a refusal
            }
        }
    }

    /** This phone was unlinked from another device: the refresh token is refused with that reason (problem+json). */
    @Test fun aDeviceUnlinkedRefreshIsRefusedAsUnlinked() = runTest {
        answer = { 401 to """{"status":401,"title":"Unauthorized","code":"device_unlinked","detail":"This device was unlinked"}""" }
        try {
            endpoint.refresh("r1")
            fail()
        } catch (e: TokenRefused) {
            assertEquals(TokenRefused.DEVICE_UNLINKED, e.error)
        }
    }

    @Test fun aServerErrorIsNotARefusal() = runTest {
        // a 500 or a 503 while the server restarts says nothing about the sign-in: try again later
        answer = { 503 to "" }
        try {
            endpoint.refresh("r1")
            fail()
        } catch (e: IOException) {
            // kept signed in
        }
    }

    @Test fun anAnswerWithoutAnAccessTokenIsRefusedAsUnreadable() = runTest {
        answer = { 200 to """{"refresh_token":"r2"}""" }
        try {
            endpoint.refresh("r1")
            fail()
        } catch (e: IOException) {
            // not a refusal: nothing was said about the sign-in
        }
    }

    @Test fun discoveryChecksTheIssuer() = runTest {
        answer = {
            200 to """{"issuer":"https://accounts.test","authorization_endpoint":"https://accounts.test/oauth2/authorize","token_endpoint":"https://accounts.test/oauth2/token","code_challenge_methods_supported":["S256"]}"""
        }
        val d = Discovery(client, "https://accounts.test/")
        assertEquals(ENDPOINTS, d.endpoints())
        assertEquals("https://accounts.test/.well-known/openid-configuration", seen.single().url.toString())
        d.endpoints()
        assertEquals("read once per process", 1, seen.size)

        answer = { 200 to """{"issuer":"https://evil.test","authorization_endpoint":"https://evil.test/a","token_endpoint":"https://evil.test/t"}""" }
        try {
            Discovery(client, "https://accounts.test").endpoints()
            fail("another issuer was taken")
        } catch (e: IOException) {
            // refused
        }
    }
}
