package com.onelifestack.android.account

import com.onelifestack.core.contract.Rebind
import com.onelifestack.core.contract.B64
import com.onelifestack.core.contract.DataKey
import com.onelifestack.core.contract.Ed25519Sig
import com.onelifestack.core.contract.Sealed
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

/**
 * Owner's ruling R-P3-6, tightened in phase 2c to match the web (`rootTrust.ts`: refused outright while the account
 * has no check): a typed recovery code is kept only when it opens the account check. (Was WordsRuleTest; the code
 * replaced the words on 2026-12-01, owner decision; contract/README.md names the refusal `bad_code`.)
 */
class CodeRuleTest {
    private val root = ByteArray(16) { it.toByte() }
    private val other = ByteArray(16) { (it + 1).toByte() }

    // The device count left the rule in phase 2c: empty account or not, no check means no typed code.
    // End to end (empty account and an account with devices) in AccountFlowsTest.
    @Test fun aTypedCodeIsRefusedOnAnEmptyAccountToo() {
        assertEquals(CodeRule.Decision.Refused("no_account_check"), CodeRule.decide(root, ServerCheck.None))
    }

    @Test fun aCodeThatOpensTheCheckIsVerified() {
        assertEquals(CodeRule.Decision.Verified, CodeRule.decide(root, ServerCheck.Blob(AccountCheck.seal(root))))
    }

    @Test fun aCodeThatDoesNotOpenTheCheckIsBadCode() {
        val check = ServerCheck.Blob(AccountCheck.seal(root))
        assertEquals(CodeRule.Decision.Refused("bad_code"), CodeRule.decide(other, check))
        assertEquals(CodeRule.Decision.Refused("bad_code"), CodeRule.decide(other, ServerCheck.Blob("!!")))
    }
}

/** The confirm step after a new account's code is shown: its last group typed, or the recovery file picked. */
class CodeConfirmTest {
    private val code = "2JST-6A6B-VS9W-AFS6-KCP1-M84E-9X4X"
    private val other = "4VRD-YEP5-17A7-ZNWZ-SCNR-Z8ZS-PHX2"

    @Test fun theLastGroupIsReadLikeACode() {
        for (ok in listOf("9X4X", "9x4x", " 9X-4X ", "9x 4x")) assertTrue(ok, CodeConfirm.lastGroupMatches(code, ok))
        assertTrue(CodeConfirm.lastGroupMatches("0000-0000-0000-0000-0000-0000-006X", "oo6x")) // lookalikes
        for (bad in listOf("", "9X4", "9X4XX", "M84E", "9X4Y", "PHX2")) assertFalse(bad, CodeConfirm.lastGroupMatches(code, bad))
    }

    @Test fun theFileMustHoldThisVeryCode() {
        val today = java.time.LocalDate.of(2026, 12, 2)
        assertTrue(CodeConfirm.fileMatches(code, com.onelifestack.core.contract.RecoveryFile.text(code, "a@b.c", today).encodeToByteArray()))
        assertFalse("an older file", CodeConfirm.fileMatches(code, com.onelifestack.core.contract.RecoveryFile.text(other, "a@b.c", today).encodeToByteArray()))
        assertFalse("no code in it", CodeConfirm.fileMatches(code, "milk, eggs".encodeToByteArray()))
        assertFalse("a picture", CodeConfirm.fileMatches(code, byteArrayOf(0x89.toByte(), 0x50, 0, 0xff.toByte())))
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
