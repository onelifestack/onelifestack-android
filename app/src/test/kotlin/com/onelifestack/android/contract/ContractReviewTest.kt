package com.onelifestack.android.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Fixes from the independent review of PR #2 (contract phase 1). */
class ContractReviewTest {
    private val key = DataKey.derive(ByteArray(16) { it.toByte() })
    private val iv = { n: Int -> ByteArray(n) { 9 } }
    private val keys = DeviceKeys.fromSeeds(ByteArray(32) { 1 }, ByteArray(32) { 2 })

    // Change types come from the vendored README (contract/README.md at the commit in SOURCE.md).

    @Test fun `change types are exactly the list in the contract README`() {
        val readme = javaClass.getResourceAsStream("/contract/README.md")!!.readBytes().decodeToString()
        val sentence = Regex("""`t` one of (.+?)\.\s*\n""", RegexOption.DOT_MATCHES_ALL).find(readme)!!.groupValues[1]
        val listed = Regex("`([a-z_]+)`").findAll(sentence).map { it.groupValues[1] }.toSet()
        assertEquals(7, listed.size)
        assertEquals(listed, Change.TYPES)
    }

    /** RECORDS.md: id `settings`, body a field map `{field: {v, h}}` with every `h` equal to the change's hlc. */
    private fun settingsChange(hlc: String) = Change(
        "settings", "settings", hlc,
        JsonObject.of(
            "quietHours" to JsonObject.of("v" to JsonObject.of("from" to JsonString("22:00"), "to" to JsonString("07:00")), "h" to JsonString(hlc)),
            "timezone" to JsonObject.of("v" to JsonString("Europe/Berlin"), "h" to JsonString(hlc)),
        ),
    )

    @Test fun `a settings change seals and opens`() {
        val changes = listOf(settingsChange("1780000000000-0000-d"))
        val env = Envelope.seal(key, keys, "d", 3, changes, iv)
        assertEquals(changes, Envelope.open(key, keys.signPub, env))
    }

    @Test fun `seq 2 to the 53 minus 1 round-trips through text`() {
        val max = 9007199254740991L
        val env = Envelope.seal(key, keys, "d", max, emptyList(), iv)
        val text = Json.stringify(env.toJson())
        assertEquals(true, text.contains("\"seq\":9007199254740991,"))
        val back = Envelope.fromText(text)
        assertEquals(max, back.seq)
        assertEquals(emptyList<Change>(), Envelope.open(key, keys.signPub, back))
        assertEquals(-max, Envelope.fromText(Json.stringify(Envelope.seal(key, keys, "d", -max, emptyList(), iv).toJson())).seq)
    }

    // HLC: a malformed prev counts as no prev (TypeScript: NaN falls through to nowMs, counter 0).

    @Test fun `hlc ignores a malformed prev`() {
        for (bad in listOf(
            "0000000000009-+001-d", // sign in the counter
            "0000000000009-١٢٣٤-d", // Arabic-Indic digits
            "0000000000009-０００１-d", // fullwidth digits
            "+000000000009-0001-d", // sign in the ms
            "000000000000９-0001-d",
            "0000000000009x0001-d", // wrong separator
            "0000000000009-0001",   // no device part
            "short",
        )) {
            assertEquals(bad, "0000000000005-0000-d", Hlc.now(bad, "d", 5))
        }
        assertEquals("0000000000009-0002-d", Hlc.now("0000000000009-0001-x", "d", 5))
    }

    // JSON: \u takes exactly four ASCII hex digits.

    @Test fun `json rejects a u escape without four ASCII hex digits`() {
        for (bad in listOf("\"\\u+041\"", "\"\\u-041\"", "\"\\u００41\"", "\"\\u٠٠41\"", "\"\\u 041\"", "\"\\u00g1\"", "\"\\u004\"")) {
            assertThrows(bad, JsonException::class.java) { Json.parse(bad) }
        }
        assertEquals(JsonString("A\u00ff\uABCD"), Json.parse("\"\\u0041\\u00FF\\uabcd\""))
    }

