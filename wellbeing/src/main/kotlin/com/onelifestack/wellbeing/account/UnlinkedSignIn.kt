package com.onelifestack.wellbeing.account

import com.onelifestack.account.DeviceUnlinked
import com.onelifestack.account.Secrets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.security.MessageDigest

/**
 * Whether this app counts as signed in, after a 401 `device_unlinked` (fix of the unlink device run). The phone's
 * sign-in may be the main app's, which learns of the unlink only on its own next call: until then its state still says
 * signed in, and Home's card offered "Turn sync on", which the server refused again.
 *
 * So an unlinked answer ([unlinked]) keeps its own mark here: a hash of the access token the server refused (kept in
 * this app's [secrets], never the token). While the mark is there this app is signed out, whatever the account's state
 * says. It goes when the account itself says signed out (from then on its state is the truth again), when the account
 * hands out another token (the person signed in again, in the main app or here), or on a sign-in finished here
 * ([signedInHere]). [unlinked] also tells the account ([forget]): this app's own sign-in ends, and the main app is
 * asked to drop the same session ([com.onelifestack.account.AccountClient.signOutUnlinked]): its tokens go and it
 * asks to sign in again on its next start. The main app erases nothing on that report.
 */
class UnlinkedSignIn(
    private val secrets: Secrets,
    /** The account's own answer: signed in (the main app's sign-in, or this app's). */
    private val accountSignedIn: suspend () -> Boolean,
    /** The account's current access token, null when signed out; may throw (offline, unlinked). */
    private val token: suspend () -> String?,
    /** Ends the sign-in on the account's side (this app's own; the main app is told about the refused token). */
    private val forget: suspend (refused: String?) -> Unit = {},
) {
    /**
     * A 401 `device_unlinked` to a call that sent [refused] (that call's own token, `ApiError.refusedBearer`; null when
     * it never got one): marked signed out here first, then the account is told.
     */
    suspend fun unlinked(refused: String?) {
        val mark = if (refused != null) hash(refused) else markNow()
        runCatching { if (mark == null) secrets.remove(MARK) else secrets.putAll(mapOf(MARK to mark.encodeToByteArray())) }
        forget(refused)
    }

    /**
     * No token known for the refused call: the account's token at this moment stands for that sign-in (PR #38 review
     * 3), so a sign-out and sign-in in the main app before the next read still counts as a new sign-in. Null (no mark)
     * when the account already says signed out: the account itself is the truth then ([DeviceUnlinked] means the same:
     * its sign-in ended as unlinked). If the account can't be asked now (offline, unbound), [ANY]: signed out here until
     * the account says signed out or a sign-in finishes here. That is the safe side (never "signed in" on a dead
     * sign-in), at the cost that a sign-out and sign-in in the main app before the next read goes unnoticed until then.
     */
    private suspend fun markNow(): String? = try {
        // A main-app refresh that hangs must not hold up the erase this runs inside (NonCancellable): ANY then.
        val answer = withTimeoutOrNull(MARK_TIMEOUT_MS) { listOf(token()?.let(::hash)) } // list: null token vs timeout
        if (answer == null) ANY else answer.single()
    } catch (e: CancellationException) {
        throw e
    } catch (e: DeviceUnlinked) {
        null
    } catch (e: Exception) {
        ANY
    }

    /** Signed in for this app: the account says so and no unlinked mark stands (see the class). */
    suspend fun signedIn(): Boolean {
        val inAccount = accountSignedIn()
        val mark = runCatching { secrets.getString(MARK) }.getOrNull() ?: return inAccount
        if (!inAccount) {
            clear()
            return false
        }
        if (mark == ANY) return false // no token to tell a new sign-in by: until the account says signed out
        val now = try {
            token()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) { // offline, or the account's refresh refused as unlinked: still signed out
            return false
        }
        if (now == null) {
            clear()
            return false
        }
        if (hash(now) == mark) return false
        clear() // another token: signed in again since
        return true
    }

    /** This app's own sign-in finished: the mark goes. */
    fun signedInHere() = clear()

    private fun clear() {
        runCatching { secrets.remove(MARK) }
    }

    private fun hash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** Kept in this app's secrets, apart from the account's own names. */
        const val MARK = "wellbeing_unlinked_sign_in"
        private const val ANY = "any"
        private const val MARK_TIMEOUT_MS = 5_000L
    }
}
