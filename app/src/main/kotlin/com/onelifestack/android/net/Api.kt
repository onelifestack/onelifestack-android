package com.onelifestack.android.net

import com.onelifestack.android.account.ServerCheck
import com.onelifestack.android.contract.B64
import com.onelifestack.android.contract.Envelope
import com.onelifestack.android.contract.Json
import com.onelifestack.android.sync.RelayItem
import com.onelifestack.android.sync.RelayPage
import org.json.JSONArray
import org.json.JSONObject

/*
 * docs/API.md (vendored from onelifestack-app): Auth, Account vault check, Devices and Pairing, as typed calls.
 * Keys, commits, nonces, secrets and sealed roots are standard base64 on the wire.
 */

data class User(val id: String, val email: String)

class TokenReply(val token: String, val user: User) {
    override fun toString() = "TokenReply(user=$user)"
}

data class DeviceView(
    val id: String,
    val name: String,
    val kind: String,
    val boxPub: String,
    val signPub: String,
    val current: Boolean,
    val live: Boolean,
    /** False: sync paused for this device (it keeps receiving but can't send). */
    val sync: Boolean = true,
    /** ISO-8601 text as the server sends it, or null. */
    val lastSeenAt: String? = null,
)

/** One other device's latest presence ping (`GET /api/relay/presence`): still sealed. */
data class PresenceItem(val device: String, val sealed: String, val at: String?)

/** `rebind` of `POST /api/devices` (docs/API.md "Re-bind"). */
data class RebindBody(val deviceId: String, val at: Long, val sig: String)

class PairCreated(val id: String, val code: String, val secret: String, val expiresAt: String?) {
    override fun toString() = "PairCreated($id, $code)"
}

/** The new device's poll, `GET /api/pair/{id}` with `X-Pair-Secret`. */
class PairPoll(
    val status: String,
    val claimerCommit: String?,
    val nonce: String?,
    val claimerPub: String?,
    val sealedRoot: String?,
    val token: String?,
    val accountEmail: String?,
)

data class PairClaimed(val id: String, val newPub: String, val name: String, val kind: String)

data class ClaimerPoll(val status: String, val nonce: String?)

/** Everything the account and pairing flows need from the server; faked in the JVM tests. */
interface ServerApi {
    /** The server's time now, from the latest `Date` header; null before any answer. */
    fun serverNowMs(): Long?

    suspend fun register(email: String, password: String, displayName: String, inviteToken: String?)
    suspend fun token(email: String, password: String, deviceName: String): TokenReply
    suspend fun me(token: String): User

    /** `DELETE /api/auth/session`: ends this token's own session. */
    suspend fun endSession(token: String)

    suspend fun getCheck(token: String): ServerCheck

    /** False when the account already has one (409 `exists`). */
    suspend fun putCheck(token: String, check: String): Boolean

    suspend fun listDevices(token: String): List<DeviceView>
    suspend fun registerDevice(
        token: String,
        name: String,
        boxPub: ByteArray,
        signPub: ByteArray,
        rebind: RebindBody?,
    ): DeviceView

    /** `PATCH /api/devices/{id}` `{name}`: this device's name as the person chose it in onboarding. */
    suspend fun renameDevice(token: String, id: String, name: String): DeviceView

    /** `PATCH /api/devices/{id}` `{sync}`: false pauses this device's sync (its mailbox keeps filling). */
    suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView

    // ---- relay (docs/API.md "Relay"): sealed envelopes only ----

    /** `POST /api/relay/batches`; [to] null = every other live device. The ids that got a copy. */
    suspend fun sendBatch(token: String, envelope: Envelope, to: List<String>?): List<String>

    /** `GET /api/relay/batches?after=&limit=200`, oldest first. */
    suspend fun fetchBatches(token: String, after: Long): RelayPage

    /** `POST /api/relay/ack`: drops this device's batches up to [upTo]. */
    suspend fun ack(token: String, upTo: Long)

    suspend fun pairCreate(newPub: ByteArray, name: String, replaces: Pair<String, String>?): PairCreated
    suspend fun pairPoll(id: String, secret: String): PairPoll
    suspend fun pairReady(id: String, secret: String, nonce: ByteArray)
    suspend fun pairClaim(token: String, code: String, claimerCommit: String): PairClaimed
    suspend fun pairClaimerView(token: String, id: String): ClaimerPoll
    suspend fun pairReveal(token: String, id: String, claimerPub: ByteArray)
    suspend fun pairApprove(token: String, id: String, sealedRoot: String)

    /** `DELETE /api/devices/{id}`: ends that device's session, marks it unlinked, deletes its mailbox. */
    suspend fun unlinkDevice(token: String, id: String): Unit = throw UnsupportedOperationException("unlinkDevice")

    /** The other live devices' latest pings, up to 10 minutes old. */
    suspend fun getPresence(token: String): List<PresenceItem> = emptyList()

    /** Replaces this device's latest ping (409 `sync_paused` while paused). */
    suspend fun putPresence(token: String, sealed: String) = Unit
}

