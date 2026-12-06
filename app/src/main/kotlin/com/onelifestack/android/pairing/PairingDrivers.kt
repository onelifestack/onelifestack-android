package com.onelifestack.android.pairing

import com.onelifestack.core.contract.B64
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.PairCreated
import com.onelifestack.android.net.ServerApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.util.Base64

/** A pairing that stopped: a one-shot rule broke, or the server said it is over. The person starts again. */
class PairingFailed(val reason: String) : Exception("pairing_failed: $reason") {
    /** Plain words for the person; the reason code itself is for logs. */
    val plain: String
        get() = when (reason) {
            "expired", "gone" -> "The code expired. Start again with a new code."
            "already_claimed" -> "That code was already used. Start again with a new code."
            "rate_limited" -> "Too many tries. Wait a few minutes, then start again."
            "claimer_gone" -> "The other device was signed out. Start again from a signed-in device."
            "pkce_claimer" -> PKCE_CLAIMER
            "not_found" -> "That pairing no longer exists. Start again with a new code."
            "network" -> "Can't reach OneLifeStack. Check your connection and start again."
            else -> "Pairing stopped for your safety. Start again with a new code."
        }

    companion object {
        /** 403 `pkce_claimer`: a phone signed in through the browser may not approve a pairing by code (server rule). */
        const val PKCE_CLAIMER = "This phone signed in through the browser, so it can't approve a new device by code. " +
            "On the new device, sign in to your account in its browser instead."
    }
}

/** `ols-pair:1:<id>:<code>:<newPub b64url>` (docs/API.md "Pairing"; web `parseQr`). */
object PairQr {
    private val RE = Regex("^ols-pair:1:([^:]+):([^:]+):([A-Za-z0-9_-]{43})$")

    data class Parsed(val id: String, val code: String, val newPub: ByteArray)

    fun build(id: String, code: String, newPub: ByteArray): String =
        "ols-pair:1:$id:$code:" + Base64.getUrlEncoder().withoutPadding().encodeToString(newPub)

    fun parse(text: String): Parsed? {
        val m = RE.matchEntire(text.trim()) ?: return null
        val pub = try {
            Base64.getUrlDecoder().decode(m.groupValues[3])
        } catch (e: IllegalArgumentException) {
            return null
        }
        return if (pub.size == 32) Parsed(m.groupValues[1], m.groupValues[2], pub) else null
    }

    /** `XXXX-XXXX` for display; the server takes it with or without the dash, any case. */
    fun display(code: String): String {
        val c = code.replace("-", "").uppercase()
        return if (c.length == 8) c.take(4) + "-" + c.drop(4) else c
    }

    /** What the person typed, tidied: Crockford base32 has no I L O U, so it may contain only the other letters. */
    fun normalise(typed: String): String? {
        val c = typed.filter { it.isLetterOrDigit() }.uppercase()
        return if (c.length == 8 && c.all { it in "0123456789ABCDEFGHJKMNPQRSTVWXYZ" }) c else null
    }
}

private fun raw32(s: String?, what: String): ByteArray? {
    if (s == null) return null
    val b = try {
        B64.decode(s)
    } catch (e: IllegalArgumentException) {
        throw PairingFailed("bad_$what")
    }
    if (b.size != 32) throw PairingFailed("bad_$what")
    return b
}

/**
 * The new device (this phone joining an account): shows a QR and code that rotate every 30 s until claimed, sends
 * `ready` once, shows the digits and "Joining <email>", and collects the root and token only after [confirm].
 * Cancel by cancelling the coroutine running [run]; the one-time keys are dropped either way.
 *
 * A session is capped at [sessionMs] (review, phase 2c): from the start until a claim, again from the claim until
 * the digits show, and again from [confirm] until the root arrives. Past it, network retries included, [run] shows [State.Expired] and returns null.
 */
