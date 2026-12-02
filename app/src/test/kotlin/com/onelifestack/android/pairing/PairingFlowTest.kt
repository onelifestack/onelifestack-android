package com.onelifestack.android.pairing

import com.onelifestack.android.contract.Pairing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** One pairing record as the server would hold it, typed. Tests play a dishonest relay by changing its fields. */
private class FakeServer(val email: String? = "a@example.com") {
    var newPub: ByteArray? = null
    var commit: String? = null
    var nonce: ByteArray? = null
    var claimerPub: ByteArray? = null
    var sealedRoot: String? = null
    var claimed = false

    fun create(pub: ByteArray) { newPub = pub }
    fun claim(commit: String): ByteArray { this.commit = commit; claimed = true; return newPub!! }
    fun newView() = NewView(commit, claimerPub, if (claimed) email else null, nonce)
    fun claimerView() = ClaimerView(newPub, nonce)
}

private class Run(val server: FakeServer = FakeServer(), qrPub: Boolean = true) {
    val newSide = NewDevicePairing()
    init { server.create(newSide.pub) }
    val claimer = ClaimerPairing(expectedNewPub = if (qrPub) newSide.pub else null)
    val root = ByteArray(16) { (it * 3).toByte() }

    fun newPoll() {
        when (val a = newSide.onPoll(server.newView())) {
            is NewDevicePairing.Action.SendReady -> server.nonce = a.nonce
            NewDevicePairing.Action.None -> Unit
        }
    }

    fun claimerPoll() {
        when (val a = claimer.onClaimerView(server.claimerView())) {
            is ClaimerPairing.Action.Reveal -> server.claimerPub = a.claimerPub
            ClaimerPairing.Action.None -> Unit
        }
    }

    /** Honest order up to both sides showing digits. */
    fun toDigits() {
        claimer.onClaimed(server.claim(claimer.commit))
        newPoll() // sees the commit, sends ready
        claimerPoll() // sees the nonce, reveals
        newPoll() // sees the reveal, shows digits
    }
}

class PairingFlowTest {
    @Test fun honestRunShowsTheSameDigitsAndEmailThenMovesTheRoot() {
        val r = Run()
        r.toDigits()
        val n = r.newSide.state as NewDevicePairing.State.Confirm
        val c = r.claimer.state as ClaimerPairing.State.Compare
        assertEquals(c.digits, n.digits)
        assertEquals(6, n.digits.length)
        assertEquals("a@example.com", n.accountEmail)

        r.server.sealedRoot = r.claimer.approve(r.root)
        assertTrue(r.claimer.state is ClaimerPairing.State.Approved)
        r.newSide.confirm()
        val done = r.newSide.onCollected(r.server.sealedRoot!!)
        assertArrayEquals(r.root, done)
        assertTrue(r.newSide.state is NewDevicePairing.State.Done)
    }

    @Test fun typedCodePathWithoutAQrKeyWorksToo() {
        val r = Run(qrPub = false)
        r.toDigits()
        assertTrue(r.newSide.state is NewDevicePairing.State.Confirm)
        assertTrue(r.claimer.state is ClaimerPairing.State.Compare)
    }

    @Test fun newDeviceCannotCollectBeforeTheConfirm() {
        val r = Run()
        r.toDigits()
        r.server.sealedRoot = r.claimer.approve(r.root)
        assertThrows(IllegalStateException::class.java) { r.newSide.onCollected(r.server.sealedRoot!!) }
    }

    @Test fun cancelForgetsTheKeysAndRefusesEverythingAfter() {
        val r = Run()
        r.toDigits()
        r.newSide.cancel()
        assertEquals(NewDevicePairing.State.Cancelled, r.newSide.state)
        assertThrows(IllegalStateException::class.java) { r.newSide.confirm() }
        assertEquals(NewDevicePairing.Action.None, r.newSide.onPoll(r.server.newView()))
        r.claimer.cancel()
        assertThrows(IllegalStateException::class.java) { r.claimer.approve(r.root) }
    }

