package com.onelifestack.android.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract rules the shared vectors do not reach. */
class ContractRulesTest {
    private val key = DataKey.derive(ByteArray(16) { it.toByte() })
    private val iv = { n: Int -> ByteArray(n) { 9 } }

    // JSON: ECMAScript JSON.stringify output.

    @Test fun `json escapes only quote, backslash and controls, lowercase hex`() {
        val s = JsonString("a\"b\\c/d\b\u000c\n\r\t\u0001\u001f\u007fé✓🍳")
        assertEquals("\"a\\\"b\\\\c/d\\b\\f\\n\\r\\t\\u0001\\u001f\u007fé✓🍳\"", Json.stringify(s))
    }

    @Test fun `json escapes lone surrogates like JSON stringify`() {
        assertEquals("\"\\udc00x\\ud83c\"", Json.stringify(JsonString("\udc00x\ud83c")))
    }

    @Test fun `json keeps key order and writes no whitespace`() {
        val o = JsonObject(linkedMapOf("z" to JsonNumber(1), "a" to JsonNull, "m" to JsonArray(listOf(JsonBool(true), JsonNumber(-2)))))
        assertEquals("{\"z\":1,\"a\":null,\"m\":[true,-2]}", Json.stringify(o))
        assertEquals(o, Json.parse(" { \"z\" : 1 , \"a\":null,\"m\":[ true , -2 ] } "))
    }

    @Test fun `json parse reads escapes and keeps a duplicate key at its first position with the last value`() {
        assertEquals(JsonString("\"\\/\b\u000c\n\r\t\u00e9\ud83c\udf73"), Json.parse("\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u00E9\\ud83c\\udf73\""))
        assertEquals("{\"a\":3,\"b\":2}", Json.stringify(Json.parse("{\"a\":1,\"b\":2,\"a\":3}")))
    }

    @Test fun `json parse rejects malformed text and non-integer numbers`() {
        for (bad in listOf("", "{", "[1,]", "{\"a\":1,}", "01", "1.5", "1e3", "\"\u0001\"", "nul", "[1] x", "\"\\x\"")) {
            assertThrows(bad, JsonException::class.java) { Json.parse(bad) }
        }
    }

    @Test fun `json parse refuses deep nesting with a JsonException, not a stack overflow`() {
        assertThrows(JsonException::class.java) { Json.parse("[".repeat(100_000)) }
        assertThrows(JsonException::class.java) { Json.parse("{\"a\":".repeat(100_000)) }
        Json.parse("[".repeat(Json.MAX_DEPTH) + "]".repeat(Json.MAX_DEPTH))
    }

    @Test fun `envelope text from the untrusted server maps every failure to cannot_open`() {
        for (bad in listOf("[".repeat(100_000), "nope", "{}", "[]")) {
            assertThrows(bad, CannotOpen::class.java) { Envelope.fromText(bad) }
        }
    }

    // Sealed blob.

    @Test fun `unseal rejects short input, wrong version, wrong aad and wrong key`() {
        val blob = Sealed.seal(key.key, byteArrayOf(1, 2, 3), "aad", iv(12))
        assertEquals(1 + 12 + 3 + 16, blob.size)
        assertEquals(listOf<Byte>(1, 2, 3), Sealed.open(key.key, blob, "aad").toList())
        assertThrows(CannotOpen::class.java) { Sealed.open(key.key, blob.copyOf(28), "aad") }
        assertThrows(CannotOpen::class.java) { Sealed.open(key.key, blob.copyOf().also { it[0] = 2 }, "aad") }
        assertThrows(CannotOpen::class.java) { Sealed.open(key.key, blob, "aad2") }
        assertThrows(CannotOpen::class.java) { Sealed.open(DataKey.derive(ByteArray(16)).key, blob, "aad") }
    }

    @Test fun `seal refuses an IV that is not 12 bytes`() {
        assertThrows(IllegalArgumentException::class.java) { Sealed.seal(key.key, byteArrayOf(), "a", ByteArray(16)) }
    }

