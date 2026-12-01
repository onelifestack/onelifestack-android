package com.onelifestack.android.pairing

import com.onelifestack.android.contract.CannotOpen
import com.onelifestack.android.contract.Pairing
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import java.security.SecureRandom

/*
 * The two sides of pairing as pure state machines (contract/README.md "Order on the typed-code path" and "One-shot
 * rules"). They do no I/O: a driver polls the relay, feeds what it read in, and performs the returned action. The
 * server is untrusted, so every one-shot rule is enforced here; any breach moves to Aborted and the person starts
 * again with a new code.
 *
 * SendReady and Reveal are handed out once. If that request fails, the driver resends the same bytes it was given
 * (it keeps the Action) until the next view shows them arrived; it never asks the machine again. The same goes for
 * the sealed root from `approve`: a second `approve` throws, so a failed approve request resends the same string.
 * The machines are not thread-safe: drive each one from a single thread.
 *
 * The views are typed; `pairing/PairingDrivers.kt` maps the docs/API.md wire shapes onto them.
 */

/** What the new device reads from its poll (with its X-Pair-Secret). [nonce] is the server's echo of `ready`. */
data class NewView(val commit: String?, val claimerPub: ByteArray?, val accountEmail: String?, val nonce: ByteArray?)

/** What the claimer reads from the claimer-only view. */
data class ClaimerView(val newPub: ByteArray?, val nonce: ByteArray?)

private class OneTimeKey {
    var priv: ByteArray? = ByteArray(32).also { SecureRandom().nextBytes(it) }
    val pub: ByteArray = X25519PrivateKeyParameters(priv!!, 0).generatePublicKey().encoded

    fun forget() {
        priv?.fill(0)
        priv = null
    }
}

/** Null when the key is forgotten or the peer key is bad (wrong length, low order). */
private fun shared(key: OneTimeKey, theirPub: ByteArray): Pairing.Paired? {
    val priv = key.priv ?: return null
    return try {
        Pairing.shared(priv, theirPub)
    } catch (e: IllegalArgumentException) {
        null
    }
}

/** The phone joining an account: shows the QR / code, then the digits and "Joining <email>". */
class NewDevicePairing {
    sealed interface State {
        data object Waiting : State
        data class Confirm(val digits: String, val accountEmail: String) : State
        data object Collecting : State
        data object Done : State
        data class Aborted(val reason: String) : State
        data object Cancelled : State
    }

    sealed interface Action {
        data object None : Action
        class SendReady(val nonce: ByteArray) : Action
    }

    private val key = OneTimeKey()
    val pub: ByteArray get() = key.pub

    var state: State = State.Waiting
        private set

    private var commit: String? = null
    private var email: String? = null
    private var nonce: ByteArray? = null
    private var claimerPub: ByteArray? = null
    private var paired: Pairing.Paired? = null

    private val live get() = state == State.Waiting || state is State.Confirm || state == State.Collecting

    fun onPoll(view: NewView): Action {
        if (!live) return Action.None
        view.accountEmail?.let { e ->
            if (email == null) email = e else if (e != email) return abort("email_changed")
        }
        view.commit?.let { c ->
            if (commit == null) commit = c else if (c != commit) return abort("commit_changed")
        }
        view.nonce?.let { echoed ->
            val sent = nonce ?: return abort("nonce_before_ready")
            if (!echoed.contentEquals(sent)) return abort("nonce_changed")
        }
        val reveal = view.claimerPub
        if (reveal != null) {
            if (nonce == null) return abort("reveal_before_ready")
            val seen = claimerPub
            if (seen != null) {
                return if (seen.contentEquals(reveal)) Action.None else abort("reveal_changed")
            }
            if (Pairing.commitOf(reveal) != commit) return abort("commit_mismatch")
            val p = shared(key, reveal) ?: return abort("bad_key")
            val e = email ?: return abort("no_email")
            claimerPub = reveal.copyOf()
            paired = p
            state = State.Confirm(Pairing.checkCode(key.pub, reveal, p.check, nonce!!), e)
            return Action.None
        }
        if (commit != null && nonce == null) {
            val n = Pairing.newNonce()
            nonce = n
            return Action.SendReady(n.copyOf())
        }
        return Action.None
    }

    /** The person saw matching digits and the right email. Only now may the driver poll for the approval. */
    fun confirm() {
        check(state is State.Confirm) { "nothing to confirm" }
        state = State.Collecting
    }

