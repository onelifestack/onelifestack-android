package com.onelifestack.android.sync

import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.core.sync.RecordMerge
import com.onelifestack.core.contract.B64
import com.onelifestack.core.contract.CannotOpen
import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.DataKey
import com.onelifestack.core.contract.DeviceKeys
import com.onelifestack.core.contract.Envelope
import com.onelifestack.core.contract.Hlc
import com.onelifestack.core.contract.IvSource
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonArray
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.DeviceView
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One relay mailbox row: `envelope` null when the server's JSON isn't an envelope at all. */
data class RelayItem(val id: Long, val from: String, val envelope: Envelope?)

data class RelayPage(val items: List<RelayItem>, val more: Boolean)

/** What the engine needs from the server (docs/API.md "Relay", "Devices"); a fake relay in the tests. */
interface Transport {
    suspend fun listDevices(): List<DeviceView>

    /** [to] null = every other live device. Returns who got it. A paused sender gets ApiError 409 `sync_paused`. */
    suspend fun sendBatch(env: Envelope, to: List<String>?): List<String>
    suspend fun fetchBatches(after: Long): RelayPage
    suspend fun ack(upTo: Long)
}

data class RoundResult(
    val paused: Boolean = false,
    val pulled: Int = 0,
    val pushed: Int = 0,
    val skipped: Int = 0,
    val changed: Boolean = false,
    /** This device is no longer in the account's list: the caller wipes and goes back to Welcome. */
    val unlinked: Boolean = false,
)

/**
 * The end-to-end encrypted sync engine, the web's `platform/sync/engine.ts` step for step. One round: list the
 * account's devices (not listed → unlinked; paused → nothing); pull this device's mailbox page by page, opening each
 * batch with its sender's signing key from that list, merging ([RecordMerge]) and acking; push the outbox as sealed
 * batches; send a full copy of every row held here to each live device that never got one from here (the 30-day
 * relay retention means a device away longer, or a new one, needs it). The server only ever sees sealed envelopes.
 */