class NewDeviceDriver(
    private val api: ServerApi,
    private val name: String,
    private val elapsedMs: () -> Long,
    private val pollMs: Long = 2_000,
    private val sessionMs: Long = SESSION_MS,
    private val onState: (State) -> Unit,
) {
    sealed interface State {
        data object Starting : State

        /** [claimed]: another device took this code; it no longer rotates. */
        data class ShowCode(val code: String, val qr: String, val claimed: Boolean = false) : State
        data class Confirm(val digits: String, val accountEmail: String) : State
        data object Collecting : State

        /** The session ran out ([sessionMs]); nothing more is sent. The person may show a new code. */
        data object Expired : State
    }

    /** The cap passed: [run] ends quietly. */
    private class Over : Exception()

    private var deadline = Long.MAX_VALUE

    private fun checkDeadline() {
        if (elapsedMs() >= deadline) throw Over()
    }

    class Joined(val root: ByteArray, val token: String, val accountEmail: String) {
        override fun toString() = "Joined($accountEmail)"
    }

    private val confirmed = CompletableDeferred<Unit>()

    /** The person saw the same digits on both screens and the right email. */
    fun confirm() {
        confirmed.complete(Unit)
    }

    /** The root and token, or null when the session ran out ([State.Expired] was shown). */
    suspend fun run(): Joined? {
        deadline = elapsedMs() + sessionMs
        return try {
            session()
        } catch (e: Over) {
            onState(State.Expired)
            null
        }
    }

    private suspend fun session(): Joined {
        onState(State.Starting)
        var machine = NewDevicePairing()
        var created = api.pairCreate(machine.pub, name, null)
        var createdAt = elapsedMs()
        var claimed = false
        var pendingReady: ByteArray? = null
        var email: String? = null
        var expired = false
        fun shown() = State.ShowCode(PairQr.display(created.code), PairQr.build(created.id, created.code, machine.pub), claimed)
        try {
            // until both sides show digits
            while (true) {
                checkDeadline()
                if (expired || CodeRotation.due(createdAt, elapsedMs(), claimed)) {
                    expired = false
                    // a server answering 410 at once must not drive a tight create loop
                    val wait = createdAt + MIN_CREATE_GAP_MS - elapsedMs()
                    if (wait > 0) delay(wait)
                    checkDeadline()
                    val next = NewDevicePairing()
                    val c = create(next.pub, created.id to created.secret)
                    machine.cancel()
                    machine = next
                    created = c
                    createdAt = elapsedMs()
                }
                onState(shown())
                val p = poll(created, claimed)
                if (p == null) {
                    expired = true // expired before a claim: a new code right away
                    continue
                } else {
                    if (p.claimerCommit != null && !claimed) {
                        claimed = true
                        // a claim late in the window must leave time to reach and compare the digits
                        deadline = elapsedMs() + sessionMs
                        onState(shown()) // no longer "changes every 30 seconds"
                    }
                    val action = machine.onPoll(NewView(p.claimerCommit, raw32(p.claimerPub, "key"), p.accountEmail, raw32(p.nonce, "nonce")))
                    if (action is NewDevicePairing.Action.SendReady) pendingReady = action.nonce
                    pendingReady?.let { n -> if (sendReady(created, n)) pendingReady = null }
                    when (val s = machine.state) {
                        is NewDevicePairing.State.Aborted -> throw PairingFailed(s.reason)
                        is NewDevicePairing.State.Confirm -> {
                            email = s.accountEmail
                            onState(State.Confirm(s.digits, s.accountEmail))
                            break
                        }
                        else -> Unit
                    }
                }
                delay(pollMs)
            }
            confirmed.await() // no calls while the person compares the digits
            machine.confirm()
            deadline = elapsedMs() + sessionMs
            onState(State.Collecting)
            while (true) {
                checkDeadline()
                val p = poll(created, true) ?: throw PairingFailed("expired")
                machine.onPoll(NewView(p.claimerCommit, raw32(p.claimerPub, "key"), p.accountEmail, raw32(p.nonce, "nonce")))
                (machine.state as? NewDevicePairing.State.Aborted)?.let { throw PairingFailed(it.reason) }
                if (p.status == "done") {
                    val sealed = p.sealedRoot
                    val token = p.token
                    if (sealed == null || token == null) throw PairingFailed("incomplete")
                    val root = machine.onCollected(sealed) ?: throw PairingFailed("root_cannot_open")
                    return Joined(root, token, email!!)
                }
                delay(pollMs)
            }
        } finally {
            machine.cancel()
        }
    }

    /** A new code to replace [replaces]; a network blip is retried (the old code stays up meanwhile). */
    private suspend fun create(pub: ByteArray, replaces: Pair<String, String>): PairCreated {
        while (true) {
            checkDeadline()
            try {
                return api.pairCreate(pub, name, replaces)
            } catch (e: ApiError) {
                if (e.status != 0) throw PairingFailed(e.code)
                delay(pollMs)
            }
        }
    }

    /** One poll. Null for an expired pairing before any claim (the caller rotates); a network blip is retried. */
    private suspend fun poll(c: PairCreated, claimed: Boolean): com.onelifestack.android.net.PairPoll? {
        while (true) {
            checkDeadline()
            try {
                return api.pairPoll(c.id, c.secret)
            } catch (e: ApiError) {
                when {
                    e.status == 0 -> delay(pollMs)
                    e.status == 410 && !claimed && e.code != "claimer_gone" -> return null
                    else -> throw PairingFailed(e.code)
                }
            }
        }
    }

    companion object {
        /** A session's cap: a code nobody claims, or a join that never arrives, stops talking to the server. */
        const val SESSION_MS = 10 * 60_000L

        /** New pairings are at least this far apart, whatever the server answers. */
        const val MIN_CREATE_GAP_MS = 2_000L
    }

    /** True once the server has it (an `already_ready` answer means an earlier try arrived). */
    private suspend fun sendReady(c: PairCreated, nonce: ByteArray): Boolean =
        try {
            api.pairReady(c.id, c.secret, nonce)
            true
        } catch (e: ApiError) {
            when {
                e.status == 409 && e.code == "already_ready" -> true
                e.status == 0 -> false // resend the same nonce next round
                else -> throw PairingFailed(e.code)
            }
        }
}

