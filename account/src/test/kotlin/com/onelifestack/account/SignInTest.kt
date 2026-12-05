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
        SignIn(s, discovery = { ENDPOINTS }, tokens = h, deviceName = "Asha's Pixel")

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
        val pending = Pending.read(secrets)!!
        assertEquals(pending.state, i.param("state"))
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(pending.verifier.toByteArray()))
        assertEquals(challenge, i.param("code_challenge"))
        assertTrue(pending.verifier.length in 43..128)
    }

    @Test fun completeStoresTokens() = runTest {
        val i = signIn().intent()
        val (state, verifier) = Pending.read(secrets)!!.let { it.state to it.verifier }
        val result = signIn().complete(redirect("code=c1&state=$state"))
        assertEquals(AccountState.SignedIn("user-1"), result)
        assertEquals(listOf("c1", verifier, SignIn.REDIRECT_URI), endpoint.exchanges.single())
        assertNotNull(secrets.getString(Secrets.ACCESS))
        assertEquals("r1", secrets.getString(Secrets.REFRESH))
        assertEquals((now + 900_000).toString(), secrets.getString(Secrets.ACCESS_UNTIL))
        assertNull("the pending request is gone", Pending.read(secrets))
        assertEquals(AccountState.SignedIn("user-1"), holder.state.value)
        assertTrue(i.data.toString().isNotEmpty())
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
        assertNotNull("the real sign-in can still finish", Pending.read(secrets))
    }

    @Test fun survivesRecreate() = runTest {
        signIn().intent()
        val state = Pending.read(secrets)!!.state
        // the process died while the browser was in front: a new holder and sign-in over the same stored secrets
        val h2 = TokenHolder(secrets, { endpoint }, now = { now })
        assertEquals(AccountState.SignedIn("user-1"), signIn(secrets, h2).complete(redirect("code=c9&state=$state")))
        assertEquals("c9", endpoint.exchanges.single()[0])
        assertEquals(AccountState.SignedIn("user-1"), h2.state.value)
    }

    @Test fun errorAccessDeniedStaysSignedOut() = runTest {
        signIn().intent()
        val state = Pending.read(secrets)!!.state
        assertEquals(AccountState.SignedOut, signIn().complete(redirect("error=access_denied&state=$state")))
        assertTrue(endpoint.exchanges.isEmpty())
        assertNull(secrets.getString(Secrets.ACCESS))
        assertNull(Pending.read(secrets))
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
        val state = Pending.read(secrets)!!.state
        endpoint.next = { throw IOException("offline") }
        try {
            signIn().complete(redirect("code=c1&state=$state"))
            fail()
        } catch (e: IOException) {
            // said as a network error by the caller
        }
        assertNotNull(Pending.read(secrets))
        assertFalse(holder.state.value is AccountState.SignedIn)
    }

    @Test fun aRefusedCodeEndsTheRequest() = runTest {
        signIn().intent()
        val state = Pending.read(secrets)!!.state
        endpoint.next = { throw TokenRefused("invalid_grant") }
        try {
            signIn().complete(redirect("code=c1&state=$state"))
            fail()
        } catch (e: SignInFailed) {
            assertEquals("invalid_grant", e.code)
        }
        assertNull(Pending.read(secrets))
    }
}
