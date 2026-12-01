package com.onelifestack.android.sync

import com.onelifestack.android.contract.B64
import com.onelifestack.android.contract.Envelope
import com.onelifestack.android.contract.Json
import com.onelifestack.android.net.ApiError
import com.onelifestack.android.net.DeviceView

/**
 * The relay in memory, as the web's `sync/fakeRelay.ts`: the shapes of docs/API.md (POST/GET /api/relay/batches,
 * POST /api/relay/ack, GET /api/devices). It only ever holds envelopes (as JSON text, like the server), never
 * plaintext; [plaintextSeen] checks that.
 */
class FakeRelay(
    private val pageSize: Int = 200,
    /**
     * True: devices sign in with a bearer token, as the phone does, and an unlinked device's token is 401 everywhere,
     * the device list included (docs/API.md). False: the web's fake (a browser session still lists the account's
     * devices after its own was unlinked).
     */
    private val bearer: Boolean = false,
) {
    class Row(val id: Long, val to: String, val from: String, val envelope: String)
    class Send(val from: String, val to: List<String>?, val envelope: Envelope)

    val devices = LinkedHashMap<String, DeviceView>()
    val rows = mutableListOf<Row>()
    val sends = mutableListOf<Send>()
    private var nextId = 1L

    fun addDevice(id: String, signPub: ByteArray, kind: String = "android") {
        devices[id] = DeviceView(id, id.take(4), kind, "", B64.encode(signPub), false, true, true)
    }

    fun setSync(id: String, sync: Boolean) { devices[id] = devices.getValue(id).copy(sync = sync) }

    /** Signed out (or back): a non-live device stays listed but gets no batches. */
    fun setLive(id: String, live: Boolean) { devices[id] = devices.getValue(id).copy(live = live) }

    /** Unlinks (revokes) a device: gone from the list, mailbox dropped. */
    fun remove(id: String) {
        devices.remove(id)
        rows.removeAll { it.to == id }
    }

    /** Puts an envelope straight into a mailbox, as if [from] had sent it. */
    fun inject(to: String, from: String, envelope: Envelope) { rows += Row(nextId++, to, from, Json.stringify(envelope.toJson())) }

    fun mailbox(id: String) = rows.filter { it.to == id }

    /** True when any stored envelope text contains [text] (the server must never see plaintext). */
    fun plaintextSeen(text: String) = rows.any { text in it.envelope } || sends.any { text in Json.stringify(it.envelope.toJson()) }

    fun transportFor(self: String) = object : Transport {
        private fun auth() { if (self !in devices) throw ApiError(401, "unauthorized", "Please sign in") }

        override suspend fun listDevices(): List<DeviceView> {
            if (bearer) auth()
            return devices.values.map { it.copy(current = it.id == self) }
        }

        override suspend fun sendBatch(env: Envelope, to: List<String>?): List<String> {
            auth()
            if (!devices.getValue(self).sync) throw ApiError(409, "sync_paused", "Sync is paused on this device")
            to?.forEach { if (it !in devices) throw ApiError(404, "not_found", "No such device") }
            val targets = (to ?: devices.keys.toList()).filter { it != self && devices.getValue(it).live }
            sends += Send(self, to, env)
            val text = Json.stringify(env.toJson())
            targets.forEach { rows += Row(nextId++, it, self, text) }
            return targets
        }

        override suspend fun fetchBatches(after: Long): RelayPage {
            auth()
            val mine = rows.filter { it.to == self && it.id > after }
            val items = mine.take(pageSize).map { RelayItem(it.id, it.from, runCatching { Envelope.fromText(it.envelope) }.getOrNull()) }
            return RelayPage(items, mine.size > pageSize)
        }

        override suspend fun ack(upTo: Long) {
            auth()
            rows.removeAll { it.to == self && it.id <= upTo }
        }
    }
}
