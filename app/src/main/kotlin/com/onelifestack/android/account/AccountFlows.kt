package com.onelifestack.android.account

import com.onelifestack.core.contract.Rebind
import com.onelifestack.core.contract.B64
import com.onelifestack.core.contract.BadCode
import com.onelifestack.core.contract.RecoveryCode
import com.onelifestack.core.contract.DeviceKeys
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.RebindBody
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.net.TokenReply
import com.onelifestack.android.net.User
import com.onelifestack.account.TokenLock
import java.security.SecureRandom

/** A step the person can act on (a refused code, another account's sign-in, a device that was unlinked). */
class FlowError(val code: String, message: String) : Exception(message) {
    override fun toString() = "FlowError($code)"
}

/** [FlowError] code: another device set the account up while this one was showing its new recovery code. */
const val ACCOUNT_CHANGED = "account_changed"

/** [FlowError] code: a new account's recovery code is not confirmed yet. */
const val CODE_PENDING = "code_pending"

const val CODE_PENDING_TEXT = "Finish confirming your recovery code before adding another device."

/** [FlowError] code: a pairing would replace the account already on this phone. */
const val ACCOUNT_ON_PHONE = "account_on_phone"

/** [FlowError] code: the browser signed in to another account than the one this phone keeps. */
const val OTHER_ACCOUNT = "other_account"

/** What the account check write did (web `writeAccountCheck`). */
enum class CheckResult { WRITTEN, PRESENT, MISMATCH }

/**
 * Sign-up, sign-in and device registration over [ServerApi] and [Secrets]. Pure Kotlin so the JVM tests drive it
 * with fakes. Everything this phone must keep is written before the server is told about it (keys before
 * `POST /api/devices`, the root and token before anything else is called with them).
 */