/** [ServerApi] over [Http]. */
class OlsApi(private val http: Http) : ServerApi {
    override fun serverNowMs(): Long? = http.clock.nowMs()

    override suspend fun register(email: String, password: String, displayName: String, inviteToken: String?) {
        // /register is public but not exempt from CSRF: fetch the token, send it as cookie and header.
        // API.md: the header carries the value of the XSRF-TOKEN cookie; the JSON token is the fallback.
        val reply = http.send("GET", "/api/auth/csrf")
        val csrf = reply.obj()
        val header = csrf.str("headerName") ?: "X-XSRF-TOKEN"
        val cookie = reply.headers.values("Set-Cookie").firstOrNull { it.startsWith("XSRF-TOKEN=") }
            ?.substringAfter('=')?.substringBefore(';')?.takeIf { it.isNotEmpty() }
        val value = cookie ?: csrf.str("token") ?: throw badReply()
        val body = JSONObject().put("email", email).put("password", password).put("displayName", displayName)
        inviteToken?.takeIf { it.isNotBlank() }?.let { body.put("inviteToken", it.trim()) }
        val registered = http.send("POST", "/api/auth/register", body, headers = mapOf(header to value, "Cookie" to "XSRF-TOKEN=$value"))
        // The register call also opened a browser-style session (a cookie we don't keep): end it, best effort.
        val session = registered.headers.values("Set-Cookie").firstOrNull { it.startsWith("ols_session=") }?.substringBefore(';')
        if (session != null) {
            try {
                http.send("POST", "/api/auth/logout", headers = mapOf(header to value, "Cookie" to "XSRF-TOKEN=$value; $session"))
            } catch (e: ApiError) {
                // best effort; a cancel is not caught, so it still cancels the sign-up
            }
        }
    }

    override suspend fun token(email: String, password: String, deviceName: String): TokenReply {
        val body = JSONObject().put("email", email).put("password", password).put("deviceName", deviceName.take(80))
        val o = http.send("POST", "/api/auth/token", body).obj()
        return TokenReply(o.need("token"), user(o.optJSONObject("user") ?: throw badReply()))
    }

    override suspend fun me(token: String): User = user(http.send("GET", "/api/auth/me", bearer = token).obj())

    override suspend fun endSession(token: String) {
        http.send("DELETE", "/api/auth/session", bearer = token)
    }

    override suspend fun getCheck(token: String): ServerCheck {
        val o = http.send("GET", "/api/account/vault-check", bearer = token).body as? JSONObject
        return o?.str("check")?.let { ServerCheck.Blob(it) } ?: ServerCheck.None
    }

    override suspend fun putCheck(token: String, check: String): Boolean =
        try {
            http.send("PUT", "/api/account/vault-check", JSONObject().put("check", check), bearer = token)
            true
        } catch (e: ApiError) {
            if (e.status == 409) false else throw e
        }

    override suspend fun listDevices(token: String): List<DeviceView> {
        val a = http.send("GET", "/api/devices", bearer = token).arr()
        return (0 until a.length()).map { device(a.optJSONObject(it) ?: throw badReply()) }
    }

    override suspend fun registerDevice(
        token: String,
        name: String,
        boxPub: ByteArray,
        signPub: ByteArray,
        rebind: RebindBody?,
    ): DeviceView {
        val body = JSONObject().put("name", name.take(80)).put("kind", KIND)
            .put("boxPub", B64.encode(boxPub)).put("signPub", B64.encode(signPub))
        rebind?.let { body.put("rebind", JSONObject().put("deviceId", it.deviceId).put("at", it.at).put("sig", it.sig)) }
        return device(http.send("POST", "/api/devices", body, bearer = token).obj())
    }

    override suspend fun renameDevice(token: String, id: String, name: String): DeviceView =
        device(http.send("PATCH", "/api/devices/${seg(id)}", JSONObject().put("name", name.take(80)), bearer = token).obj())

    override suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView =
        device(http.send("PATCH", "/api/devices/${seg(id)}", JSONObject().put("sync", sync), bearer = token).obj())

    override suspend fun sendBatch(token: String, envelope: Envelope, to: List<String>?): List<String> {
        val body = JSONObject().put("to", to?.let { JSONArray(it) } ?: JSONObject.NULL)
            .put("envelope", JSONObject(Json.stringify(envelope.toJson())))
        val a = http.send("POST", "/api/relay/batches", body, bearer = token).obj().optJSONArray("delivered") ?: throw badReply()
        return (0 until a.length()).map { a.getString(it) }
    }

    /** Batches per page; halved for the rest of this process whenever a page is over the 1 MiB answer cap. */
    @Volatile private var pageLimit = 200

    override suspend fun fetchBatches(token: String, after: Long): RelayPage {
        while (true) {
            val limit = pageLimit
            try {
                return fetchPage(token, after, limit)
            } catch (e: ApiError) {
                // one sealed batch is at most 900 KiB (SyncEngine.MAX_BYTES), so a page of one always fits
                if (e.code != Http.TOO_LARGE || limit <= 1) throw e
                pageLimit = maxOf(1, limit / 2)
            }
        }
    }

