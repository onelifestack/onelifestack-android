package com.onelifestack.wellbeing.sync

import com.onelifestack.wellbeing.ui.Device
import com.onelifestack.account.DeviceUnlinked
import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonArray
import com.onelifestack.core.contract.JsonException
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.net.ApiError
import com.onelifestack.core.net.Http
import com.onelifestack.core.net.str
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * [EverydayApi] over the account's server (docs/API.md "Devices" and "Everyday data"), with the phone's account token
 * ([token]: the main app's sign-in when it is installed, else this app's own; null when signed out). Every failure is
 * an [ApiError]: signed out is 401 `signed_out` (no call made), a token that can't be refreshed now is status 0 like
 * any missing answer, and an answer this app can't read is `bad_reply`.
 *
 * [Http] speaks org.json and the records speak the contract's [Json], so changes cross over as text: the server keeps
 * them as sent, and a pulled change of a type this version doesn't know is kept as it came (the merge skips it), so it
 * still moves the cursor instead of stopping every pull after it.
 */
class HttpEverydayApi(private val http: Http, private val token: suspend () -> String?) : EverydayApi {
    /**
     * A 401 `device_unlinked` comes back with [ApiError.refusedBearer] set to the token this very call sent ([Http]
     * sets it for an API answer; here for a refresh refused as unlinked after the call was sent), or null when the
     * call never got a token.
     */
    private suspend fun send(method: String, path: String, body: JSONObject? = null): Http.Reply {
        var sent: String? = null
        return try {
            val t = try {
                token()
            } catch (e: IOException) { // the holder couldn't refresh (offline, cooling down)
                throw ApiError(0, ApiError.NETWORK, "Can't reach OneLifeStack. Check your connection and try again.")
            } ?: throw ApiError(401, SIGNED_OUT, "You're signed out. Sign in again.")
            sent = t
            http.send(method, path, body, bearer = t)
        } catch (e: DeviceUnlinked) {
            // the refresh (here or in the main app) said this device was unlinked elsewhere: as if the API had said it
            throw ApiError(401, ApiError.DEVICE_UNLINKED, "This ${Device.word} was unlinked from your account.").about(sent)
        }
    }

    override suspend fun devices(): List<DeviceView> {
        val r = send("GET", "/api/devices")
        val a = r.arr()
        return (0 until a.length()).map { device(r, a.optJSONObject(it)) }
    }

    override suspend fun register(name: String): DeviceView {
        // keyless: no boxPub/signPub, only the everyday log (docs/API.md)
        val r = send("POST", "/api/devices", JSONObject().put("name", name.take(80)).put("kind", "android").put("everyday", true))
        return device(r, r.obj())
    }

    override suspend fun setSync(id: String, on: Boolean): DeviceView {
        val r = send("PATCH", "/api/devices/$id", JSONObject().put("sync", on))
        return device(r, r.obj())
    }

    override suspend fun push(deviceId: String, changes: List<Change>): PushResult {
        val list = JSONArray(Json.stringify(JsonArray(changes.map { it.toJson() })))
        val r = send("POST", "/api/everyday/changes", JSONObject().put("deviceId", deviceId).put("changes", list))
        val o = r.obj()
        return PushResult(o.optInt("accepted"), o.optInt("skipped"))
    }

    override suspend fun pull(after: Long): EverydayPage {
        val r = send("GET", "/api/everyday/changes?after=$after&limit=${Outgoing.MAX_CHANGES}")
        val o = r.obj()
        val a = o.optJSONArray("items") ?: bad(r)
        val items = (0 until a.length()).map { i ->
            val it = a.optJSONObject(i) ?: bad(r)
            val c = it.optJSONObject("change") ?: bad(r)
            if (!it.has("seq")) bad(r)
            val body = if (c.has("body")) value(r, c.get("body")) else null
            EverydayItem(
                seq = it.optLong("seq"),
                deviceId = it.str("deviceId").orEmpty(),
                change = Change(c.str("t") ?: bad(r), c.str("id") ?: bad(r), c.str("hlc") ?: bad(r), body),
            )
        }
        return EverydayPage(items, o.optBoolean("more"), o.str("wipedAt"))
    }

    override suspend fun deleteAll(): String {
        val r = send("DELETE", "/api/everyday")
        return r.obj().str("wipedAt") ?: bad(r)
    }

    override suspend fun putPresence(deviceId: String, usageUntil: Long?, inUseSince: Long?, fired: String?) {
        val b = JSONObject().put("deviceId", deviceId)
            .put("usageUntil", usageUntil ?: JSONObject.NULL)
            .put("inUseSince", inUseSince ?: JSONObject.NULL)
        fired?.let { b.put("fired", it) }
        send("PUT", "/api/everyday/presence", b)
    }

    override suspend fun presence(): List<PresenceView> {
        val r = send("GET", "/api/everyday/presence")
        val a = r.arr()
        return (0 until a.length()).map { i ->
            val o = a.optJSONObject(i) ?: bad(r)
            PresenceView(o.str("deviceId") ?: bad(r), o.long("usageUntil"), o.long("inUseSince"), o.str("fired"), o.optLong("at"))
        }
    }

    override suspend fun familyAvailable(): Boolean = try {
        send("GET", "/api/family/summary").obj().let { it.has("available") && it.optBoolean("available") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) { // any failure at all (no token, offline, refused, unreadable) is "not available"
        false
    }

    private fun device(r: Http.Reply, o: JSONObject?): DeviceView {
        if (o == null) bad(r)
        return DeviceView(
            id = o.str("id") ?: bad(r),
            name = o.str("name").orEmpty(),
            kind = o.str("kind").orEmpty(),
            sync = o.optBoolean("sync"),
            current = o.optBoolean("current"),
            live = o.optBoolean("live", true),
            lastSeenAt = o.str("lastSeenAt"),
        )
    }

    /** A number, or null when absent or JSON null (optLong would answer 0). */
    private fun JSONObject.long(name: String): Long? = if (has(name) && !isNull(name)) optLong(name) else null

    /** An org.json value as the contract's JSON, through its text (`JSONObject.NULL` is JSON null). */
    private fun value(r: Http.Reply, v: Any): JsonValue = try {
        Json.parse(if (v == JSONObject.NULL) "null" else if (v is String) JSONObject.quote(v) else v.toString())
    } catch (e: JsonException) {
        bad(r)
    }

    private fun bad(r: Http.Reply): Nothing = throw ApiError(r.status, "bad_reply", "The server sent an answer this app can't read.")

    companion object {
        /** No token: the phone isn't signed in (or the main app's sign-in ended). */
        const val SIGNED_OUT = "signed_out"
    }
}