class AccountFlows(
    private val api: ServerApi,
    private val secrets: Secrets,
    private val deviceName: String,
    private val localNowMs: () -> Long = System::currentTimeMillis,
    private val newRoot: () -> ByteArray = { ByteArray(16).also { SecureRandom().nextBytes(it) } },
    private val newKeys: () -> DeviceKeys = DeviceKeys::generate,
    /** The token holder's refresh lock: every write here to the tokens takes it (PR #10 review 5). */
    private val tokenLock: TokenLock = TokenLock.NONE,
) {
    /** A new account whose recovery code is shown and confirmed before the account is claimed with it. */
    class NewAccount(val token: String, val user: User, val root: ByteArray) {
        /** The recovery code of [root], as shown (7 groups of 4). */
        val code: String get() = RecoveryCode.rootToCode(root)
        override fun toString() = "NewAccount(${user.id})"
    }

    /** Signed in with the password; the recovery code still decides whether this phone may keep a root. */
    class PasswordSignIn(val reply: TokenReply, val otherDevices: Int, val check: ServerCheck) {
        override fun toString() = "PasswordSignIn(${reply.user.id})"
    }

    /**
     * An account with no devices and no check (just created, or a sign-up cut off before its code was kept): a fresh
     * root, stored at once and marked pending until its recovery code is confirmed. Leaving the code screen or losing
     * the process then never leaves an account whose code nobody saw ([pendingAccount] resumes it). The only place a
     * root is made: Back never comes here ([storedAccount] shows the same code again).
     */
    suspend fun startFresh(token: String, user: User): NewAccount {
        val acc = NewAccount(token, user, newRoot())
        keep(acc.root, token, user, mapOf(Secrets.CODE_PENDING to byteArrayOf(1)))
        return acc
    }

    /** The new account whose recovery code is not confirmed yet, if this phone holds one. */
    fun pendingAccount(): NewAccount? = if (codePending()) storedAccount() else null

    /**
     * The account on this phone as a [NewAccount], to show its recovery code again (Back from onboarding's first
     * step): the stored root, never a new one. Null without a full sign-in.
     */
    fun storedAccount(): NewAccount? {
        val a = StoredAccount.load(secrets) ?: return null
        return NewAccount(a.token ?: return null, User(a.userId ?: return null, a.email.orEmpty()), a.root)
    }

    /**
     * After the code was confirmed: claim the account for this root (its check), then register the device and
     * clear the pending mark. If another device set the account up meanwhile, this root is no longer trusted: the
     * phone's copy is wiped and [FlowError] `account_changed` sends the person back to Welcome.
     */
    suspend fun finish(acc: NewAccount): CheckResult {
        val r = try {
            writeCheckAsFirst(acc.token, acc.root)
        } catch (e: FlowError) {
            tokenLock.locked { secrets.clear() }
            quietlyEnd(acc.token)
            throw FlowError(ACCOUNT_CHANGED, "This account was set up on another device meanwhile. Sign in again and use the recovery code from that device.")
        }
        ensureRegistered(acc.token, acc.user.id)
        secrets.remove(Secrets.CODE_PENDING)
        return r
    }

    /**
     * A new account's fresh root may write the check only while the account is still empty: no check, and no keyed
     * device but possibly this phone's own (keyless everyday devices can't hold a root). Both are read now, not from an earlier snapshot. A check another root wrote is
     * `bad_code`; another device without a check is `no_account_check`.
     */
    private suspend fun writeCheckAsFirst(token: String, root: ByteArray): CheckResult {
        val others = api.listDevices(token).count { !it.current && it.keyed }
        return when (val check = api.getCheck(token)) {
            is ServerCheck.Blob -> if (AccountCheck.opens(root, check)) {
                CheckResult.PRESENT
            } else {
                throw FlowError(CodeRule.BAD_CODE, CodeRule.BAD_CODE_TEXT)
            }
            ServerCheck.None -> {
                if (others > 0) throw FlowError(CodeRule.NO_ACCOUNT_CHECK, CodeRule.NO_CHECK_TEXT)
                when (writeCheck(token, root)) {
                    CheckResult.MISMATCH -> throw FlowError(CodeRule.BAD_CODE, CodeRule.BAD_CODE_TEXT)
                    else -> CheckResult.WRITTEN
                }
            }
        }
    }

    /**
     * On every start while signed in: finishes what an interrupted run left (device registration, the account check).
     * Safe for any stored root: each one is trusted (new account, first device, pairing) or opened an existing check.
     */
    suspend fun resume(token: String, userId: String?): CheckResult {
        // a pairing join cut off before `me` answered has the root and token but no user id yet
        val id = userId ?: api.me(token).also { u ->
            secrets.putAll(mapOf(Secrets.USER_ID to u.id.encodeToByteArray(), Secrets.EMAIL to u.email.encodeToByteArray()))
        }.id
        ensureRegistered(token, id)
        return writeCheck(token, StoredAccount.load(secrets)?.root ?: throw FlowError("no_account", "Nothing stored."))
    }

    // ---- Signed in through the browser, then the recovery code -----------------------------------------------------

    /**
     * After the browser sign-in (phase 1b) on a phone with no account: who it is, then the devices and the check,
     * read before this phone registers so it never counts itself. The caller ends the sign-in if this fails.
     */
    suspend fun signedIn(token: String): PasswordSignIn {
        val user = api.me(token)
        // keyless everyday devices can't hold a root, so they never make an account "not empty" (device pass finding 1)
        return PasswordSignIn(TokenReply(token, user), api.listDevices(token).count { it.keyed }, api.getCheck(token))
    }

    /**
     * A typed or uploaded recovery code ([CodeRule]): kept only when it opens the account check, which it never
     * writes. A code that isn't one is refused here, before any call; a refused code throws [FlowError] (`bad_code` or
     * `no_account_check`) and stores nothing; the sign-in stays open for another try ([abandon] ends it).
     */
    suspend fun acceptCode(s: PasswordSignIn, code: String) {
        val root = try {
            RecoveryCode.codeToRoot(code)
        } catch (e: BadCode) {
            throw FlowError(CodeRule.BAD_CODE, CodeRule.BAD_CODE_TEXT)
        }
        when (val d = CodeRule.decide(root, s.check)) {
            is CodeRule.Decision.Refused -> throw FlowError(
                d.code,
                if (d.code == CodeRule.NO_ACCOUNT_CHECK) CodeRule.NO_CHECK_TEXT else CodeRule.BAD_CODE_TEXT,
            )
            CodeRule.Decision.Verified -> {
                keep(root, s.reply.token, s.reply.user)
                ensureRegistered(s.reply.token, s.reply.user.id)
            }
        }
    }

    /** No device that could hold a root (keyed) and no check: nothing a code could be checked against or would lose. */
    fun isEmpty(s: PasswordSignIn) = s.otherDevices == 0 && s.check == ServerCheck.None

    /**
     * An empty account (a sign-up cut off before its code was kept): a fresh code ([startFresh]), the only way in,
     * since a typed code needs a check to open (ruling 2).
     */
    suspend fun freshForEmptyAccount(s: PasswordSignIn): NewAccount? = if (isEmpty(s)) startFresh(s.reply.token, s.reply.user) else null

    /**
     * The sign-in ended (401) but the root and device are kept: the browser signed in again ([token], already stored
     * by the token holder); check it is the same account, then re-bind. Another account: [FlowError] `other_account`
     * (the caller ends that sign-in and drops its tokens).
     */
    suspend fun signedInAgain(token: String) {
        val stored = StoredAccount.load(secrets) ?: throw FlowError("no_account", "Nothing to sign back in to.")
        val user = api.me(token)
        // a pairing join cut off before `me` has no user id yet: the email it was told then still guards
        val other = if (stored.userId != null) {
            stored.userId != user.id
        } else {
            stored.email != null && !stored.email.trim().equals(user.email.trim(), ignoreCase = true)
        }
        if (other) throw FlowError(OTHER_ACCOUNT, "That's a different account from the one on this phone.")
        val t = TokenReply(token, user)
        tokenLock.locked { secrets.putAll(signInKept(t.token) + mapOf(Secrets.USER_ID to t.user.id.encodeToByteArray())) }
        // an unconfirmed code: the confirm step claims the account and registers this phone ([finish]), not a sign-in
        if (!codePending()) ensureRegistered(t.token, t.user.id)
    }

    /** A new account whose recovery code is not confirmed yet is on this phone ([startFresh]). */
    fun codePending(): Boolean = secrets.get(Secrets.CODE_PENDING) != null

    /**
     * The root to send a device being added. Refused while this phone's code is unconfirmed: the account isn't
     * claimed yet, and another device must not join a root whose code nobody has kept.
     */
    fun rootToShare(): ByteArray {
        if (codePending()) throw FlowError(CODE_PENDING, CODE_PENDING_TEXT)
        return StoredAccount.load(secrets)?.root ?: throw FlowError("no_account", "This phone has no account to share.")
    }

    // ---- Joined by pairing ------------------------------------------------------------------------------------------

    /** An account (a root) is already kept on this phone; a new pairing must resume it, never wipe it. */
    fun hasStoredRoot(): Boolean = secrets.get(Secrets.ROOT) != null

    /**
     * The root and token the claimer sent: trusted (it came from a device of the account), so it may write the check.
     * Refused ([FlowError] `account_on_phone`) while another root is stored: that one is resumed instead.
     */
    suspend fun joinedByPairing(root: ByteArray, token: String, email: String, extra: Map<String, ByteArray> = emptyMap()): CheckResult {
        if (hasStoredRoot()) throw FlowError(ACCOUNT_ON_PHONE, "This phone already has an account.")
        // The token is minted once: keep it with the root before any other call can fail. [extra] (how this phone
        // joined, for onboarding) is kept in the same write, so a cut-off join still knows it came by QR.
        tokenLock.locked {
            secrets.clear() // leftovers without a root (an old device id or keys)
            secrets.putAll(extra + mapOf(Secrets.ROOT to root, Secrets.TOKEN to token.encodeToByteArray(), Secrets.EMAIL to email.encodeToByteArray()))
        }
        val user = api.me(token)
        keep(root, token, user.copy(email = user.email.ifEmpty { email }))
        ensureRegistered(token, user.id)
        return writeCheck(token, root)
    }

    // ---- Device registration ----------------------------------------------------------------------------------------

    /**
     * Registers this phone for the sign-in, or moves its existing device to it (re-bind). A device the account no
     * longer lists was unlinked: everything is wiped ([FlowError] `unlinked`) and the app goes back to Welcome.
     */
    suspend fun ensureRegistered(token: String, userId: String): String {
        val deviceId = secrets.getString(Secrets.DEVICE_ID)
        val box = secrets.get(Secrets.BOX_SEED)
        val sign = secrets.get(Secrets.SIGN_SEED)
        val keys = if (box != null && sign != null) DeviceKeys.fromSeeds(box, sign) else null
        if (deviceId != null && keys != null) {
            val mine = api.listDevices(token).find { it.id == deviceId } ?: unlinked()
            if (!mine.current) rebind(token, userId, deviceId, keys)
            return deviceId
        }
        val k = keys ?: newKeys().also {
            secrets.putAll(mapOf(Secrets.BOX_SEED to it.boxPriv, Secrets.SIGN_SEED to it.signPriv))
        }
        val view = try {
            api.registerDevice(token, deviceName, k.boxPub, k.signPub, null)
        } catch (e: ApiError) {
            if (e.status != 409 || e.code != "already_registered") throw e
            // a run cut off after the server registered our keys: adopt that device, but only if the keys are ours
            api.listDevices(token).find { it.current && it.boxPub == B64.encode(k.boxPub) }
                ?: throw FlowError("device_mismatch", "This sign-in already belongs to another device.")
        }
        secrets.putAll(mapOf(Secrets.DEVICE_ID to view.id.encodeToByteArray()))
        return view.id
    }

    private suspend fun rebind(token: String, userId: String, deviceId: String, keys: DeviceKeys) {
        val last = secrets.getString(Secrets.LAST_REBIND_AT)?.toLongOrNull() ?: 0
        val at = maxOf(api.serverNowMs() ?: localNowMs(), last + 1)
        secrets.putAll(mapOf(Secrets.LAST_REBIND_AT to at.toString().encodeToByteArray()))
        try {
            api.registerDevice(token, deviceName, keys.boxPub, keys.signPub, RebindBody(deviceId, at, Rebind.proof(keys.signPriv, userId, deviceId, at)))
        } catch (e: ApiError) {
            if (e.status == 404) unlinked()
            throw e
        }
    }

    private suspend fun unlinked(): Nothing {
        tokenLock.locked { secrets.clear() }
        throw FlowError("unlinked", "This phone was removed from your account. Sign in again to add it back.")
    }

    // ---- Account check ------------------------------------------------------------------------------------------------

    /** Only for a trusted root (first device, pairing, a new account). A code that was merely verified never writes. */
    suspend fun writeCheck(token: String, root: ByteArray): CheckResult {
        var existing = api.getCheck(token)
        if (existing == ServerCheck.None) {
            if (api.putCheck(token, AccountCheck.seal(root))) return CheckResult.WRITTEN
            existing = api.getCheck(token) // another device wrote it first
            if (existing == ServerCheck.None) return CheckResult.PRESENT
        }
        return if (AccountCheck.opens(root, existing as ServerCheck.Blob)) CheckResult.PRESENT else CheckResult.MISMATCH
    }

    /**
     * Stores the account. Anything left from another account (a device id, its keys, a re-bind time) is wiped first,
     * or [ensureRegistered] would look for the old device in the new account and call this phone unlinked. The read of
     * the sign-in it carries over and the write are one step under the token lock, so a refresh can't rotate between.
     */
    private suspend fun keep(root: ByteArray, token: String, user: User, extra: Map<String, ByteArray> = emptyMap()) = tokenLock.locked {
        val previous = secrets.getString(Secrets.USER_ID)
        // the sign-in that brought [token] survives the wipe of the old account; [token] may be older than it
        val signIn = signInKept(token)
        if (previous != null && previous != user.id) secrets.clear()
        secrets.putAll(
            signIn +
            mapOf(
                Secrets.ROOT to root,
                Secrets.USER_ID to user.id.encodeToByteArray(),
                Secrets.EMAIL to user.email.encodeToByteArray(),
            ) + extra,
        )
    }

    /**
     * The token values to write with [token], under the token lock. A browser sign-in (a refresh token is stored) is
     * the token holder's: its access token, refresh token and expiry are kept as they are, since [token] (read when
     * the sign-in finished) may be one the holder has refreshed since. An old device token or a pairing's is [token].
     */
    private fun signInKept(token: String): Map<String, ByteArray> {
        val held = if (secrets.get(Secrets.REFRESH) == null) emptyMap() else {
            listOf(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL).mapNotNull { k -> secrets.get(k)?.let { k to it } }.toMap()
        }
        return if (Secrets.ACCESS in held) held else held + (Secrets.TOKEN to token.encodeToByteArray())
    }

    private suspend fun quietlyEnd(token: String) {
        try {
            api.endSession(token)
        } catch (e: ApiError) {
            // best effort: the token is dropped either way
        }
    }
}