    // Batches and presence.

    private val keys = DeviceKeys.fromSeeds(ByteArray(32) { 1 }, ByteArray(32) { 2 })

    private fun sealRaw(json: String, from: String = "dev-a", seq: Long = 1): Envelope {
        val sealed = B64.encode(Sealed.seal(key.key, json.encodeToByteArray(), "batch:$from:$seq", iv(12)))
        val unsigned = Envelope(1, from, seq, sealed, "")
        return unsigned.copy(sig = B64.encode(Ed25519Sig.sign(keys.signPriv, unsigned.signedText().encodeToByteArray())))
    }

    @Test fun `openBatch rejects items without a known t, a string id or a string hlc`() {
        for (bad in listOf(
            "{}",
            "[null]",
            "[{\"t\":\"nope\",\"id\":\"x\",\"hlc\":\"h\"}]",
            "[{\"t\":\"session\",\"id\":1,\"hlc\":\"h\"}]",
            "[{\"t\":\"session\",\"id\":\"x\"}]",
            "not json",
        )) {
            assertThrows(bad, CannotOpen::class.java) { Envelope.open(key, keys.signPub, sealRaw(bad)) }
        }
        assertEquals(
            listOf(Change("device_meta", "x", "h", null)),
            Envelope.open(key, keys.signPub, sealRaw("[{\"t\":\"device_meta\",\"id\":\"x\",\"hlc\":\"h\"}]")),
        )
    }

    @Test fun `openBatch rejects a wrong version, a bad signature and a malformed envelope`() {
        val good = sealRaw("[]")
        assertEquals(emptyList<Change>(), Envelope.open(key, keys.signPub, good))
        assertThrows(CannotOpen::class.java) { Envelope.open(key, keys.signPub, good.copy(v = 2)) }
        assertThrows(CannotOpen::class.java) { Envelope.open(key, keys.signPub, good.copy(sig = "!!")) }
        assertThrows(CannotOpen::class.java) { Envelope.open(key, keys.signPub, good.copy(seq = 2)) }
        assertThrows(CannotOpen::class.java) { Envelope.open(key, ByteArray(5), good) }
        assertThrows(CannotOpen::class.java) { Envelope.fromJson(JsonObject(linkedMapOf("v" to JsonNumber(1)))) }
        assertThrows(CannotOpen::class.java) { Envelope.fromJson(Json.parse("{\"v\":1,\"from\":\"a\",\"seq\":9007199254740992,\"sealed\":\"\",\"sig\":\"\"}")) }
    }

    @Test fun `openPresence checks the shape`() {
        fun seal(json: String) = B64.encode(Sealed.seal(key.key, json.encodeToByteArray(), "presence:d", iv(12)))
        assertEquals(Presence("idle", null, 5, null), Presence.open(key, "d", seal("{\"state\":\"idle\",\"inUseSince\":null,\"lastInputAt\":5}")))
        for (bad in listOf(
            "{\"state\":\"busy\",\"inUseSince\":null,\"lastInputAt\":5}",
            "{\"state\":\"idle\",\"lastInputAt\":5}",
            "{\"state\":\"idle\",\"inUseSince\":\"1\",\"lastInputAt\":5}",
            "{\"state\":\"idle\",\"inUseSince\":null,\"lastInputAt\":null}",
            "{\"state\":\"idle\",\"inUseSince\":null,\"lastInputAt\":5,\"fired\":1}",
            "[]",
        )) {
            assertThrows(bad, CannotOpen::class.java) { Presence.open(key, "d", seal(bad)) }
        }
    }

