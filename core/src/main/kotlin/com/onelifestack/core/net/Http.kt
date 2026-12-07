package com.onelifestack.core.net

import com.onelifestack.core.contract.Rebind
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import kotlin.coroutines.resumeWithException

/**
 * A failed call, keeping the server's problem-details `code` (docs/API.md "Errors"). Status 0 is "network": no
 * answer at all. A body without a code gets one from the status ([codeFor]), so callers can match on codes alone.
 */
class ApiError(
    val status: Int,
    val code: String,
    message: String,
    val retryAfterSeconds: Long? = null,
    val fieldErrors: Map<String, String> = emptyMap(),
    /**
     * For a 401 [DEVICE_UNLINKED] answer: the bearer token that very call sent ([Http.send] sets it), so the caller
     * can tell the token's holder which sign-in ended (not whichever token was handed out last). Never in
     * [toString] or the message; not to be logged or stored.
     */
    val refusedBearer: String? = null,
) : Exception(message) {
    override fun toString() = "ApiError($status, $code)"

    /** This error, about the call that sent [bearer] ([refusedBearer]). */
    fun about(bearer: String?): ApiError = ApiError(status, code, message.orEmpty(), retryAfterSeconds, fieldErrors, bearer)

    companion object {
        const val NETWORK = "network"

        /**
         * 401 `device_unlinked` (docs/API.md "Errors"): this device was unlinked from the account on another device or
         * browser. The only 401 that means "erase this device's local data"; every other 401 means "sign in again".
         */
        const val DEVICE_UNLINKED = "device_unlinked"

        fun codeFor(status: Int): String = when (status) {
            401 -> "unauthorized"
            403 -> "forbidden"
            404 -> "not_found"
            409 -> "conflict"
            410 -> "gone"
            429 -> "rate_limited"
            else -> "error"
        }
    }
}

/**
 * The server's clock from the `Date` header of the latest answer, carried forward on a monotonic clock
 * (`SystemClock.elapsedRealtime` in the app), so a re-bind proof can be dated in server time (docs/API.md "Re-bind").
 */
class ServerClock(private val elapsedMs: () -> Long) {
    private var serverAt: Long? = null
    private var seenAt = 0L

    @Synchronized
    fun seen(dateHeader: String?) {
        val t = Rebind.serverTimeMs(dateHeader) ?: return
        serverAt = t
        seenAt = elapsedMs()
    }

    /** Null until an answer with a usable `Date` header was seen. */
    @Synchronized
    fun nowMs(): Long? = serverAt?.let { it + maxOf(0, elapsedMs() - seenAt) }
}

/**
 * Where bearer tokens come from (phase 1b: the account's [com.onelifestack.account.TokenHolder]). An access token
 * lasts 15 minutes, so a caller's string may be stale: [fresh] swaps it for the holder's current one (refreshing near
 * the end), and after a 401 [renew] refreshes once if it is still current. Either may throw an `IOException`.
 */
interface Bearers {
    suspend fun fresh(token: String): String

    /** Null: nothing to renew with (signed out, or an old device token); the 401 stands. */
    suspend fun renew(failed: String): String?
}

/**
 * JSON over OkHttp, off the main thread (OkHttp's own threads), cancelled with the coroutine. No cookies are kept;
 * a bearer token or `X-Pair-Secret` is added only where a caller passes one. Redirects are never followed (a 3xx is
 * an error, so a secret header is never replayed to another place), and a reply body over [MAX_BODY] is refused.
 */
class Http(baseUrl: String, client: OkHttpClient, val clock: ServerClock, private val bearers: Bearers? = null) {
    private val base = baseUrl.trimEnd('/')

    /** The client actually used: the caller's, with redirects off. */
    val client: OkHttpClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    class Reply(val status: Int, val body: Any?, val headers: okhttp3.Headers) {
        fun obj(): JSONObject = body as? JSONObject ?: throw ApiError(status, "bad_reply", "The server sent an answer this app can't read.")
        fun arr(): JSONArray = body as? JSONArray ?: throw ApiError(status, "bad_reply", "The server sent an answer this app can't read.")
    }

