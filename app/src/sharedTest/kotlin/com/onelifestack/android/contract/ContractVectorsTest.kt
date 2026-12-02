package com.onelifestack.android.contract

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Mirrors apps/web/src/platform/contract/contract.vectors.test.ts against the shared v1.json.
 * Shared source: runs as a JVM unit test and as an instrumented test on a device (app/build.gradle.kts sourceSets),
 * so the device's own BouncyCastle and JCA are checked too. Method names have no spaces: DEX below API 30 rejects them.
 * The seal, sign and public-key checks matter on a device: a library clash while opening would show as cannot_open.
 */
class ContractVectorsTest {
    private val want: JsonObject = run {
        val text = javaClass.getResourceAsStream("/contract/v1.json")!!.readBytes().decodeToString()
        Json.parse(text) as JsonObject
    }

    private fun obj(o: JsonObject, vararg path: String): JsonObject =
        path.fold(o) { acc, k -> acc[k] as JsonObject }
    private fun str(o: JsonObject, k: String) = (o[k] as JsonString).value
    private fun num(o: JsonObject, k: String) = (o[k] as JsonNumber).value
    private fun bytes(o: JsonObject, k: String) = B64.decode(str(o, k))
    private fun fixedIv(o: JsonObject): (Int) -> ByteArray = { n -> assertEquals(12, n); bytes(o, "iv") }

    private val dataKey get() = DataKey.derive(bytes(want, "root"))
    private fun device(name: String): DeviceKeys {
        val d = obj(want, "devices", name)
        return DeviceKeys.fromPkcs8(bytes(d, "boxPriv"), bytes(d, "signPriv"))
    }

    @Test fun vectorsAreVersion1() = assertEquals(1L, num(want, "version"))

    @Test fun publicKeysFollowFromThePkcs8PrivateKeys() {
        for (name in listOf("a", "b", "c")) {
            val d = obj(want, "devices", name)
            val k = device(name)
            assertEquals("$name boxPub", str(d, "boxPub"), B64.encode(k.boxPub))
            assertEquals("$name signPub", str(d, "signPub"), B64.encode(k.signPub))
        }
    }

    @Test fun sealingTheVectorChangesWithTheFixedIvReproducesTheEnvelopeByteForByte() {
        val batch = obj(want, "batch")
        val changes = (batch["changes"] as JsonArray).items.map { Change.fromJson(it) }
        val env = Envelope.seal(dataKey, device("a"), str(batch, "from"), num(batch, "seq"), changes, fixedIv(batch))
        val recorded = obj(batch, "envelope")
        assertEquals(str(recorded, "sealed"), env.sealed)
        assertEquals(str(recorded, "sig"), env.sig)
        assertEquals(recorded, env.toJson())
        assertEquals(Json.stringify(recorded), Json.stringify(env.toJson()))
    }

    @Test fun sealingTheVectorPresenceWithTheFixedIvReproducesItByteForByte() {
        val p = obj(want, "presence")
        val value = Presence.fromJson(p["value"]!!)
        assertEquals(str(p, "sealed"), Presence.seal(dataKey, str(p, "from"), value, fixedIv(p)))
    }

    @Test fun pairingReproducesTheCheckCodeFromBothSidesTheSealedRootAndTheCommit() {
        val p = obj(want, "pairing")
        val a = device("a")
        val b = device("b")
        val pa = Pairing.shared(a.boxPriv, b.boxPub)
        val pb = Pairing.shared(b.boxPriv, a.boxPub)
        val nonce = bytes(p, "nonce")
        assertEquals(str(p, "checkCode"), Pairing.checkCode(a.boxPub, b.boxPub, pa.check, nonce))
        assertEquals(str(p, "checkCode"), Pairing.checkCode(b.boxPub, a.boxPub, pb.check, nonce))
        assertEquals(str(p, "sealedRoot"), Pairing.sealRoot(pa.key, bytes(want, "root"), fixedIv(p)))
        val c = obj(p, "commit")
        assertEquals(str(c, "commit"), Pairing.commitOf(bytes(c, "pub")))
    }

    @Test fun hlcReproducesTheRecordedCases() {
        val cases = (want["hlc"] as JsonArray).items
        assertTrue(cases.isNotEmpty())
        for (c in cases) {
            c as JsonObject
            val prev = (c["prev"] as? JsonString)?.value
            assertEquals(str(c, "out"), Hlc.now(prev, str(c, "deviceId"), num(c, "nowMs")))
        }
    }