    private suspend fun fetchPage(token: String, after: Long, limit: Int): RelayPage {
        val o = http.send("GET", "/api/relay/batches?after=$after&limit=$limit", bearer = token, tooLarge = Http.TOO_LARGE).obj()
        val a = o.optJSONArray("items") ?: throw badReply()
        val items = (0 until a.length()).map { i ->
            val it = a.optJSONObject(i) ?: throw badReply()
            val env = it.optJSONObject("envelope")?.let { e -> runCatching { Envelope.fromText(e.toString()) }.getOrNull() }
            RelayItem(it.optLong("id", -1).takeIf { id -> id >= 0 } ?: throw badReply(), it.need("from"), env)
        }
        return RelayPage(items, o.optBoolean("more", false))
    }

    override suspend fun ack(token: String, upTo: Long) {
        http.send("POST", "/api/relay/ack", JSONObject().put("upTo", upTo), bearer = token)
    }

    override suspend fun pairCreate(newPub: ByteArray, name: String, replaces: Pair<String, String>?): PairCreated {
        val body = JSONObject().put("newPub", B64.encode(newPub)).put("name", name.take(80)).put("kind", KIND)
        replaces?.let { (id, secret) -> body.put("replaces", JSONObject().put("id", id).put("secret", secret)) }
        val o = http.send("POST", "/api/pair", body).obj()
        return PairCreated(o.need("id"), o.need("code"), o.need("secret"), o.str("expiresAt"))
    }

    override suspend fun pairPoll(id: String, secret: String): PairPoll {
        val o = http.send("GET", "/api/pair/${seg(id)}", headers = mapOf(SECRET to secret)).obj()
        return PairPoll(
            o.need("status"), o.str("claimerCommit"), o.str("nonce"), o.str("claimerPub"),
            o.str("sealedRoot"), o.str("token"), o.str("accountEmail"),
        )
    }

    override suspend fun pairReady(id: String, secret: String, nonce: ByteArray) {
        http.send("POST", "/api/pair/${seg(id)}/ready", JSONObject().put("nonce", B64.encode(nonce)), headers = mapOf(SECRET to secret))
    }

    override suspend fun pairClaim(token: String, code: String, claimerCommit: String): PairClaimed {
        val body = JSONObject().put("code", code).put("claimerCommit", claimerCommit)
        val o = try {
            http.send("POST", "/api/pair/claim", body, bearer = token).obj()
        } catch (e: ApiError) {
            // like the web: only a bodyless 409/410 is renamed; server codes (no_device, rate_limited ...) stay
            throw when {
                e.status == 409 && e.code == "conflict" -> ApiError(409, "already_claimed", e.message ?: "", e.retryAfterSeconds)
                e.status == 410 && e.code == "gone" -> ApiError(410, "expired", e.message ?: "", e.retryAfterSeconds)
                else -> e
            }
        }
        return PairClaimed(o.need("id"), o.need("newPub"), o.str("name") ?: "", o.str("kind") ?: "")
    }

    override suspend fun pairClaimerView(token: String, id: String): ClaimerPoll {
        val o = http.send("GET", "/api/pair/${seg(id)}/claimer", bearer = token).obj()
        return ClaimerPoll(o.need("status"), o.str("nonce"))
    }

    override suspend fun pairReveal(token: String, id: String, claimerPub: ByteArray) {
        http.send("POST", "/api/pair/${seg(id)}/reveal", JSONObject().put("claimerPub", B64.encode(claimerPub)), bearer = token)
    }

    override suspend fun pairApprove(token: String, id: String, sealedRoot: String) {
        http.send("POST", "/api/pair/${seg(id)}/approve", JSONObject().put("sealedRoot", sealedRoot), bearer = token)
    }

    override suspend fun unlinkDevice(token: String, id: String) {
        http.send("DELETE", "/api/devices/${seg(id)}", bearer = token)
    }

    override suspend fun getPresence(token: String): List<PresenceItem> {
        val a = http.send("GET", "/api/relay/presence", bearer = token).arr()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            PresenceItem(o.str("device") ?: return@mapNotNull null, o.str("sealed") ?: return@mapNotNull null, o.str("at"))
        }
    }

    override suspend fun putPresence(token: String, sealed: String) {
        http.send("PUT", "/api/relay/presence", JSONObject().put("sealed", sealed), bearer = token)
    }

    companion object {
        const val KIND = "android"
        const val SECRET = "X-Pair-Secret"

        private fun seg(id: String) = java.net.URLEncoder.encode(id, "UTF-8").replace("+", "%20")

        private fun badReply() = ApiError(200, "bad_reply", "The server sent an answer this app can't read.")

        private fun JSONObject.need(name: String): String = str(name) ?: throw badReply()

        private fun user(o: JSONObject) = User(o.need("id"), o.need("email"))

        private fun device(o: JSONObject) = DeviceView(
            o.need("id"), o.str("name") ?: "", o.str("kind") ?: "", o.str("boxPub") ?: "", o.str("signPub") ?: "",
            o.optBoolean("current", false), o.optBoolean("live", true), o.optBoolean("sync", true),
            o.str("lastSeenAt"),
        )
    }
}
