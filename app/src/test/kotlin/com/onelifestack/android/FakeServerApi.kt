package com.onelifestack.android

import com.onelifestack.android.account.ServerCheck
import com.onelifestack.core.contract.B64
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.ClaimerPoll
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.net.PairClaimed
import com.onelifestack.android.net.PairCreated
import com.onelifestack.android.net.PairPoll
import com.onelifestack.android.net.RebindBody
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.net.TokenReply
import com.onelifestack.android.net.User

/**
 * Every call made through [api], whatever the method (a proxy over the whole [ServerApi], suspend functions included),
 * so a test can show that a step made no network call at all.
 */
class CountingApi(private val target: ServerApi) {
    var count = 0
        private set
    val api: ServerApi = java.lang.reflect.Proxy.newProxyInstance(
        ServerApi::class.java.classLoader, arrayOf(ServerApi::class.java),
    ) { _, method, args ->
        if (method.declaringClass != Any::class.java) count++
        try {
            method.invoke(target, *(args ?: emptyArray()))
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw e.targetException
        }
    } as ServerApi
}

/** The docs/API.md server in memory, honest unless a test changes its fields. One account per email. */
class FakeServerApi : ServerApi {
    var now: Long? = 1_764_547_200_000

    class Account(val user: User, val password: String, var check: String? = null)
    class Device(val id: String, val userId: String, val boxPub: String, val signPub: String, var session: String)
    class Pair(
        val id: String, val code: String, val secret: String, val newPub: String, val name: String,
        var claimer: String? = null, var commit: String? = null, var nonce: String? = null,
        var claimerPub: String? = null, var sealed: String? = null, var collected: Boolean = false,
    )

    val accounts = LinkedHashMap<String, Account>()
    val sessions = LinkedHashMap<String, String>() // token -> user id
    val ended = mutableListOf<String>()
    val devices = mutableListOf<Device>()
    val pairs = LinkedHashMap<String, Pair>()
    val calls = mutableListOf<String>()
    val rebinds = mutableListOf<RebindBody>()
    var readyCalls = 0
    var polls = 0
    var putChecks = 0
    var beforeRegister: (() -> Unit)? = null
    private var n = 0

    fun addAccount(email: String, password: String = "pw"): Account =
        Account(User("u${++n}", email), password).also { accounts[email] = it }

    private fun user(token: String): Account {
        val id = sessions[token] ?: throw ApiError(401, "unauthorized", "signed out")
        return accounts.values.first { it.user.id == id }
    }

    override fun serverNowMs() = now

    /**
     * The accounts server's browser sign-in (phase 1b): the account (made first if it is new, as the sign-in page
     * offers) gets a new session, whose token the app's API accepts.
     */
    fun mint(email: String): TokenReply {
        calls += "signIn"
        val a = accounts[email] ?: addAccount(email)
        val t = "tok${++n}"
        sessions[t] = a.user.id
        return TokenReply(t, a.user)
    }

    override suspend fun me(token: String) = user(token).user

    override suspend fun endSession(token: String) {
        sessions.remove(token)
        ended += token
    }

    override suspend fun getCheck(token: String): ServerCheck = user(token).check?.let { ServerCheck.Blob(it) } ?: ServerCheck.None

    override suspend fun putCheck(token: String, check: String): Boolean {
        putChecks++
        val a = user(token)
        if (a.check != null) return false
        a.check = check
        return true
    }

    override suspend fun listDevices(token: String): List<DeviceView> {
        val a = user(token)
        return devices.filter { it.userId == a.user.id }.map { DeviceView(it.id, "d", "android", it.boxPub, it.signPub, it.session == token, true, it.id !in paused) }
    }

    override suspend fun registerDevice(token: String, name: String, boxPub: ByteArray, signPub: ByteArray, rebind: RebindBody?): DeviceView {
        calls += "registerDevice"
        beforeRegister?.invoke()
        val a = user(token)
        if (rebind != null) {
            rebinds += rebind
            val d = devices.find { it.id == rebind.deviceId && it.userId == a.user.id } ?: throw ApiError(404, "not_found", "gone")
            d.session = token
            return DeviceView(d.id, name, "android", d.boxPub, d.signPub, true, true)
        }
        if (devices.any { it.session == token }) throw ApiError(409, "already_registered", "one device per session")
        val d = Device("dev${++n}", a.user.id, B64.encode(boxPub), B64.encode(signPub), token)
        devices += d
        return DeviceView(d.id, name, "android", d.boxPub, d.signPub, true, true)
    }

    /** Devices whose sync is paused (`PATCH /api/devices/{id}` `{sync: false}`). */
    val paused = LinkedHashSet<String>()

