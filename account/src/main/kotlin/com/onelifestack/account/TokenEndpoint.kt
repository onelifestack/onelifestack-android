package com.onelifestack.account

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resumeWithException

/**
 * What the token endpoint gave. [refresh] null: none came back (keep the one held). [email] is the `email` claim of
 * the ID token of a code exchange (display only), null when there is none. Never logged.
 */
data class Tokens(val access: String, val refresh: String?, val expiresInSec: Long, val email: String? = null) {
    override fun toString() = "Tokens(expiresIn=$expiresInSec)"
}

/**
 * The accounts host said no to a code or a refresh token (400 `invalid_grant`, or 401): the sign-in is over. Only
 * this ends a sign-in; a network failure or a server error is an [IOException] and keeps it.
 */
class TokenRefused(val error: String) : Exception(error) {
    companion object {
        /**
         * The refresh token was refused because this device was unlinked from the account on another device or
         * browser (a 401 problem+json with this `code`, docs/API.md "Errors"): the apps erase their local data on it.
         */
        const val DEVICE_UNLINKED = "device_unlinked"
    }
}

/**
 * This phone's sign-in ended because the device was unlinked from the account on another device or browser
 * ([TokenRefused.DEVICE_UNLINKED]). Not an `IOException` (that means "offline, keep everything") and not a plain
 * sign-out (that never erases): the app erases its local data and says so once.
 */
class DeviceUnlinked : Exception(TokenRefused.DEVICE_UNLINKED)

/** `POST /oauth2/token` as the public client `ols-android` (PKCE, no secret). */
interface TokenEndpoint {
    suspend fun exchange(code: String, verifier: String, redirectUri: String): Tokens

    /** Rotates: the [refreshToken] sent is dead once this answers; a reused one ends the whole sign-in. */
    suspend fun refresh(refreshToken: String): Tokens
}

/** The authorization server's addresses, from its discovery document. */
data class Endpoints(val issuer: String, val authorization: String, val token: String)

/**
 * `${accountsHost}/.well-known/openid-configuration`, read once per process. The issuer must be the host itself and
 * both endpoints must be https under it, so a document from elsewhere never sends the code or a token away.
 */
class Discovery(private val client: OkHttpClient, accountsHost: String) {
    private val host = accountsHost.trimEnd('/')
    @Volatile private var cached: Endpoints? = null

    suspend fun endpoints(): Endpoints {
        cached?.let { return it }
        if (!host.startsWith("https://") && !host.startsWith("http://")) throw IOException("no accounts host in this build")
        val o = client.newCall(Request.Builder().url("$host/.well-known/openid-configuration").get().build()).await().use { r ->
            if (!r.isSuccessful) throw IOException("discovery ${r.code}")
            json(r) ?: throw IOException("discovery unreadable")
        }
        val e = Endpoints(o.optString("issuer"), o.optString("authorization_endpoint"), o.optString("token_endpoint"))
        if (e.issuer.trimEnd('/') != host || !e.authorization.startsWith("$host/") || !e.token.startsWith("$host/")) {
            throw IOException("discovery: another issuer")
        }
        cached = e
        return e
    }
}

class HttpTokenEndpoint(
    private val client: OkHttpClient,
    private val endpoints: suspend () -> Endpoints,
    private val clientId: String = SignIn.CLIENT_ID,
) : TokenEndpoint {
    /** Any 400/401 refuses a code: nothing is stored yet, so the person just signs in again. */
    override suspend fun exchange(code: String, verifier: String, redirectUri: String): Tokens = post(
        "grant_type" to "authorization_code", "client_id" to clientId, "code" to code,
        "redirect_uri" to redirectUri, "code_verifier" to verifier,
        refused = { true },
    )

    /**
     * Only `invalid_grant` refuses a refresh token (it signs the phone out), or a 401 whose problem `code` is
     * `device_unlinked` ([TokenRefused.DEVICE_UNLINKED]: signed out, and the apps erase); any other 400/401 (a bad
     * request, a proxy's page during a deploy) is an [IOException] and every token is kept.
     */
    override suspend fun refresh(refreshToken: String): Tokens = post(
        "grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to refreshToken,
        refused = { it == "invalid_grant" || it == TokenRefused.DEVICE_UNLINKED },
    )

    private suspend fun post(vararg fields: Pair<String, String>, refused: (String?) -> Boolean): Tokens {
        val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val req = Request.Builder().url(endpoints().token).header("Accept", "application/json").post(form).build()
        return client.newCall(req).await().use { r ->
            val o = json(r)
            // OAuth's `error`, or (only for an unlinked device, on a 401) the problem details' `code`
            val unlinked = r.code == 401 && o?.optString("code") == TokenRefused.DEVICE_UNLINKED
            val error = if (unlinked) TokenRefused.DEVICE_UNLINKED else o?.optString("error")?.ifEmpty { null }
            when {
                (r.code == 400 || r.code == 401) && refused(error) -> throw TokenRefused(error ?: "invalid_grant")
                !r.isSuccessful -> throw IOException("token endpoint ${r.code}${error?.let { " $it" }.orEmpty()}")
                o == null -> throw IOException("token endpoint: unreadable answer")
            }
            val access = o!!.optString("access_token").ifEmpty { throw IOException("token endpoint: no access token") }
            Tokens(access, o.optString("refresh_token").ifEmpty { null }, o.optLong("expires_in", 900), emailOf(o.optString("id_token")))
        }
    }
}

/**
 * The `email` claim of an ID token: the second dot-separated part, base64url, a JSON object, a string of at most 254
 * characters; null for anything else. The signature is not checked: the token came from the token endpoint over TLS
 * and the email is only shown, never used for access. It is trimmed; blank, or with a control character, is null.
 * An answer over 64 KiB (an oversized ID token included) is refused whole by [json], like any token answer.
 */
internal fun emailOf(idToken: String): String? {
    val parts = idToken.split('.')
    if (parts.size != 3) return null
    return try {
        val payload = String(java.util.Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
        val email = JSONObject(payload).opt("email") as? String
        email?.trim()?.takeIf { it.isNotEmpty() && it.length <= 254 && it.none { c -> c.isISOControl() } }
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: JSONException) {
        null
    }
}

private fun json(r: Response): JSONObject? {
    val text = r.body?.let { b -> b.source().let { s -> if (s.request(64 * 1024 + 1L)) return null; s.buffer.readUtf8() } } ?: return null
    return try {
        JSONObject(text)
    } catch (e: JSONException) {
        null
    }
}

internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, r, _ -> r.close() }
        }

        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}