/**
 * The signed-in device approving a new one: "Type a code" ([expectedNewPub] null) or "Scan a code" (the key and id
 * from the QR). [start] claims, waits for the nonce, reveals once and returns the digits; [approve] sends the root.
 */
class ClaimerDriver(
    private val api: ServerApi,
    private val token: String,
    private val expectedNewPub: ByteArray? = null,
    private val expectedId: String? = null,
    private val pollMs: Long = 2_000,
) {
    data class Compare(val digits: String, val deviceName: String)

    private val machine = ClaimerPairing(expectedNewPub)
    private var id: String? = null
    private var sealed: String? = null

    suspend fun start(code: String): Compare {
        try {
            val c = try {
                api.pairClaim(token, code, machine.commit)
            } catch (e: ApiError) {
                // the server's own refusals of this claimer, in plain words; the rest as before
                if (e.code == "pkce_claimer" || e.code == "claimer_gone") throw PairingFailed(e.code)
                throw e
            }
            if (expectedId != null && c.id != expectedId) throw PairingFailed("pairing_mismatch")
            id = c.id
            machine.onClaimed(raw32(c.newPub, "key")!!)
            failIfAborted()
            var reveal: ByteArray? = null
            while (true) {
                val v = claimerView(c.id)
                val a = machine.onClaimerView(ClaimerView(null, raw32(v.nonce, "nonce")))
                failIfAborted()
                if (a is ClaimerPairing.Action.Reveal) reveal = a.claimerPub
                val r = reveal
                if (r != null) {
                    sendReveal(c.id, r)
                    // the relay must not swap the nonce after the reveal: read it once more before showing digits
                    val again = raw32(claimerView(c.id).nonce, "nonce") ?: throw PairingFailed("nonce_changed")
                    machine.onClaimerView(ClaimerView(null, again))
                    failIfAborted()
                    val s = machine.state as ClaimerPairing.State.Compare
                    return Compare(s.digits, c.name)
                }
                delay(pollMs)
            }
        } catch (e: Exception) {
            machine.cancel()
            throw e
        }
    }

    /** After the person saw the same digits on both screens. Resends the same sealed root after a network blip. */
    suspend fun approve(root: ByteArray) {
        val s = sealed ?: machine.approve(root).also { sealed = it }
        val pairId = id!!
        while (true) {
            try {
                api.pairApprove(token, pairId, s)
                return
            } catch (e: ApiError) {
                if (e.status != 0) throw PairingFailed(e.code)
                delay(pollMs)
            }
        }
    }

    fun cancel() = machine.cancel()

    private fun failIfAborted() {
        (machine.state as? ClaimerPairing.State.Aborted)?.let { throw PairingFailed(it.reason) }
    }

    private suspend fun claimerView(pairId: String): com.onelifestack.android.net.ClaimerPoll {
        while (true) {
            try {
                return api.pairClaimerView(token, pairId)
            } catch (e: ApiError) {
                if (e.status != 0) throw PairingFailed(e.code)
                delay(pollMs)
            }
        }
    }

    private suspend fun sendReveal(pairId: String, pub: ByteArray) {
        while (true) {
            try {
                api.pairReveal(token, pairId, pub)
                return
            } catch (e: ApiError) {
                when {
                    e.status == 409 && e.code == "already_revealed" -> return
                    e.status == 0 -> delay(pollMs)
                    else -> throw PairingFailed(e.code)
                }
            }
        }
    }
}