    /**
     * The sealed root from the collect call. Returns the 16-byte root, or null if it does not open (now Aborted) or
     * the pairing already ended (aborted, cancelled, or done by an earlier reply). Calling it before [confirm] is a
     * bug and throws.
     */
    fun onCollected(sealedRoot: String): ByteArray? {
        if (state is State.Aborted || state == State.Cancelled || state == State.Done) return null
        check(state == State.Collecting) { "not confirmed" }
        return try {
            Pairing.openRoot(paired!!.key, sealedRoot).also {
                state = State.Done
                key.forget()
                paired = null
            }
        } catch (e: CannotOpen) { // openRoot maps every bad shape (not base64, wrong size, wrong key) to CannotOpen
            abort("root_cannot_open")
            null
        }
    }

    /** Drops the one-time key (`forgetPairing`). A finished or aborted pairing keeps its state. */
    fun cancel() {
        if (live) state = State.Cancelled
        key.forget()
        paired = null
    }

    private fun abort(reason: String): Action {
        state = State.Aborted(reason)
        key.forget()
        paired = null
        return Action.None
    }
}

/**
 * The signed-in device approving a new one. [expectedNewPub] is the key from the scanned QR, or null on the typed
 * code path.
 */
class ClaimerPairing(private val expectedNewPub: ByteArray?) {
    sealed interface State {
        data object Claiming : State
        data object WaitingNonce : State
        data class Compare(val digits: String) : State
        data object Approved : State
        data class Aborted(val reason: String) : State
        data object Cancelled : State
    }

    sealed interface Action {
        data object None : Action
        class Reveal(val claimerPub: ByteArray) : Action
    }

    private val key = OneTimeKey()
    val pub: ByteArray get() = key.pub

    /** Sent with the claim, instead of the key. */
    val commit: String = Pairing.commitOf(key.pub)

    var state: State = State.Claiming
        private set

    private var newPub: ByteArray? = null
    private var nonce: ByteArray? = null
    private var paired: Pairing.Paired? = null

    /** The claim response's `newPub` is fixed here, and must equal the QR's when there was one. */
    fun onClaimed(claimedNewPub: ByteArray) {
        check(state == State.Claiming) { "already claimed" }
        if (expectedNewPub != null && !expectedNewPub.contentEquals(claimedNewPub)) {
            abort("new_pub_mismatch")
            return
        }
        newPub = claimedNewPub.copyOf()
        state = State.WaitingNonce
    }

    fun onClaimerView(view: ClaimerView): Action {
        if (state != State.WaitingNonce && state !is State.Compare) return Action.None
        view.newPub?.let { if (!it.contentEquals(newPub)) return abort("new_pub_changed") }
        val n = view.nonce ?: return Action.None
        val seen = nonce
        if (seen != null) return if (seen.contentEquals(n)) Action.None else abort("nonce_changed")
        if (n.size != 32) return abort("bad_nonce")
        val p = shared(key, newPub!!) ?: return abort("bad_key")
        nonce = n.copyOf()
        paired = p
        state = State.Compare(Pairing.checkCode(key.pub, newPub!!, p.check, n))
        return Action.Reveal(key.pub.copyOf())
    }

    /** The person saw matching digits on both screens: the root sealed for the new device. */
    fun approve(root: ByteArray): String {
        check(state is State.Compare) { "nothing to approve" }
        require(root.size == 16) { "root must be 16 bytes" }
        val sealed = Pairing.sealRoot(paired!!.key, root)
        state = State.Approved
        key.forget()
        paired = null
        return sealed
    }

    /** Drops the one-time key. A finished or aborted pairing keeps its state. */
    fun cancel() {
        if (state == State.Claiming || state == State.WaitingNonce || state is State.Compare) state = State.Cancelled
        key.forget()
        paired = null
    }

    private fun abort(reason: String): Action {
        state = State.Aborted(reason)
        key.forget()
        paired = null
        return Action.None
    }
}

/**
 * The new device shows a fresh code every 30 s until one is claimed. Pass a monotonic clock
 * (`SystemClock.elapsedRealtime`), not wall time, so a clock change cannot stop rotation. The driver cancels the
 * replaced [NewDevicePairing] so its key is wiped.
 * Each new code is a new pairing created with `replaces`.
 */
object CodeRotation {
    const val PERIOD_MS = 30_000L
    fun due(createdAtMs: Long, nowMs: Long, claimed: Boolean): Boolean = !claimed && nowMs - createdAtMs >= PERIOD_MS
}