    @Test fun opensTheRecordedOutputsAndMatchesStructurally() {
        val batch = obj(want, "batch")
        val opened = Envelope.open(dataKey, bytes(obj(want, "devices", "a"), "signPub"), Envelope.fromJson(batch["envelope"]!!))
        assertEquals(batch["changes"], JsonArray(opened.map { it.toJson() }))

        val p = obj(want, "presence")
        assertEquals(p["value"], Presence.open(dataKey, str(p, "from"), str(p, "sealed")).toJson())

        val pairing = obj(want, "pairing")
        val b = device("b")
        val pb = Pairing.shared(b.boxPriv, bytes(obj(want, "devices", "a"), "boxPub"))
        assertEquals(str(want, "root"), B64.encode(Pairing.openRoot(pb.key, str(pairing, "sealedRoot"))))
    }

    @Test fun theResignedFlippedByteCasePassesTheSignatureAndFailsOnlyAtTheAead() {
        val c = mustFail().single { str(it, "name") == "flipped byte, re-signed by a" }
        val e = Envelope.fromJson(c["envelope"]!!)
        assertTrue(Ed25519Sig.verify(bytes(c, "signPub"), e.signedText().encodeToByteArray(), B64.decode(e.sig)))
        assertThrows(CannotOpen::class.java) { Sealed.open(dataKey.key, B64.decode(e.sealed), "batch:${e.from}:${e.seq}") }
    }

    @Test fun everyMustFailCaseFailsWithCannotOpen() {
        val cases = mustFail()
        assertTrue(cases.size >= 6)
        for (c in cases) {
            val name = str(c, "name")
            val err = try {
                when (str(c, "kind")) {
                    "batch" -> Envelope.open(dataKey, bytes(c, "signPub"), Envelope.fromJson(c["envelope"]!!))
                    "presence" -> Presence.open(dataKey, str(c, "from"), str(c, "sealed"))
                    "root" -> {
                        val k = DeviceKeys.fromPkcs8(bytes(c, "boxPriv"), bytes(obj(want, "devices", "b"), "signPriv"))
                        Pairing.openRoot(Pairing.shared(k.boxPriv, bytes(c, "theirPub")).key, str(c, "sealed"))
                    }
                    else -> fail("unknown kind in $name")
                }
                null
            } catch (e: CannotOpen) {
                e
            }
            if (err == null) fail("$name opened")
            assertEquals(name, "cannot_open", err!!.message)
        }
    }

    @Test fun ownSealedOutputRoundTripsWithARandomIv() {
        val a = device("a")
        val changes = (obj(want, "batch")["changes"] as JsonArray).items.map { Change.fromJson(it) }
        val env = Envelope.seal(dataKey, a, "dev-a", 8, changes)
        assertEquals(changes, Envelope.open(dataKey, a.signPub, Envelope.fromJson(Json.parse(Json.stringify(env.toJson())))))
        val root = bytes(want, "root")
        val pa = Pairing.shared(a.boxPriv, device("b").boxPub)
        assertArrayEquals(root, Pairing.openRoot(pa.key, Pairing.sealRoot(pa.key, root)))
    }

    private fun mustFail() = (want["mustFail"] as JsonArray).items.map { it as JsonObject }

    // ---- recovery code (contract/README.md "Recovery code") ----

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun codes(kind: String) = (obj(want, "recoveryCode")[kind] as JsonArray).items.map { it as JsonObject }

    @Test fun recoveryCodeMatchesTheValidVectorsBothWays() {
        val valid = codes("valid")
        assertTrue(valid.size >= 5)
        for (v in valid) {
            assertEquals(str(v, "rootHex"), str(v, "code"), RecoveryCode.rootToCode(hex(str(v, "rootHex"))))
            assertArrayEquals(str(v, "code"), hex(str(v, "rootHex")), RecoveryCode.codeToRoot(str(v, "code")))
        }
    }

    @Test fun recoveryCodeRejectsEveryInvalidVectorWithBadCode() {
        val invalid = codes("invalid")
        assertTrue(invalid.size >= 6)
        for (v in invalid) {
            val e = assertThrows(str(v, "why"), BadCode::class.java) { RecoveryCode.codeToRoot(str(v, "input")) }
            assertEquals("bad_code", e.message)
        }
    }
}
