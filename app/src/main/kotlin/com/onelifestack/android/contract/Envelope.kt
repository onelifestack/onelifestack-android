package com.onelifestack.android.contract

/** Source of IV bytes. Production uses fresh random bytes; tests pass the vectors' fixed IV. */
typealias IvSource = (Int) -> ByteArray

private val randomIv: IvSource = Rand::bytes

private fun JsonObject.string(k: String) = (this[k] as? JsonString)?.value
private fun JsonObject.long(k: String) = (this[k] as? JsonNumber)?.value

/** One synced change. `body` is null when the key is absent (JSON `null` is [JsonNull]). */
data class Change(val t: String, val id: String, val hlc: String, val body: JsonValue?) {
    fun toJson(): JsonObject {
        val o = JsonObject.of("t" to JsonString(t), "id" to JsonString(id), "hlc" to JsonString(hlc))
        if (body != null) o.fields["body"] = body
        return o
    }

    companion object {
        /** The `t` list in contract/README.md "Batch envelope"; ContractReviewTest checks it against the vendored README. */
        val TYPES = setOf("usage_hour", "session", "app_meta", "reminder", "reminder_event", "device_meta", "settings")

        /** Throws [CannotOpen] unless [v] is an object with a known string `t`, a string `id` and a string `hlc`. */
        fun fromJson(v: JsonValue): Change {
            val o = v as? JsonObject ?: throw CannotOpen()
            val t = o.string("t")?.takeIf { it in TYPES } ?: throw CannotOpen()
            return Change(t, o.string("id") ?: throw CannotOpen(), o.string("hlc") ?: throw CannotOpen(), o["body"])
        }
    }
}

/** `{ v, from, seq, sealed, sig }`: a sealed, signed batch of changes. */
data class Envelope(val v: Int, val from: String, val seq: Long, val sealed: String, val sig: String) {
    /** The text the Ed25519 signature covers: `<from>|<seq>|<sealed base64 as sent>`. */
    fun signedText() = "$from|$seq|$sealed"

    fun toJson() = JsonObject.of(
        "v" to JsonNumber(v.toLong()),
        "from" to JsonString(from),
        "seq" to JsonNumber(seq),
        "sealed" to JsonString(sealed),
        "sig" to JsonString(sig),
    )

    companion object {
        private const val MAX_SAFE = 9007199254740991L

        fun fromJson(v: JsonValue): Envelope {
            val o = v as? JsonObject ?: throw CannotOpen()
            val seq = o.long("seq")?.takeIf { it in -MAX_SAFE..MAX_SAFE } ?: throw CannotOpen()
            return Envelope(
                o.long("v")?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt() ?: throw CannotOpen(),
                o.string("from") ?: throw CannotOpen(),
                seq,
                o.string("sealed") ?: throw CannotOpen(),
                o.string("sig") ?: throw CannotOpen(),
            )
        }

        /** Envelope JSON text as received from the (untrusted) server; any failure is [CannotOpen]. */
        fun fromText(text: String): Envelope = openOrFail { fromJson(Json.parse(text)) }

        /** Refuses (IllegalArgumentException) what every receiver would reject: an unknown `t` or an unsafe `seq`. */
        fun seal(dataKey: DataKey, keys: DeviceKeys, from: String, seq: Long, changes: List<Change>, iv: IvSource = randomIv): Envelope {
            require(seq in -MAX_SAFE..MAX_SAFE) { "seq outside the safe integer range" }
            changes.forEach { require(it.t in Change.TYPES) { "unknown change type ${it.t}" } }
            val plain = Json.stringify(JsonArray(changes.map { it.toJson() })).encodeToByteArray()
            val sealed = B64.encode(Sealed.seal(dataKey.key, plain, "batch:$from:$seq", iv(12)))
            val unsigned = Envelope(1, from, seq, sealed, "")
            return unsigned.copy(sig = B64.encode(Ed25519Sig.sign(keys.signPriv, unsigned.signedText().encodeToByteArray())))
        }

        /**
         * Verifies the signature first, then opens and checks every item. Any failure is [CannotOpen].
         * [senderSignPub] must come from the trusted device list, looked up by `env.from`, never from the envelope.
         */
        fun open(dataKey: DataKey, senderSignPub: ByteArray, env: Envelope): List<Change> = openOrFail {
            if (env.v != 1 || env.seq !in -MAX_SAFE..MAX_SAFE) throw CannotOpen()
            if (!Ed25519Sig.verify(senderSignPub, env.signedText().encodeToByteArray(), B64.decode(env.sig))) throw CannotOpen()
            val plain = Sealed.open(dataKey.key, B64.decode(env.sealed), "batch:${env.from}:${env.seq}")
            val arr = Json.parse(plain.decodeToString()) as? JsonArray ?: throw CannotOpen()
            arr.items.map { Change.fromJson(it) }
        }
    }
}

