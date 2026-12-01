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

    @Test fun theCheckOpensOnlyUnderTheRootThatSealedIt() {
        val check = ServerCheck.Blob(AccountCheck.seal(root))
        assertTrue(AccountCheck.opens(root, check))
        assertFalse(AccountCheck.opens(other, check))
    }

    @Test fun aCheckThatOpensToOtherTextOrUnderOtherAadIsRefused() {
        val key = DataKey.derive(root).key
        val otherText = B64.encode(Sealed.seal(key, "ols-account-no".encodeToByteArray(), "account-check"))
        val otherAad = B64.encode(Sealed.seal(key, "ols-account-ok".encodeToByteArray(), "pair-root"))
        assertFalse(AccountCheck.opens(root, ServerCheck.Blob(otherText)))
        assertFalse(AccountCheck.opens(root, ServerCheck.Blob(otherAad)))
    }

    @Test fun garbageFromTheServerIsRefusedNotThrown() {
        for (bad in listOf("", "!!!", "AAAA", B64.encode(ByteArray(40)))) {
            assertFalse(bad, AccountCheck.opens(root, ServerCheck.Blob(bad)))
        }
    }
}

/** Owner's ruling R-P3-6: typed words never become the account's key unless something can vouch for them. */
class WordsRuleTest {
    private val root = ByteArray(16) { it.toByte() }
    private val other = ByteArray(16) { (it + 1).toByte() }

    @Test fun anEmptyAccountTakesTheWordsAndWritesTheCheck() {
        assertEquals(WordsRule.Decision.FirstDevice, WordsRule.decide(root, otherDevices = 0, ServerCheck.None))
    }

    @Test fun anAccountWithDevicesButNoCheckRefusesTypedWords() {
        assertEquals(
            WordsRule.Decision.Refused("no_account_check"),
            WordsRule.decide(root, otherDevices = 1, ServerCheck.None),
        )
    }

    @Test fun wordsThatOpenTheCheckAreVerifiedWithOrWithoutDevices() {
        val check = ServerCheck.Blob(AccountCheck.seal(root))
        assertEquals(WordsRule.Decision.Verified, WordsRule.decide(root, 2, check))
        assertEquals(WordsRule.Decision.Verified, WordsRule.decide(root, 0, check))
    }

    @Test fun wordsThatDoNotOpenTheCheckAreBadWords() {
        val check = ServerCheck.Blob(AccountCheck.seal(root))
        assertEquals(WordsRule.Decision.Refused("bad_words"), WordsRule.decide(other, 0, check))
        assertEquals(WordsRule.Decision.Refused("bad_words"), WordsRule.decide(other, 3, ServerCheck.Blob("!!")))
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

    // Review fix (e): the real English list, against vectors the web produces (scure/bip39).
    private val english by lazy { WordList.english(java.io.File("src/main/assets/bip39-english.txt").readText()) }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun theAssetIsTheCanonicalEnglishListWhateverTheLineEndings() {
        val text = java.io.File("src/main/assets/bip39-english.txt").readText()
        WordList.english(text.replace("\n", "\r\n"))
        assertThrows(IllegalStateException::class.java) { WordList.english(text.replace("zoo", "zoa")) }
    }

    @Test fun theWebZeroRootVectorMatches() {
        // onelifestack-app apps/web/src/vault/crypto.test.ts: rootToWords(new Uint8Array(16))
        val words = english.toWords(ByteArray(16))
        assertEquals("abandon ".repeat(11) + "about", words.joinToString(" "))
        assertArrayEquals(ByteArray(16), english.toRoot(words.joinToString(" ")))
    }

    @Test fun bip39ReferenceVectorsMatch() {
        // Trezor's BIP-39 vectors (the suite @scure/bip39 is tested against), 128-bit entropy.
        val vectors = mapOf(
            "7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f7f" to
                "legal winner thank year wave sausage worth useful legal winner thank yellow",
            "80808080808080808080808080808080" to
                "letter advice cage absurd amount doctor acoustic avoid letter advice cage above",
            "ffffffffffffffffffffffffffffffff" to "zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo zoo wrong",
            "9e885d952ad362caeb4efe34a8e91bd2" to
                "ozone drill grab fiber curtain grace pudding thank cruise elder eight picnic",
        )
        for ((entropy, phrase) in vectors) {
            assertEquals(entropy, phrase, english.toWords(hex(entropy)).joinToString(" "))
            assertArrayEquals(phrase, hex(entropy), english.toRoot(phrase.uppercase()))
        }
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