    override suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView {
        calls += "setSync:$sync"
        val a = user(token)
        val d = devices.find { it.id == id && it.userId == a.user.id } ?: throw ApiError(404, "not_found", "gone")
        if (sync) paused.remove(id) else paused.add(id)
        return DeviceView(d.id, "d", "android", d.boxPub, d.signPub, d.session == token, true, sync)
    }

    // the relay lives in sync/FakeRelay (the engine's tests); the account flows never call it
    override suspend fun sendBatch(token: String, envelope: com.onelifestack.core.contract.Envelope, to: List<String>?): List<String> =
        throw UnsupportedOperationException("FakeRelay")
    override suspend fun fetchBatches(token: String, after: Long): com.onelifestack.android.sync.RelayPage =
        throw UnsupportedOperationException("FakeRelay")
    override suspend fun ack(token: String, upTo: Long) = throw UnsupportedOperationException("FakeRelay")

    val names = LinkedHashMap<String, String>()

    override suspend fun renameDevice(token: String, id: String, name: String): DeviceView {
        calls += "renameDevice"
        val a = user(token)
        val d = devices.find { it.id == id && it.userId == a.user.id } ?: throw ApiError(404, "not_found", "gone")
        names[id] = name
        return DeviceView(d.id, name, "android", d.boxPub, d.signPub, d.session == token, true)
    }

    // ---- pairing ----

    override suspend fun pairCreate(newPub: ByteArray, name: String, replaces: kotlin.Pair<String, String>?): PairCreated {
        calls += "pairCreate" + (replaces?.let { ":replaces=${it.first}" } ?: "")
        replaces?.let { (id, secret) -> if (pairs[id]?.secret == secret) pairs.remove(id) }
        val p = Pair("p${++n}", "CODE%04d".format(n), "s$n", B64.encode(newPub), name)
        pairs[p.id] = p
        return PairCreated(p.id, p.code, p.secret, null)
    }

    private fun mine(id: String, secret: String) = pairs[id]?.takeIf { it.secret == secret } ?: throw ApiError(404, "not_found", "no")

    override suspend fun pairPoll(id: String, secret: String): PairPoll {
        polls++
        val p = mine(id, secret)
        if (p.collected) throw ApiError(410, "gone", "gone")
        val email = p.claimer?.let { t -> accounts.values.first { it.user.id == sessions[t] }.user.email }
        if (p.sealed != null) {
            p.collected = true
            val t = "tok${++n}"
            sessions[t] = sessions[p.claimer!!]!!
            return PairPoll("done", p.commit, p.nonce, p.claimerPub, p.sealed, t, email)
        }
        val status = when {
            p.claimerPub != null -> "revealed"
            p.nonce != null -> "ready"
            p.commit != null -> "claimed"
            else -> "open"
        }
        return PairPoll(status, p.commit, p.nonce, p.claimerPub, null, null, email)
    }

    override suspend fun pairReady(id: String, secret: String, nonce: ByteArray) {
        readyCalls++
        val p = mine(id, secret)
        if (p.commit == null) throw ApiError(409, "not_claimed", "x")
        if (p.nonce != null) throw ApiError(409, "already_ready", "x")
        p.nonce = B64.encode(nonce)
    }

    /** Sign-ins made through the browser (PKCE): the server refuses them as claimers (403 `pkce_claimer`). */
    val pkceSessions = HashSet<String>()

    override suspend fun pairClaim(token: String, code: String, claimerCommit: String): PairClaimed {
        user(token)
        if (token in pkceSessions) throw ApiError(403, "pkce_claimer", "a browser sign-in can't approve by code")
        val p = pairs.values.find { it.code == code } ?: throw ApiError(404, "not_found", "unknown code")
        if (p.claimer != null) throw ApiError(409, "already_claimed", "x")
        p.claimer = token
        p.commit = claimerCommit
        return PairClaimed(p.id, p.newPub, p.name, "android")
    }

    private fun claimed(token: String, id: String) = pairs[id]?.takeIf { it.claimer == token } ?: throw ApiError(404, "not_found", "no")

    override suspend fun pairClaimerView(token: String, id: String) = claimed(token, id).let { ClaimerPoll(if (it.nonce != null) "ready" else "claimed", it.nonce) }

    override suspend fun pairReveal(token: String, id: String, claimerPub: ByteArray) {
        val p = claimed(token, id)
        if (p.claimerPub != null) throw ApiError(409, "already_revealed", "x")
        p.claimerPub = B64.encode(claimerPub)
    }

    override suspend fun pairApprove(token: String, id: String, sealedRoot: String) {
        claimed(token, id).sealed = sealedRoot
    }
}