class SyncEngine(
    private val db: SyncDb,
    private val transport: Transport,
    private val dataKey: DataKey,
    private val self: String,
    private val keys: DeviceKeys,
    private val now: () -> Long,
    private val log: (String) -> Unit = {},
    private val iv: IvSource? = null,
) {
    private val mutex = Mutex()

    /** One round at a time; a call while one runs waits for it, then runs its own (so it sees what changed meanwhile). */
    suspend fun round(): RoundResult = mutex.withLock { run() }

    private suspend fun run(): RoundResult {
        var res = RoundResult()
        val devices = transport.listDevices()
        val mine = devices.find { it.id == self } ?: return res.copy(unlinked = true)
        if (!mine.sync) return res.copy(paused = true)

        // ---- pull ----
        val signKeys = HashMap<String, ByteArray>()
        fun learnKeys(list: List<DeviceView>) {
            for (d in list) {
                if (d.id == self) continue
                // an unreadable key: that sender's batches are skipped
                runCatching { B64.decode(d.signPub) }.getOrNull()?.takeIf { it.size == 32 }?.let { signKeys[d.id] = it }
            }
        }
        learnKeys(devices)
        // A sender missing from the list may have paired after it was taken: list again before skipping (and acking)
        // its batch, or that batch is lost. Once per unknown sender, so a stranger can't use up the re-list a device
        // pairing later in the round needs; at most MAX_RELISTS a round, so a flood of strangers can't make it list
        // without end. Still missing after a fresh list = unknown or revoked. (The web's engine.ts, #771.)
        val relistedFor = HashSet<String>()
        suspend fun keyFor(from: String): ByteArray? {
            if (from !in signKeys && from !in relistedFor && relistedFor.size < MAX_RELISTS) {
                relistedFor += from
                learnKeys(transport.listDevices())
            }
            return signKeys[from]
        }
        var cursor = db.tx { db.kv(CURSOR) }?.toLongOrNull() ?: 0L
        while (true) {
            val page = transport.fetchBatches(cursor)
            if (page.items.isEmpty()) break
            val opened = mutableListOf<List<Change>>()
            var lastId = cursor
            for (item in page.items) {
                lastId = maxOf(lastId, item.id)
                val key = keyFor(item.from)
                val env = item.envelope
                // an unknown or revoked sender, or an envelope naming someone other than who the relay says sent it
                if (key == null || env == null || env.from != item.from) {
                    res = res.copy(skipped = res.skipped + 1)
                    continue
                }
                try {
                    opened += Envelope.open(dataKey, key, env)
                } catch (e: CannotOpen) { // tampered, wrong key
                    res = res.copy(skipped = res.skipped + 1)
                }
            }
            val stamp = maxStamp(opened.flatten(), now())
            val changed = db.tx {
                var ch = false
                for (o in opened) ch = RecordMerge.apply(db, o) || ch
                if (stamp != null) {
                    val cur = db.kv(Own.HLC_KEY)
                    if (cur == null || Hlc.compare(stamp, cur) > 0) db.setKv(Own.HLC_KEY, stamp)
                }
                db.setKv(CURSOR, lastId.toString())
                ch
            }
            res = res.copy(changed = res.changed || changed, pulled = res.pulled + opened.size)
            transport.ack(lastId)
            cursor = lastId
            if (!page.more) break
        }
        // caught up: a joined phone now knows whether the account has a reminder zone (Onboarding's guess waits for it)
        db.tx { if (db.kv(PULLED) == null) db.setKv(PULLED, "1") }

        // ---- push ----
        var seq = db.tx { db.kv(SEQ) }?.toLongOrNull() ?: 0L
        /** Seals, then saves the seq range used before anything is sent, so a seq is never used twice. */
        fun sealReserved(changes: List<Change>): List<Envelope> {
            val envs = sealAll(changes) { ++seq }
            db.tx { db.setKv(SEQ, seq.toString()) }
            return envs
        }
        try {
            while (true) {
                val out = db.tx { db.outbox(MAX_CHANGES) }
                if (out.isEmpty()) break
                for (env in sealReserved(out.map { it.second })) {
                    transport.sendBatch(env, null)
                    res = res.copy(pushed = res.pushed + 1)
                }
                val upTo = out.last().first
                db.tx { db.dropOutbox(upTo) }
            }

            // ---- full copy to live devices that never had one from here ----
            val peers = LinkedHashSet(readPeers())
            // a device seen signed out forgets it had a copy: it gets a fresh one when it is live again
            if (devices.filter { !it.live }.fold(false) { acc, d -> peers.remove(d.id) || acc }) savePeers(peers)
            val fresh = devices.filter { it.id != self && it.live && it.id !in peers }
            if (fresh.isNotEmpty()) {
                val envs = sealReserved(db.tx { snapshot() })
                for (peer in fresh) {
                    var all = true
                    for (env in envs) {
                        if (peer.id !in transport.sendBatch(env, listOf(peer.id))) {
                            all = false // went offline mid-copy: try again on a later round
                            break
                        }
                    }
                    if (!all) continue
                    peers += peer.id
                    savePeers(peers)
                }
            }
        } catch (e: ApiError) {
            if (e.status == 409 && e.code == "sync_paused") return res.copy(paused = true) // paused since the list: outbox kept
            throw e
        }
        return res
    }

    private fun readPeers(): List<String> = db.tx { db.kv(PEERS) }?.let { text ->
        runCatching { (Json.parse(text) as JsonArray).items.map { (it as JsonString).value } }.getOrDefault(emptyList())
    } ?: emptyList()

    private fun savePeers(peers: Set<String>) = db.tx { db.setKv(PEERS, Json.stringify(JsonArray(peers.map(::JsonString)))) }

    /**
     * Seals changes as batches of at most [MAX_CHANGES] changes and [MAX_BYTES] of envelope JSON. A single change over
     * the limit on its own can never be sent (the relay refuses it): it is dropped with a logged reason rather than
     * jamming the outbox for good.
     */
    private fun sealAll(changes: List<Change>, nextSeq: () -> Long): List<Envelope> {
        val groups = mutableListOf<List<Change>>()
        var cur = mutableListOf<Change>()
        var bytes = 2
        for (c in changes) {
            val size = Json.stringify(c.toJson()).encodeToByteArray().size + 1
            if (cur.isNotEmpty() && (cur.size >= MAX_CHANGES || bytes + size > PLAIN_BUDGET)) {
                groups += cur
                cur = mutableListOf()
                bytes = 2
            }
            cur += c
            bytes += size
        }
        if (cur.isNotEmpty()) groups += cur

        fun pack(group: List<Change>): List<Envelope> {
            val env = if (iv != null) Envelope.seal(dataKey, keys, self, nextSeq(), group, iv) else Envelope.seal(dataKey, keys, self, nextSeq(), group)
            if (Json.stringify(env.toJson()).length <= MAX_BYTES) return listOf(env)
            if (group.size == 1) {
                log("sync: dropped ${group[0].t} ${group[0].id}: over $MAX_BYTES bytes sealed, the relay can't carry it")
                return emptyList()
            }
            val mid = (group.size + 1) / 2
            return pack(group.subList(0, mid)) + pack(group.subList(mid, group.size))
        }
        return groups.flatMap(::pack)
    }

    /** Every row this device holds (every device's), with their stored stamps (rows never stamped are not sent). */
    private fun snapshot(): List<Change> {
        val out = mutableListOf<Change>()
        db.allDevices().forEach { out += Own.deviceChange(it) }
        db.allApps().forEach { a -> a.hlc?.let { out += Own.appChange(a, it) } }
        db.allFields(FieldTable.SETTINGS).forEach { (id, f) -> out += fieldChanges("settings", id, f) }
        db.allFields(FieldTable.REMINDER).forEach { (id, f) -> out += fieldChanges("reminder", id, f) }
        val events = db.allEvents()
        if (events.isNotEmpty()) {
            val h = Own.nextHlc(db, self, now()) // events keep no stamp (the first one seen is kept): one fresh stamp for all
            events.forEach { out += Own.eventChange(it, h) }
        }
        db.allHours().forEach { u -> u.hlc?.let { out += Own.hourChange(u, it) } }
        db.allSessions().forEach { s -> s.hlc?.let { out += Own.sessionChange(s, it) } }
        return out
    }

    companion object {
        const val MAX_CHANGES = 500
        const val MAX_BYTES = 900 * 1024

        /** Re-lists of the account's devices one round may make for senders it doesn't know. */
        const val MAX_RELISTS = 3

        /** Plaintext budget per batch: the envelope is base64 (4/3) of [1 + 12 + plaintext + 16] plus ~300 bytes. */
        const val PLAIN_BUDGET = ((MAX_BYTES - 400) * 3) / 4 - 29

        const val CURSOR = "st.cursor"

        /** Set once a pull has read everything the relay held for this phone: the account's settings are known here. */
        const val PULLED = "st.pulled"
        const val SEQ = "st.seq"
        const val PEERS = "st.peers"
        private const val DAY = 24 * 60 * 60 * 1000L
        private val HLC = Regex("^\\d{13}-\\d{4}-")

        /** A field-stamped row as changes whose `hlc` equals every field's `h` (one change per stamp; unstamped skipped). */
        fun fieldChanges(t: String, id: String, fields: Map<String, Field>): List<Change> =
            fields.entries.filter { it.value.h.isNotEmpty() }.groupBy { it.value.h }.toSortedMap().map { (h, fs) ->
                Change(t, id, h, JsonObject(LinkedHashMap(fs.associate { it.key to Own.fieldJson(it.value.v, h) })))
            }

        /**
         * The largest stamp in received changes (change hlc and field `h`s) no more than a day ahead of [now]: this
         * device's clock moves up to it, so an edit made here after receiving one stamps later even when the sender's
         * clock runs ahead. A stamp further ahead is not followed (one bad clock can't drag ours for good).
         */
        fun maxStamp(changes: List<Change>, now: Long): String? {
            var best: String? = null
            fun take(h: String?) {
                if (h == null || !HLC.containsMatchIn(h) || h.substring(0, 13).toLong() > now + DAY) return
                if (best == null || Hlc.compare(h, best!!) > 0) best = h
            }
            for (c in changes) {
                take(c.hlc)
                if (c.t == "reminder" || c.t == "settings") {
                    (c.body as? JsonObject)?.fields?.values?.forEach { f -> take(((f as? JsonObject)?.get("h") as? JsonString)?.value) }
                }
            }
            return best
        }
    }
}