    @Test fun `sealing refuses what opening would reject`() {
        assertThrows(IllegalArgumentException::class.java) {
            Envelope.seal(key, keys, "d", 1, listOf(Change("usage_hours", "x", "h", null)))
        }
        assertThrows(IllegalArgumentException::class.java) { Envelope.seal(key, keys, "d", 9007199254740992, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { Presence.seal(key, "d", Presence("busy", null, 1, null)) }
    }

    @Test fun `presence omits fired when absent`() {
        assertEquals("{\"state\":\"active\",\"inUseSince\":1,\"lastInputAt\":2}", Json.stringify(Presence("active", 1, 2, null).toJson()))
    }

    // HLC.

    @Test fun `hlc uses now when prev is older and carries past 9999`() {
        assertEquals("0000000000005-0000-d", Hlc.now("0000000000004-0007-d", "d", 5))
        assertEquals("0000000000005-0008-d", Hlc.now("0000000000005-0007-d", "d", 5))
        assertEquals("1780000000001-0000-d", Hlc.now("1780000000000-9999-d", "d", 1780000000000))
        assertTrue(Hlc.compare("1780000000000-0001-a", "1780000000001-0000-a") < 0)
    }

    // Pairing.

    @Test fun `public keys are ordered as unsigned bytes`() {
        assertTrue(Pairing.compareUnsigned(byteArrayOf(0x0f), byteArrayOf(0xc8.toByte())) < 0)
        assertTrue(Pairing.compareUnsigned(byteArrayOf(0x7f), byteArrayOf(0x80.toByte())) < 0)
        assertTrue(Pairing.compareUnsigned(byteArrayOf(1), byteArrayOf(1, 0)) < 0)
    }

    @Test fun `check code is the same from both sides and needs a 32-byte nonce`() {
        val other = DeviceKeys.fromSeeds(ByteArray(32) { 3 }, ByteArray(32) { 4 })
        val p1 = Pairing.shared(keys.boxPriv, other.boxPub)
        val p2 = Pairing.shared(other.boxPriv, keys.boxPub)
        val nonce = ByteArray(32) { 7 }
        val code = Pairing.checkCode(keys.boxPub, other.boxPub, p1.check, nonce)
        assertEquals(code, Pairing.checkCode(other.boxPub, keys.boxPub, p2.check, nonce))
        assertTrue(code.matches(Regex("\\d{6}")))
        assertThrows(IllegalArgumentException::class.java) { Pairing.checkCode(keys.boxPub, other.boxPub, p1.check, ByteArray(31)) }
        assertEquals(32, Pairing.newNonce().size)
    }

    @Test fun `pairing with a bad or low-order public key fails with IllegalArgumentException`() {
        assertThrows(IllegalArgumentException::class.java) { Pairing.shared(keys.boxPriv, ByteArray(32)) }
        assertThrows(IllegalArgumentException::class.java) { Pairing.shared(keys.boxPriv, ByteArray(31)) }
    }

    @Test fun `openRoot rejects anything that is not exactly 16 bytes`() {
        val p = Pairing.shared(keys.boxPriv, DeviceKeys.fromSeeds(ByteArray(32) { 3 }, ByteArray(32) { 4 }).boxPub)
        val fifteen = B64.encode(Sealed.seal(p.key, ByteArray(15), "pair-root", iv(12)))
        assertThrows(CannotOpen::class.java) { Pairing.openRoot(p.key, fifteen) }
        assertThrows(CannotOpen::class.java) { Pairing.openRoot(p.key, "not base64!") }
    }

    @Test fun `PKCS8 import accepts only the RFC 8410 form for the right algorithm`() {
        val x = Pkcs8.wrap(Pkcs8.X25519, ByteArray(32))
        val ed = Pkcs8.wrap(Pkcs8.ED25519, ByteArray(32))
        DeviceKeys.fromPkcs8(x, ed)
        assertThrows(IllegalArgumentException::class.java) { DeviceKeys.fromPkcs8(ed, ed) }
        assertThrows(IllegalArgumentException::class.java) { DeviceKeys.fromPkcs8(x, ed.copyOf(47)) }
        assertThrows(IllegalArgumentException::class.java) { DeviceKeys.fromPkcs8(x + byteArrayOf(0), ed) }
    }
}