    suspend fun send(
        method: String,
        path: String,
        body: JSONObject? = null,
        bearer: String? = null,
        headers: Map<String, String> = emptyMap(),
        /** A successful answer longer than this is refused (never buffered) with [tooLarge] as its code. */
        maxBody: Long = MAX_BODY,
        tooLarge: String = "bad_reply",
    ): Reply {
        if (base.isEmpty()) throw ApiError(0, "no_server", "This build has no server set.")
        val h = bearers
        if (bearer == null || h == null) return sendOnce(method, path, body, bearer, headers, maxBody, tooLarge)
        val first = try {
            h.fresh(bearer)
        } catch (e: IOException) {
            throw networkError()
        }
        return try {
            sendOnce(method, path, body, first, headers, maxBody, tooLarge)
        } catch (e: ApiError) {
            if (e.status != 401) throw e
            if (e.code == ApiError.DEVICE_UNLINKED) throw e.about(first) // no refresh can help
            // the access token ran out or was rotated by another caller: one retry with the renewed token
            val renewed = try {
                h.renew(first)
            } catch (io: IOException) {
                throw networkError()
            }
            if (renewed == null || renewed == first) throw e
            try {
                sendOnce(method, path, body, renewed, headers, maxBody, tooLarge)
            } catch (again: ApiError) {
                throw if (again.status == 401 && again.code == ApiError.DEVICE_UNLINKED) again.about(renewed) else again
            }
        }
    }

    private suspend fun sendOnce(
        method: String,
        path: String,
        body: JSONObject?,
        bearer: String?,
        headers: Map<String, String>,
        maxBody: Long,
        tooLarge: String,
    ): Reply {
        val b = Request.Builder().url(base + path).header("Accept", "application/json")
        bearer?.let { b.header("Authorization", "Bearer $it") }
        headers.forEach { (k, v) -> b.header(k, v) }
        val payload = when {
            body != null -> body.toString().toRequestBody(JSON)
            method == "GET" || method == "DELETE" -> null
            else -> ByteArray(0).toRequestBody(null)
        }
        b.method(method, payload)
        try {
            return client.newCall(b.build()).await().use { r ->
                clock.seen(r.header("Date"))
                // a drop mid-body is an IOException too; an oversized error body is dropped, its status still counts
                val text = r.body?.let { readCapped(it, r.code, refuse = r.isSuccessful, max = maxBody, code = tooLarge) }.orEmpty()
                val parsed = if (text.isBlank()) null else parse(text)
                if (!r.isSuccessful) throw problem(r, parsed)
                Reply(r.code, parsed, r.headers)
            }
        } catch (e: IOException) {
            throw networkError()
        }
    }

    private fun networkError() = ApiError(0, ApiError.NETWORK, "Can't reach OneLifeStack. Check your connection and try again.")

    private fun problem(r: Response, parsed: Any?): ApiError {
        val p = parsed as? JSONObject
        val code = p?.str("code") ?: ApiError.codeFor(r.code)
        val detail = p?.str("detail") ?: defaultMessage(r.code)
        val fields = LinkedHashMap<String, String>()
        p?.optJSONObject("fieldErrors")?.let { f -> f.keys().forEach { k -> f.str(k)?.let { fields[k] = it } } }
        val retry = r.header("Retry-After")?.trim()?.toLongOrNull()
        return ApiError(r.code, code, detail, retry, fields)
    }

    private fun defaultMessage(status: Int) = when (status) {
        401 -> "You're signed out. Sign in again."
        429 -> "Too many tries. Wait a little and try again."
        else -> "Something went wrong. Try again."
    }

    companion object {
        /** No answer of this API comes near it; anything bigger is refused, not buffered. */
        const val MAX_BODY = 1L shl 20

        /** A code a caller may ask for when a successful answer is over its cap (it then asks for less). */
        const val TOO_LARGE = "too_large_reply"

        private val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * UTF-8 text of at most [max] bytes. More is an error with [code] when [refuse] (a success must never be cut
         * short), else empty: an error's status then speaks alone (review follow-up 8, PR #11).
         */
        private fun readCapped(body: okhttp3.ResponseBody, status: Int, refuse: Boolean, max: Long, code: String): String {
            val source = body.source()
            if (source.request(max + 1)) {
                if (refuse) throw ApiError(status, code, "The server sent an answer this app can't read.")
                return ""
            }
            return source.buffer.readUtf8()
        }

        private fun parse(text: String): Any? =
            try {
                JSONTokener(text).nextValue()
            } catch (e: JSONException) {
                null
            }

        private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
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
    }
}

/** A string field, or null when it is absent or JSON null (org.json's optString would give "null" or ""). */
fun JSONObject.str(name: String): String? = if (has(name) && !isNull(name)) get(name).toString() else null
