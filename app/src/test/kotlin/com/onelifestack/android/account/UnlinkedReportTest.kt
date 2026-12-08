package com.onelifestack.android.account

import com.onelifestack.account.AccountState
import com.onelifestack.account.TokenEndpoint
import com.onelifestack.account.TokenHolder
import com.onelifestack.account.Tokens
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * What the main app does when My Digital Well Being reports a 401 `device_unlinked` for the shared sign-in
 * ([com.onelifestack.account.IAccount.unlinked] → [TokenHolder.signOutUnlinked]) (PR #38 review): its shared sign-in
 * ends (the tokens go, every bound app hears signed out), and on its next start it asks to sign in again. Nothing of
 * its own data is erased by the report: the root, the device and the keys stay.
 */
class UnlinkedReportTest {
    private fun jwt(sub: String, n: Int): String {
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"RS256"}""".toByteArray()) + "." +
            enc.encodeToString("""{"sub":"$sub","n":$n}""".toByteArray()) + ".sig"
    }

    private val token = jwt("u1", 0)
    private val root = ByteArray(16) { 7 }
    private val secrets = MemorySecrets().apply {
        putAll(
            mapOf(
                Secrets.ROOT to root,
                Secrets.TOKEN to token.encodeToByteArray(),
                Secrets.REFRESH to "r1".encodeToByteArray(),
                Secrets.ACCESS_UNTIL to Long.MAX_VALUE.toString().encodeToByteArray(),
                Secrets.USER_ID to "u1".encodeToByteArray(),
                Secrets.EMAIL to "a@example.com".encodeToByteArray(),
                Secrets.DEVICE_ID to "d1".encodeToByteArray(),
                Secrets.BOX_SEED to ByteArray(32) { 1 },
                Secrets.SIGN_SEED to ByteArray(32) { 2 },
            ),
        )
    }

    /** As ScreenTimeService builds the app's holder; no refresh is reached here. */
    private val holder = TokenHolder(secrets, {
        object : TokenEndpoint {
            override suspend fun exchange(code: String, verifier: String, redirectUri: String): Tokens = throw IOException()
            override suspend fun refresh(refreshToken: String): Tokens = throw IOException()
        }
    })

    @Test fun aReportForTheHeldTokenEndsTheSharedSignInAndTheAppAsksToSignInAgain() = runTest {
        holder.load()
        assertTrue(Session.start(secrets) is Session.Start.SignedIn)
        val heard = mutableListOf<AccountState>()
        holder.onChange { heard += it }

        assertTrue(holder.signOutUnlinked(token))

        assertEquals(AccountState.SignedOut, holder.state.value)
        assertEquals("bound apps hear the sign-out", listOf<AccountState>(AccountState.SignedOut), heard)
        assertEquals(Session.Start.SignInAgain("a@example.com", unlinked = true), Session.start(secrets))
        // no erase in the main app on a report: its root, device and keys are all still there
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertEquals("d1", secrets.getString(Secrets.DEVICE_ID))
        assertTrue(secrets.get(Secrets.BOX_SEED) != null && secrets.get(Secrets.SIGN_SEED) != null)
    }

    @Test fun aReportForAnotherTokenLeavesTheMainAppSignedIn() = runTest {
        holder.load()
        assertFalse(holder.signOutUnlinked(jwt("u1", 1)))
        assertTrue(Session.start(secrets) is Session.Start.SignedIn)
        assertTrue(holder.state.value is AccountState.SignedIn)
    }

    /**
     * #40 item 12: after an unlink the app said only "Your sign-in ended…". It now says why: the phone was removed from
     * the account. A sign-in that ended for another reason (a plain 401) says what it said before.
     */
    /**
     * PR #43 re-review 3, Important 2: a held token means this phone is on the account now, so a removed mark left by
     * a sign-in that didn't get to clear it goes at the start; a later plain sign-out is not called a removal.
     */
    @Test fun aHeldTokenClearsAStaleRemovedMark() = runTest {
        holder.load()
        secrets.putAll(mapOf(Session.REMOVED to byteArrayOf(1)))
        assertTrue(Session.start(secrets) is Session.Start.SignedIn)
        secrets.remove(Secrets.TOKEN)
        assertEquals(Session.Start.SignInAgain("a@example.com", unlinked = false), Session.start(secrets))
    }

    @Test fun signInAgainSaysWhenThePhoneWasRemoved() = runTest {
        holder.load()
        assertTrue(holder.signOutUnlinked(token))
        val again = Session.start(secrets) as Session.Start.SignInAgain
        assertEquals(
            "This phone was removed from your account on another device, so your sign-in for a@example.com ended. " +
                "Signing in again starts this phone fresh: what's on it now is cleared, and you'll need your recovery code. " +
                "What you synced comes back once you're in.",
            com.onelifestack.android.ui.signInAgainText(again.email.orEmpty(), again.unlinked),
        )
        assertEquals(
            "Your sign-in for a@example.com ended. Sign in again in your browser.",
            com.onelifestack.android.ui.signInAgainText("a@example.com", unlinked = false),
        )
        secrets.remove(Secrets.TOKEN)
        secrets.remove(com.onelifestack.account.Secrets.UNLINKED)
        // the holder's reason gone (another sign-in's discard): the app's own mark keeps it (PR #43 re-review)
        assertEquals(Session.Start.SignInAgain("a@example.com", unlinked = true), Session.start(secrets))
        Session.cleared(secrets) // signed back in to the account
        assertEquals(Session.Start.SignInAgain("a@example.com", unlinked = false), Session.start(secrets))
    }
}
