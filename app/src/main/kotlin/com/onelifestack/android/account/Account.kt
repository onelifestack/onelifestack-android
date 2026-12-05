package com.onelifestack.android.account

import com.onelifestack.core.contract.B64
import com.onelifestack.core.contract.BadCode
import com.onelifestack.core.contract.RecoveryCode
import com.onelifestack.core.contract.RecoveryFile
import com.onelifestack.core.contract.CannotOpen
import com.onelifestack.core.contract.DataKey
import com.onelifestack.core.contract.Ed25519Sig
import com.onelifestack.core.contract.Sealed

/**
 * What `GET /api/account/vault-check` said. Only a definite "there is none" is [None]; a failed request must not be
 * mapped here at all, or a wrong code would be accepted.
 */
sealed interface ServerCheck {
    data object None : ServerCheck
    data class Blob(val base64: String) : ServerCheck
}

/** The account check (contract/README.md "Account check"): `ols-account-ok` sealed under the data key. */
object AccountCheck {
    private const val TEXT = "ols-account-ok"
    private const val AAD = "account-check"

    /** The blob the first device with an open vault PUTs when the server has none. */
    fun seal(root: ByteArray): String =
        B64.encode(Sealed.seal(DataKey.derive(root).key, TEXT.encodeToByteArray(), AAD))

    /**
     * Whether [check] opens under the root's data key to exactly `ols-account-ok`. Never throws on server garbage.
     * Whether a typed code may be kept at all is [CodeRule]'s call, not this one's.
     */
    fun opens(root: ByteArray, check: ServerCheck.Blob): Boolean =
        try {
            Sealed.open(DataKey.derive(root).key, B64.decode(check.base64), AAD).contentEquals(TEXT.encodeToByteArray())
        } catch (e: CannotOpen) {
            false
        } catch (e: IllegalArgumentException) { // not base64
            false
        }
}

/**
 * A typed or uploaded recovery code (owner's ruling R-P3-6 as tightened in phase 2c, matching the web's
 * `rootTrust.ts`: "refused outright while the account has no check"). A typed code is kept only when it opens the
 * account check; it never writes it. Only trusted roots write the check: a new account's fresh code (once confirmed),
 * or a root received by pairing. An empty account gets a fresh code instead ([AccountFlows.freshForEmptyAccount]).
 */
object CodeRule {
    sealed interface Decision {
        /** The check opened under this code: keep the root; the check is already there. */
        data object Verified : Decision

        /** `bad_code`: the check does not open; `no_account_check`: no check (empty account or not), nothing to verify. */
        data class Refused(val code: String) : Decision
    }

    /** Devices don't matter any more (ruling 2): with no check, a typed code is refused whatever the account holds. */
    fun decide(root: ByteArray, check: ServerCheck): Decision = when (check) {
        is ServerCheck.Blob -> if (AccountCheck.opens(root, check)) Decision.Verified else Decision.Refused(BAD_CODE)
        ServerCheck.None -> Decision.Refused(NO_ACCOUNT_CHECK)
    }

    /** contract/README.md "Recovery code" and "Account check": not a code, or not this account's. */
    const val BAD_CODE = "bad_code"
    const val NO_ACCOUNT_CHECK = "no_account_check"

    /** The spec's copy for [BAD_CODE], whatever made the code wrong. */
    const val BAD_CODE_TEXT = "That code doesn't look right; check it and try again."
    const val NO_CHECK_TEXT = "Your code can't be checked yet. Open OneLifeStack on one of your other devices once, then try again."
}

/**
 * The confirm step after a new account's recovery code is shown: the person types the code's last group (or picks the
 * recovery file they saved), so the code was really kept before the account is claimed with it.
 */
object CodeConfirm {
    /** The typed last group, read like a code (any case, spaces and hyphens ignored, O for 0, I or L for 1). */
    fun lastGroupMatches(code: String, typed: String): Boolean =
        RecoveryCode.normalise(typed) == RecoveryCode.lastGroup(code)

    /** The picked file holds this very code (the same root), not an older one. */
    fun fileMatches(code: String, file: ByteArray): Boolean = try {
        RecoveryCode.codeToRoot(RecoveryFile.codeFrom(file)).contentEquals(RecoveryCode.codeToRoot(code))
    } catch (e: BadCode) {
        false
    }
}
