package com.onelifestack.android.account

import com.onelifestack.core.contract.DeviceKeys

/** What this phone holds for its account. [token] is null after the server ended the sign-in (a 401). */
class StoredAccount(
    val root: ByteArray,
    val token: String?,
    val userId: String?,
    val email: String?,
    val deviceId: String?,
    val keys: DeviceKeys?,
) {
    override fun toString() = "StoredAccount(user=$userId, device=$deviceId)"

    companion object {
        /** Null when there is no root. Throws [SecretsLost]. */
        fun load(secrets: Secrets): StoredAccount? {
            val root = secrets.get(Secrets.ROOT) ?: return null
            val box = secrets.get(Secrets.BOX_SEED)
            val sign = secrets.get(Secrets.SIGN_SEED)
            return StoredAccount(
                root = root,
                token = secrets.getString(Secrets.TOKEN),
                userId = secrets.getString(Secrets.USER_ID),
                email = secrets.getString(Secrets.EMAIL),
                deviceId = secrets.getString(Secrets.DEVICE_ID),
                keys = if (box != null && sign != null) DeviceKeys.fromSeeds(box, sign) else null,
            )
        }
    }
}

object Session {
    sealed interface Start {
        data object Welcome : Start
        class SignedIn(val account: StoredAccount) : Start
        /**
         * The root and device are kept; only the sign-in ended. Sign in with the password, then re-bind. [unlinked]: it
         * ended because this phone was unlinked from the account elsewhere (the reason is only told, never acted on).
         */
        data class SignInAgain(val email: String?, val unlinked: Boolean = false) : Start
        /** The Keystore key was lost: everything stored was wiped. Show "sign in again", then Welcome. */
        data object Lost : Start
    }

    /**
     * This phone was removed from the account elsewhere and hasn't been signed back in since: kept by the app itself,
     * because the token holder's own reason ([Secrets.UNLINKED]) goes with any other sign-in's discard. Cleared by a
     * sign-in back to the account ([cleared]), a start with a token held, or the wipe that follows signing in again.
     * Written only when [removed] runs: another app that clears UNLINKED first (its own sign-in) loses the reason here.
     */
    const val REMOVED = "phone_removed"

    /** Whether this phone is known to be removed; the holder's reason, when set, is kept as [REMOVED] too. */
    fun removed(secrets: Secrets): Boolean {
        val held = secrets.get(Secrets.UNLINKED) != null
        if (held && secrets.get(REMOVED) == null) runCatching { secrets.putAll(mapOf(REMOVED to byteArrayOf(1))) }
        return held || secrets.get(REMOVED) != null
    }

    /** Signed back in to the account with this phone still on it: the phone is no longer removed. */
    fun cleared(secrets: Secrets) = secrets.remove(REMOVED)

    /** Where the app starts. Off the main thread: it reads the Keystore. */
    fun start(secrets: Secrets): Start =
        try {
            val account = StoredAccount.load(secrets)
            when {
                account == null -> Start.Welcome
                // ended because this phone was unlinked elsewhere: said on the screen, nothing erased here (#40 item 12)
                account.token == null -> Start.SignInAgain(account.email, unlinked = removed(secrets))
                // a held token: this phone is on the account now, so a removed mark left behind (a sign-in that
                // didn't get to clear it) goes (PR #43 re-review 3)
                else -> {
                    runCatching { if (secrets.get(REMOVED) != null) cleared(secrets) }
                    Start.SignedIn(account)
                }
            }
        } catch (e: SecretsLost) {
            secrets.clear()
            Start.Lost
        }
}
