package com.onelifestack.android.account

import com.onelifestack.android.contract.B64
import com.onelifestack.android.contract.DataKey
import com.onelifestack.android.contract.Ed25519Sig
import com.onelifestack.android.contract.Sealed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountCheckTest {
    private val root = ByteArray(16) { it.toByte() }
    private val other = ByteArray(16) { (it + 1).toByte() }

    @Test fun sealedCheckIsOlsAccountOkUnderTheDataKeyWithAadAccountCheck() {
        val check = AccountCheck.seal(root)
        val plain = Sealed.open(DataKey.derive(root).key, B64.decode(check), "account-check")
        assertEquals("ols-account-ok", plain.decodeToString())
    }

    @Test fun eachSealUsesAFreshIv() {
        assertNotEquals(AccountCheck.seal(root), AccountCheck.seal(root))
    }

    @Test fun wordsAreAcceptedWhenTheServerSaysNoCheckExists() {
        assertTrue(AccountCheck.acceptsRoot(root, ServerCheck.None))
    }

    @Test fun wordsAreAcceptedOnlyWhenTheCheckOpensUnderTheirDataKey() {
        val check = ServerCheck.Blob(AccountCheck.seal(root))
        assertTrue(AccountCheck.acceptsRoot(root, check))
        assertFalse(AccountCheck.acceptsRoot(other, check))
    }

    @Test fun aCheckThatOpensToOtherTextOrUnderOtherAadIsRefused() {
        val key = DataKey.derive(root).key
        val otherText = B64.encode(Sealed.seal(key, "ols-account-no".encodeToByteArray(), "account-check"))
        val otherAad = B64.encode(Sealed.seal(key, "ols-account-ok".encodeToByteArray(), "pair-root"))
        assertFalse(AccountCheck.acceptsRoot(root, ServerCheck.Blob(otherText)))
        assertFalse(AccountCheck.acceptsRoot(root, ServerCheck.Blob(otherAad)))
    }

    @Test fun garbageFromTheServerIsRefusedNotThrown() {
        for (bad in listOf("", "!!!", "AAAA", B64.encode(ByteArray(40)))) {
            assertFalse(bad, AccountCheck.acceptsRoot(root, ServerCheck.Blob(bad)))
        }
    }
}

class RebindTest {
    private val seed = ByteArray(32) { 7 }

    @Test fun proofIsEd25519OverOlsRebindUserDeviceAt() {
        val sig = Rebind.proof(seed, "user-1", "dev-1", 1_764_547_200_123)
        val msg = "ols-rebind|user-1|dev-1|1764547200123".encodeToByteArray()
        assertTrue(Ed25519Sig.verify(Ed25519Sig.publicOf(seed), msg, B64.decode(sig)))
        assertEquals(sig, Rebind.proof(seed, "user-1", "dev-1", 1_764_547_200_123)) // Ed25519 is deterministic
    }

    @Test fun ids_must_not_contain_the_separator() {
        assertThrows(IllegalArgumentException::class.java) { Rebind.proof(seed, "a|b", "dev", 1) }
        assertThrows(IllegalArgumentException::class.java) { Rebind.proof(seed, "u", "d|x", 1) }
    }

    @Test fun serverTimeComesFromAnHttpDateHeader() {
        assertEquals(1_764_547_200_000, Rebind.serverTimeMs("Mon, 01 Dec 2025 00:00:00 GMT"))
        assertNull(Rebind.serverTimeMs(null))
        assertNull(Rebind.serverTimeMs("yesterday"))
    }
}

class Bip39Test {
    // BIP-39 reference vectors (index form, so no word list is needed here).
    @Test fun zeroEntropyIsAbandonTimesElevenThenAbout() {
        val idx = Bip39.toIndices(ByteArray(16))
        assertArrayEquals(IntArray(11) + intArrayOf(3), idx)
        assertArrayEquals(ByteArray(16), Bip39.fromIndices(idx))
    }

    @Test fun allOnesEntropyIsZooTimesElevenThenWrong() {
        val idx = Bip39.toIndices(ByteArray(16) { -1 })
        assertArrayEquals(IntArray(11) { 2047 } + intArrayOf(2037), idx)
    }

    @Test fun roundTripsRandomRoots() {
        repeat(200) {
            val root = java.security.SecureRandom().let { r -> ByteArray(16).also { r.nextBytes(it) } }
            assertArrayEquals(root, Bip39.fromIndices(Bip39.toIndices(root)))
        }
    }

    @Test fun aWrongChecksumOrShapeIsBadWords() {
        val idx = Bip39.toIndices(ByteArray(16))
        idx[11] = 4
        assertThrows(BadWords::class.java) { Bip39.fromIndices(idx) }
        assertThrows(BadWords::class.java) { Bip39.fromIndices(IntArray(11)) }
        assertThrows(BadWords::class.java) { Bip39.fromIndices(IntArray(12) { 2048 }) }
        assertThrows(IllegalArgumentException::class.java) { Bip39.toIndices(ByteArray(15)) }
    }

    @Test fun wordsMapThroughTheListAndAreNormalised() {
        val list = WordList((0 until 2048).map { "w" + it.toString().padStart(4, '0') })
        val root = ByteArray(16) { (it * 17).toByte() }
        val words = list.toWords(root)
        assertEquals(12, words.size)
        assertArrayEquals(root, list.toRoot(words.joinToString("  ") { " ${it.uppercase()} " }))
        assertThrows(BadWords::class.java) { list.toRoot("nope " + words.drop(1).joinToString(" ")) }
    }

    @Test fun aWordListMustBe2048SortedUniqueWords() {
        assertThrows(IllegalArgumentException::class.java) { WordList(List(2047) { "a$it" }) }
        assertThrows(IllegalArgumentException::class.java) { WordList(List(2048) { "same" }) }
    }

    @Test fun theQuizAsksThreeDistinctPositionsAndChecksAnswers() {
        val words = List(12) { "w$it" }
        val quiz = WordQuiz.pick(java.util.Random(1))
        assertEquals(3, quiz.positions.toSet().size)
        assertTrue(quiz.positions.all { it in 0..11 })
        assertTrue(quiz.check(words, quiz.positions.map { " W$it " }))
        assertFalse(quiz.check(words, quiz.positions.map { "w$it" }.reversed()))
        assertFalse(quiz.check(words, listOf("x")))
    }
}