    // Presence: like the TypeScript reference, extra keys are ignored and shape errors rejected.

    private fun sealPresence(json: String) = B64.encode(Sealed.seal(key.key, json.encodeToByteArray(), "presence:d", iv(12)))

    @Test fun `presence ignores unknown keys like the TypeScript reference`() {
        assertEquals(
            Presence("active", 1, 2, "r1|08:00"),
            Presence.open(key, "d", sealPresence("{\"state\":\"active\",\"extra\":[1],\"inUseSince\":1,\"lastInputAt\":2,\"fired\":\"r1|08:00\"}")),
        )
    }

    @Test fun `presence rejects shape errors`() {
        for (bad in listOf(
            "{\"state\":\"idle\",\"inUseSince\":null,\"lastInputAt\":5,\"fired\":null}",
            "{\"inUseSince\":null,\"lastInputAt\":5}",
            "{\"state\":\"idle\",\"inUseSince\":null}",
            "null",
            "\"idle\"",
        )) {
            assertThrows(bad, CannotOpen::class.java) { Presence.open(key, "d", sealPresence(bad)) }
        }
    }

    // Single failure mode: a non-Exception Throwable while opening is cannot_open, but VM errors pass through.

    @Test fun `opening maps a linkage error to cannot_open`() {
        assertThrows(CannotOpen::class.java) { openOrFail<Unit> { throw NoClassDefFoundError("org/bouncycastle/x") } }
        assertThrows(CannotOpen::class.java) { openOrFail<Unit> { throw AssertionError("x") } }
    }

    @Test fun `opening never swallows out of memory`() {
        assertThrows(OutOfMemoryError::class.java) { openOrFail<Unit> { throw OutOfMemoryError() } }
        assertThrows(StackOverflowError::class.java) { openOrFail<Unit> { throw StackOverflowError() } }
    }

    // Conformance rule 2: print a Kotlin-sealed envelope so the TypeScript reference can open it later.

    @Test fun `prints a Kotlin-sealed fixture for the TypeScript reference`() {
        val root = ByteArray(16) { (it * 7 + 3).toByte() }
        val dataKey = DataKey.derive(root)
        val changes = listOf(
            settingsChange("1780000000000-0000-dev-k"),
            // Bodies are not pinned by the contract; this one exercises the JSON escapes and a null.
            Change("app_meta", "x1", "1780000000000-0001-dev-k", JsonObject.of("name" to JsonString("é\"\\\n✓"), "icon" to JsonNull)),
        )
        val env = Envelope.seal(dataKey, keys, "dev-k", 9007199254740991L, changes, iv)
        val presence = Presence("active", 1780000000000, 1780000000500, "r1|08:00")
        val fixture = JsonObject.of(
            "note" to JsonString("Kotlin-sealed (onelifestack-android ContractReviewTest); open with the TypeScript reference"),
            "root" to JsonString(B64.encode(root)),
            "signPub" to JsonString(B64.encode(keys.signPub)),
            "envelope" to env.toJson(),
            "changes" to JsonArray(changes.map { it.toJson() }),
            "presence" to JsonObject.of(
                "from" to JsonString("dev-k"),
                "sealed" to JsonString(Presence.seal(dataKey, "dev-k", presence, iv)),
                "value" to presence.toJson(),
            ),
        )
        val line = Json.stringify(fixture)
        println("KOTLIN_SEALED_FIXTURE $line")
        // The printed fixture must open here too, and be stable (fixed keys and IV).
        assertEquals(changes, Envelope.open(dataKey, keys.signPub, Envelope.fromText(Json.stringify(env.toJson()))))
        assertEquals(presence, Presence.open(dataKey, "dev-k", Presence.seal(dataKey, "dev-k", presence, iv)))
        assertEquals(line, Json.stringify(Json.parse(line)))
    }
}