/** What a device is doing now. `fired` is omitted from the JSON when null. */
data class Presence(val state: String, val inUseSince: Long?, val lastInputAt: Long, val fired: String?) {
    fun toJson(): JsonObject {
        val o = JsonObject.of(
            "state" to JsonString(state),
            "inUseSince" to (inUseSince?.let { JsonNumber(it) } ?: JsonNull),
            "lastInputAt" to JsonNumber(lastInputAt),
        )
        if (fired != null) o.fields["fired"] = JsonString(fired)
        return o
    }

    companion object {
        /** Throws [CannotOpen] unless the shape is exactly as the contract says. */
        fun fromJson(v: JsonValue): Presence {
            val o = v as? JsonObject ?: throw CannotOpen()
            val state = o.string("state")?.takeIf { it == "active" || it == "idle" } ?: throw CannotOpen()
            val inUseSince = when (val x = o["inUseSince"]) {
                JsonNull -> null
                is JsonNumber -> x.value
                else -> throw CannotOpen()
            }
            val fired = when (val x = o["fired"]) {
                null -> null
                is JsonString -> x.value
                else -> throw CannotOpen()
            }
            return Presence(state, inUseSince, o.long("lastInputAt") ?: throw CannotOpen(), fired)
        }

        fun seal(dataKey: DataKey, from: String, p: Presence, iv: IvSource = randomIv): String {
            require(p.state == "active" || p.state == "idle") { "unknown presence state ${p.state}" }
            return B64.encode(Sealed.seal(dataKey.key, Json.stringify(p.toJson()).encodeToByteArray(), "presence:$from", iv(12)))
        }

        fun open(dataKey: DataKey, from: String, sealed: String): Presence = openOrFail {
            fromJson(Json.parse(Sealed.open(dataKey.key, B64.decode(sealed), "presence:$from").decodeToString()))
        }
    }
}

/** Hybrid logical clock: `<ms, 13 digits>-<counter, 4 digits>-<deviceId>`; never goes backwards. */
object Hlc {
    fun now(prev: String?, deviceId: String, nowMs: Long): String {
        var ms = nowMs
        var counter = 0
        val p = prev?.let(::parse)
        if (p != null && p.first >= nowMs) {
            ms = p.first
            counter = p.second + 1
            if (counter > 9999) { // counter full: carry into the next millisecond
                ms += 1
                counter = 0
            }
        }
        return "${ms.toString().padStart(13, '0')}-${counter.toString().padStart(4, '0')}-$deviceId"
    }

    /** Compare as plain strings. */
    fun compare(a: String, b: String) = a.compareTo(b)

    /** Null (treated as no prev) unless [h] is 13 ASCII digits, '-', 4 ASCII digits, '-', then the device id. */
    private fun parse(h: String): Pair<Long, Int>? {
        if (h.length < 19 || h[13] != '-' || h[18] != '-') return null
        val ms = h.substring(0, 13)
        val counter = h.substring(14, 18)
        if (!ms.all { it in '0'..'9' } || !counter.all { it in '0'..'9' }) return null
        return ms.toLong() to counter.toInt()
    }
}
