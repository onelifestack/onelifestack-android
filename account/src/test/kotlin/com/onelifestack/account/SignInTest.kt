package com.onelifestack.account

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SignInTest {
    private val secrets = MemorySecrets()
    private val endpoint = FakeTokenEndpoint()
    private var now = 1_000_000L
    private val holder = TokenHolder(secrets, { endpoint }, now = { now })

    private fun signIn(s: Secrets = secrets, h: TokenHolder = holder) =
        SignIn(s, discovery = { ENDPOINTS }, tokens = h, deviceName = "Asha's Pixel", now = { now })

    private fun redirect(query: String) = Intent(Intent.ACTION_VIEW, Uri.parse("${SignIn.REDIRECT_URI}?$query"))

    private fun Intent.param(name: String): String = data!!.getQueryParameter(name)!!

    @Test fun theIntentOpensTheAuthorizeEndpointWithPkce() = runTest {
        val i = signIn().intent()
        assertEquals(Intent.ACTION_VIEW, i.action)
        assertTrue(i.data.toString().startsWith(ENDPOINTS.authorization + "?"))
        assertEquals("code", i.param("response_type"))
        assertEquals(SignIn.CLIENT_ID, i.param("client_id"))
        assertEquals("com.onelifestack.app:/oauth2redirect", i.param("redirect_uri"))
        assertEquals("openid profile", i.param("scope"))
        assertEquals("S256", i.param("code_challenge_method"))
        assertEquals("Asha's Pixel", i.param("device_name"))
        // a Custom Tab where the browser has them (the session extra), the browser otherwise
        assertTrue(i.extras!!.containsKey(SignIn.CUSTOM_TABS_SESSION))
        val pending = Pending.read(secrets, now)!!
        assertEquals(pending.state, i.param("state"))
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(pending.verifier.toByteArray()))
        assertEquals(challenge, i.param("code_challenge"))
        assertTrue(pending.verifier.length in 43..128)
    }

    @Test fun completeStoresTokens() = runTest {
        val i = signIn().intent()
        val (state, verifier) = Pending.read(secrets, now)!!.let { it.state to it.verifier }
        val result = signIn().complete(redirect("code=c1&state=$state"))
        assertEquals(AccountState.SignedIn("user-1"), result)
        assertEquals(listOf("c1", verifier, SignIn.REDIRECT_URI), endpoint.exchanges.single())
        assertNotNull(secrets.getString(Secrets.ACCESS))
        assertEquals("r1", secrets.getString(Secrets.REFRESH))
        assertEquals((now + 900_000).toString(), secrets.getString(Secrets.ACCESS_UNTIL))
        assertNull("the pending request is gone", Pending.read(secrets, now))
        assertEquals(AccountState.SignedIn("user-1"), holder.state.value)
        assertTrue(i.data.toString().isNotEmpty())
    }

    @Test fun signInStoresTheEmail() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        endpoint.next = { Tokens(access = FakeTokenEndpoint.jwt("user-1"), refresh = "r1", expiresInSec = 900, email = "asha@example.com") }
        signIn().complete(redirect("code=c1&state=$state"))
        assertEquals("asha@example.com", secrets.getString(Secrets.EMAIL))
    }

    @Test fun signInKeepsAnEarlierEmailWhenThereIsNone() = runTest {
        secrets.putAll(mapOf(Secrets.EMAIL to "old@example.com".encodeToByteArray()))
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        signIn().complete(redirect("code=c1&state=$state"))
        assertEquals("old@example.com", secrets.getString(Secrets.EMAIL))
    }

    @Test fun aFailedEmailWriteDoesNotFailTheSignIn() = runTest {
        val mem = MemorySecrets()
        val failing = object : Secrets by mem {
            override fun putAll(values: Map<String, ByteArray>) {
                if (Secrets.EMAIL in values) throw IllegalStateException("disk full")
                mem.putAll(values)
            }
        }
        val h = TokenHolder(failing, { endpoint }, now = { now })
        signIn(failing, h).intent()
        val state = Pending.read(failing, now)!!.state
        endpoint.next = { Tokens(access = FakeTokenEndpoint.jwt("user-1"), refresh = "r1", expiresInSec = 900, email = "asha@example.com") }
        assertEquals(AccountState.SignedIn("user-1"), signIn(failing, h).complete(redirect("code=c1&state=$state")))
        assertNull(mem.getString(Secrets.EMAIL))
    }

    @Test fun aSecondSignInWithoutAnEmailKeepsTheEarlierOne() = runTest {
        for (email in listOf<String?>("asha@example.com", null)) {
            signIn().intent()
            val state = Pending.read(secrets, now)!!.state
            endpoint.next = { Tokens(access = FakeTokenEndpoint.jwt("user-1"), refresh = "r1", expiresInSec = 900, email = email) }
            signIn().complete(redirect("code=c1&state=$state"))
        }
        assertEquals("asha@example.com", secrets.getString(Secrets.EMAIL))
    }

    @Test fun stateMismatchRefused() = runTest {
        signIn().intent()
        try {
            signIn().complete(redirect("code=c1&state=someone-elses"))
            fail("a redirect with another state was taken")
        } catch (e: SignInFailed) {
            assertEquals(SignInFailed.STATE_MISMATCH, e.code)
        }
        assertTrue("no code was traded", endpoint.exchanges.isEmpty())
        assertNull(secrets.getString(Secrets.ACCESS))
        assertNotNull("the real sign-in can still finish", Pending.read(secrets, now))
    }

    @Test fun survivesRecreate() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        // the process died while the browser was in front: a new holder and sign-in over the same stored secrets
        val h2 = TokenHolder(secrets, { endpoint }, now = { now })
        assertEquals(AccountState.SignedIn("user-1"), signIn(secrets, h2).complete(redirect("code=c9&state=$state")))
        assertEquals("c9", endpoint.exchanges.single()[0])
        assertEquals(AccountState.SignedIn("user-1"), h2.state.value)
    }

    @Test fun errorAccessDeniedStaysSignedOut() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        assertEquals(AccountState.SignedOut, signIn().complete(redirect("error=access_denied&state=$state")))
        assertTrue(endpoint.exchanges.isEmpty())
        assertNull(secrets.getString(Secrets.ACCESS))
        assertNull(Pending.read(secrets, now))
        assertEquals(AccountState.SignedOut, holder.state.value)
    }

    @Test fun aRedirectWithNoSignInUnderWayIsRefused() = runTest {
        try {
            signIn().complete(redirect("code=c1&state=x"))
            fail()
        } catch (e: SignInFailed) {
            assertEquals(SignInFailed.NONE_PENDING, e.code)
        }
    }

    @Test fun aNetworkFailureKeepsTheRequestForAnotherTry() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        endpoint.next = { throw IOException("offline") }
        try {
            signIn().complete(redirect("code=c1&state=$state"))
            fail()
        } catch (e: IOException) {
            // said as a network error by the caller
        }
        assertNotNull(Pending.read(secrets, now))
        assertFalse(holder.state.value is AccountState.SignedIn)
    }

    @Test fun aRefusedCodeEndsTheRequest() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        endpoint.next = { throw TokenRefused("invalid_grant") }
        try {
            signIn().complete(redirect("code=c1&state=$state"))
            fail()
        } catch (e: SignInFailed) {
            assertEquals("invalid_grant", e.code)
        }
        assertNull(Pending.read(secrets, now))
    }

    // ---- PR #10 review 7: a pending request lives 15 minutes ----

    @Test fun aRequestOlderThanFifteenMinutesIsRefusedWithoutTradingTheCode() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        now += 15 * 60_000L + 1
        assertNull(Pending.read(secrets, now))
        assertTrue("the app still hears that one was asked for", signIn().pending())
        try {
            signIn().complete(redirect("code=c1&state=$state"))
            fail("an expired request was finished")
        } catch (e: SignInFailed) {
            assertEquals(SignInFailed.EXPIRED, e.code)
        }
        assertTrue("no code was traded", endpoint.exchanges.isEmpty())
        assertNull(secrets.get(Secrets.PENDING_SIGN_IN))
        assertFalse(signIn().pending())
    }

    @Test fun aRequestJustUnderFifteenMinutesStillFinishes() = runTest {
        signIn().intent()
        val state = Pending.read(secrets, now)!!.state
        now += 15 * 60_000L
        assertEquals(AccountState.SignedIn("user-1"), signIn().complete(redirect("code=c1&state=$state")))
    }

    @Test fun aRequestKeptBeforeTheTimeWasStoredIsExpired() = runTest {
        // written by the first phase 1b build: no time in it
        secrets.putAll(mapOf(Secrets.PENDING_SIGN_IN to """{"state":"s","verifier":"v"}""".encodeToByteArray()))
        assertNull(Pending.read(secrets, now))
        try {
            signIn().complete(redirect("code=c1&state=s"))
            fail()
        } catch (e: SignInFailed) {
            assertEquals(SignInFailed.EXPIRED, e.code)
        }
        assertTrue(endpoint.exchanges.isEmpty())
    }
}
