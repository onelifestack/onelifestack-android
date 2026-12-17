package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonArray
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.net.ApiError
import kotlinx.coroutines.awaitCancellation
import java.util.UUID

/**
 * The server's everyday side in memory, as it behaves (one account): a device per sign-in ([client]'s session, the
 * listed `current`), unlink, the sync switch, the plain change log (a seq per change, deduplicated by (t, id, hlc),
 * changes stamped below the wipe point skipped), its batch limits (1–500 changes, 900 KiB, one bad change refuses the
 * whole batch with 400), 404 for an unknown or unlinked device, 409 `sync_paused`, and "delete everything".
 */
class FakeEverydayServer(var clock: () -> Long) {
    class Dev(val id: String, var name: String, var sync: Boolean, val session: String, var unlinked: Boolean = false)

    val devs = mutableListOf<Dev>()
    val log = mutableListOf<EverydayItem>()
    private val seen = HashSet<Triple<String, String, String>>()
    private var seq = 0L
    var wipedAt: String? = null
    var pageSize = 500

    /** Every api call, of every client. */
    var calls = 0

    /** Every api call by name, in order (`setSync` with its value: "setSync:on"), so a test can check the sequence. */
    val callLog = mutableListOf<String>()

    /** True: every call hangs until it is cancelled (a server that never answers). */
    var hang = false

    /** Only calls by this name (as in [callLog]) hang. */
    var hangOnly: String? = null

    /** An error answered to a call by name (as in [callLog]) instead of serving it, e.g. a 401 `device_unlinked`. */
    var refuse: (String) -> ApiError? = { null }

    private suspend fun enter(name: String) {
        calls++
        callLog += name
        if (hang || name == hangOnly) awaitCancellation()
        refuse(name)?.let { throw it }
    }

    /** Sizes of the batches the server took, in order. */
    val batches = mutableListOf<Int>()
    var pushCalls = 0
    var registerCalls = 0

    /** Runs at the start of each push with its number (1-based); may throw. */
    var beforePush: ((Int) -> Unit)? = null

    /** Runs once after the next device list (e.g. an unlink between the list and the push). */
    var afterList: (() -> Unit)? = null

    /** Runs once at the start of the next register (e.g. another start registered meanwhile). */
    var beforeRegister: (() -> Unit)? = null
    /** What `GET /api/family/summary` answers `available`. */
    var familyOn = false

    val presence = LinkedHashMap<String, PresenceView>()

    fun dev(id: String) = devs.first { it.id == id }

    /** A device of [session], as another app or start would add it. */
    fun addDevice(session: String, name: String = "Main app", sync: Boolean = true): String =
        Dev(UUID.randomUUID().toString(), name, sync, session).also { devs += it }.id

    /** Unlinked from another device: gone from the list, its pushes refused; its sign-in may register again. */
    fun unlink(id: String) { dev(id).unlinked = true }

    private fun live(id: String) = devs.firstOrNull { it.id == id && !it.unlinked }

    private fun view(d: Dev, session: String) = DeviceView(d.id, d.name, "android", d.sync, current = d.session == session)

    private fun bad(msg: String): Nothing = throw ApiError(400, "invalid", msg)

    private fun problem(c: Change): String? {
        if (c.t !in Change.TYPES) return "type"
        if (c.id.isEmpty() || c.id.length > 512) return "id"
        if (!HLC.matches(c.hlc)) return "hlc"
        if (c.body !is JsonObject) return "body"
        if ('\u0000' in c.id || nul(c.body)) return "nul"
        return null
    }

    private fun nul(v: JsonValue?): Boolean = when (v) {
        is JsonString -> '\u0000' in v.value
        is JsonArray -> v.items.any(::nul)
        is JsonObject -> v.fields.any { (k, x) -> '\u0000' in k || nul(x) }
        else -> false
    }

    fun client(session: String): EverydayApi = object : EverydayApi {
        override suspend fun devices(): List<DeviceView> {
            enter("devices")
            val out = devs.filter { !it.unlinked }.map { view(it, session) }
            afterList?.let { afterList = null; it() }
            return out
        }

        override suspend fun register(name: String): DeviceView {
            enter("register")
            registerCalls++
            beforeRegister?.let { beforeRegister = null; it() }
            if (devs.any { it.session == session && !it.unlinked }) throw ApiError(409, "already_registered", "one device per sign-in")
            val d = Dev(UUID.randomUUID().toString(), name, sync = true, session = session)
            devs += d
            return view(d, session)
        }

        override suspend fun setSync(id: String, on: Boolean): DeviceView {
            enter(if (on) "setSync:on" else "setSync:off")
            val d = live(id) ?: throw ApiError(404, "not_found", "no such device")
            d.sync = on
            return view(d, session)
        }

        override suspend fun push(deviceId: String, changes: List<Change>): PushResult {
            enter("push")
            pushCalls++
            beforePush?.invoke(pushCalls)
            val d = live(deviceId) ?: throw ApiError(404, "not_found", "no such device")
            if (!d.sync) throw ApiError(409, "sync_paused", "sync is off")
            if (changes.isEmpty() || changes.size > 500) bad("1 to 500 changes")
            changes.forEach { c -> problem(c)?.let { bad("${c.t} ${c.id}: $it") } }
            val text = Json.stringify(JsonObject.of("deviceId" to JsonString(deviceId), "changes" to JsonArray(changes.map { it.toJson() })))
            if (text.encodeToByteArray().size > 900 * 1024) bad("over 900 KiB")
            batches += changes.size
            var accepted = 0
            var skipped = 0
            for (c in changes) {
                val w = wipedAt
                if ((w != null && c.hlc < w) || !seen.add(Triple(c.t, c.id, c.hlc))) {
                    skipped++
                    continue
                }
                log += EverydayItem(++seq, deviceId, c)
                accepted++
            }
            return PushResult(accepted, skipped)
        }

        override suspend fun pull(after: Long): EverydayPage {
            enter("pull")
            val rest = log.filter { it.seq > after }
            return EverydayPage(rest.take(pageSize), rest.size > pageSize, wipedAt)
        }

        override suspend fun deleteAll(): String {
            enter("deleteAll")
            log.clear()
            seen.clear()
            var w = "${clock().toString().padStart(13, '0')}-0000-server"
            wipedAt?.let { if (w <= it) w = it.substring(0, 14) + (it.substring(14, 18).toInt() + 1).toString().padStart(4, '0') + "-server" }
            wipedAt = w
            return w
        }

        override suspend fun putPresence(deviceId: String, usageUntil: Long?, inUseSince: Long?, fired: String?) {
            enter("putPresence")
            val d = live(deviceId) ?: throw ApiError(404, "not_found", "no such device")
            if (!d.sync) throw ApiError(409, "sync_paused", "sync is off")
            presence[deviceId] = PresenceView(deviceId, usageUntil, inUseSince, fired, clock())
        }

        override suspend fun familyAvailable() = familyOn

        override suspend fun presence(): List<PresenceView> {
            enter("presence")
            return presence.values.toList()
        }
    }

    companion object {
        val HLC = Regex("^\\d{13}-\\d{4}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    }
}