    @Test fun newDeviceSendsASingleReady() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        assertTrue(r.newSide.onPoll(r.server.newView()) is NewDevicePairing.Action.SendReady)
        assertEquals(NewDevicePairing.Action.None, r.newSide.onPoll(r.server.newView()))
    }

    // One-shot aborts, new-device side.

    @Test fun relaySwappingTheClaimerKeyFailsTheCommit() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.newPoll()
        r.claimerPoll()
        r.server.claimerPub = NewDevicePairing().pub // the relay's own key
        r.newPoll()
        assertAborted(r.newSide, "commit_mismatch")
    }

    @Test fun aChangedCommitAborts() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.newPoll()
        r.server.commit = Pairing.commitOf(ByteArray(32) { 1 })
        r.newPoll()
        assertAborted(r.newSide, "commit_changed")
    }

    @Test fun aRevealBeforeReadyAborts() {
        val r = Run()
        r.server.commit = r.claimer.commit
        r.server.claimed = true
        r.server.claimerPub = r.claimer.pub
        r.newPoll()
        assertAborted(r.newSide, "reveal_before_ready")
    }

    @Test fun aSecondDifferentRevealAborts() {
        val r = Run()
        r.toDigits()
        r.server.claimerPub = NewDevicePairing().pub
        r.newPoll()
        assertAborted(r.newSide, "reveal_changed")
    }

    @Test fun aChangedAccountEmailAborts() {
        val r = Run()
        r.toDigits()
        r.newSide.onPoll(NewView(r.server.commit, r.server.claimerPub, "evil@example.com", r.server.nonce))
        assertAborted(r.newSide, "email_changed")
    }

    // Review fix (c): the poll echoes the nonce; it must be the one this device sent.

    @Test fun aChangedEchoedNonceAborts() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.newPoll() // sends ready
        r.server.nonce = ByteArray(32) { 9 }
        r.newPoll()
        assertAborted(r.newSide, "nonce_changed")
    }

    @Test fun aChangedEchoedNonceAbortsEvenAfterTheDigits() {
        val r = Run()
        r.toDigits()
        r.newSide.confirm()
        r.newSide.onPoll(NewView(r.server.commit, r.server.claimerPub, "a@example.com", ByteArray(32) { 9 }))
        assertAborted(r.newSide, "nonce_changed")
    }

    @Test fun aNonceEchoedBeforeThisDeviceSentOneAborts() {
        val r = Run()
        r.newSide.onPoll(NewView(null, null, null, ByteArray(32) { 1 }))
        assertAborted(r.newSide, "nonce_before_ready")
    }

    @Test fun aRevealWithoutAnAccountEmailAborts() {
        val r = Run(FakeServer(email = null))
        r.toDigits()
        assertAborted(r.newSide, "no_email")
    }

    @Test fun aLowOrderClaimerKeyAborts() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(Pairing.commitOf(ByteArray(32))))
        r.newPoll()
        r.server.claimerPub = ByteArray(32)
        r.newPoll()
        assertAborted(r.newSide, "bad_key")
    }

    @Test fun aRootSealedUnderAnotherKeyAborts() {
        val r = Run()
        r.toDigits()
        val other = Run()
        other.toDigits()
        r.newSide.confirm()
        assertNull(runCatching { r.newSide.onCollected(other.claimer.approve(other.root)) }.getOrNull())
        assertAborted(r.newSide, "root_cannot_open")
    }

    // Review fix (b): whatever the relay puts in sealedRoot, collecting aborts and never throws.

    @Test fun aGarbageSealedRootAbortsWithoutThrowing() {
        val garbage = listOf(
            "", "!!!", "AAAA", "not base64 at all", "\u0000",
            java.util.Base64.getEncoder().encodeToString(ByteArray(40) { 7 }),
            java.util.Base64.getEncoder().encodeToString(ByteArray(1) { 1 }),
            "A".repeat(100_000),
        )
        for (g in garbage) {
            val r = Run()
            r.toDigits()
            r.newSide.confirm()
            assertNull(g.take(20), r.newSide.onCollected(g))
            assertAborted(r.newSide, "root_cannot_open")
        }
    }

    // One-shot aborts, claimer side.

    @Test fun claimResponseWithAnotherKeyThanTheQrAborts() {
        val r = Run()
        r.claimer.onClaimed(NewDevicePairing().pub)
        assertAborted(r.claimer, "new_pub_mismatch")
    }

    @Test fun claimerViewWithAChangedNewPubAborts() {
        val r = Run(qrPub = false)
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.server.newPub = NewDevicePairing().pub
        r.claimerPoll()
        assertAborted(r.claimer, "new_pub_changed")
    }

    @Test fun claimerRevealsExactlyOnce() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.newPoll()
        assertTrue(r.claimer.onClaimerView(r.server.claimerView()) is ClaimerPairing.Action.Reveal)
        assertEquals(ClaimerPairing.Action.None, r.claimer.onClaimerView(r.server.claimerView()))
    }

    @Test fun claimerNoncePinnedAtFirstSightAChangeAborts() {
        val r = Run()
        r.toDigits()
        r.server.nonce = ByteArray(32) { 5 }
        r.claimerPoll()
        assertAborted(r.claimer, "nonce_changed")
    }

    @Test fun claimerRefusesAMalformedNonce() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.server.nonce = ByteArray(31)
        r.claimerPoll()
        assertAborted(r.claimer, "bad_nonce")
        assertNull(r.server.claimerPub)
    }

    @Test fun claimerCannotApproveBeforeComparing() {
        val r = Run()
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        assertThrows(IllegalStateException::class.java) { r.claimer.approve(r.root) }
        assertFalse(r.claimer.state is ClaimerPairing.State.Approved)
    }

    @Test fun claimerAbortsOnALowOrderNewPubBeforeRevealing() {
        val r = Run(qrPub = false)
        r.server.newPub = ByteArray(32)
        r.claimer.onClaimed(r.server.claim(r.claimer.commit))
        r.newPoll()
        r.claimerPoll()
        assertAborted(r.claimer, "bad_key")
        assertNull(r.server.claimerPub)
    }

    @Test fun cancelDoesNotOverwriteAFinishedPairing() {
        val r = Run()
        r.toDigits()
        r.server.sealedRoot = r.claimer.approve(r.root)
        r.claimer.cancel()
        assertEquals(ClaimerPairing.State.Approved, r.claimer.state)
        r.newSide.confirm()
        r.newSide.onCollected(r.server.sealedRoot!!)
        r.newSide.cancel()
        assertEquals(NewDevicePairing.State.Done, r.newSide.state)
        val a = Run()
        a.newSide.onPoll(NewView(null, ByteArray(32), "x@example.com", null))
        a.newSide.cancel()
        assertAborted(a.newSide, "reveal_before_ready")
    }

    @Test fun approveRefusesARootThatIsNot16Bytes() {
        val r = Run()
        r.toDigits()
        assertThrows(IllegalArgumentException::class.java) { r.claimer.approve(ByteArray(15)) }
        assertTrue(r.claimer.state is ClaimerPairing.State.Compare)
    }

    @Test fun aCollectReplyAfterAnAbortReturnsNull() {
        val r = Run()
        r.toDigits()
        r.server.sealedRoot = r.claimer.approve(r.root)
        r.newSide.confirm()
        r.newSide.onPoll(NewView(r.server.commit, r.server.claimerPub, "evil@example.com", r.server.nonce))
        assertNull(r.newSide.onCollected(r.server.sealedRoot!!))
        assertAborted(r.newSide, "email_changed")
    }

    @Test fun aLateSecondCollectReplyAfterDoneIsIgnored() {
        val r = Run()
        r.toDigits()
        r.server.sealedRoot = r.claimer.approve(r.root)
        r.newSide.confirm()
        r.newSide.onCollected(r.server.sealedRoot!!)
        assertNull(r.newSide.onCollected(r.server.sealedRoot!!))
        assertEquals(NewDevicePairing.State.Done, r.newSide.state)
    }

    // Code rotation (new device shows a fresh code every 30 s until it is claimed).

    @Test fun rotatesEvery30sOnlyWhileUnclaimed() {
        assertFalse(CodeRotation.due(createdAtMs = 0, nowMs = 29_999, claimed = false))
        assertTrue(CodeRotation.due(createdAtMs = 0, nowMs = 30_000, claimed = false))
        assertFalse(CodeRotation.due(createdAtMs = 0, nowMs = 90_000, claimed = true))
    }

    private fun assertAborted(p: NewDevicePairing, why: String) =
        assertEquals(NewDevicePairing.State.Aborted(why), p.state)

    private fun assertAborted(p: ClaimerPairing, why: String) =
        assertEquals(ClaimerPairing.State.Aborted(why), p.state)
}
