package com.onelifestack.account

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.os.Process
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowLooper

/** The service the holder app exports, over a test holder. */
class TestAccountService : AccountService() {
    override fun holder(): TokenHolder = current!!

    companion object {
        var current: TokenHolder? = null
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.LEGACY) // the binding's onServiceConnected runs inside bindService, as the test waits
class AccountClientTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val pm get() = shadowOf(app.packageManager)

    private val holderSecrets = MemorySecrets()
    private val holderEndpoint = FakeTokenEndpoint()
    private val holderToken = FakeTokenEndpoint.jwt("user-1", n = 7)
    private val holder = TokenHolder(holderSecrets, { holderEndpoint }, now = { 0L })

    private val ownSecrets = MemorySecrets()
    private val own = TokenHolder(ownSecrets, { FakeTokenEndpoint() }, now = { 0L })

    private val holderPkg = "com.onelifestack.app"
    private val component = ComponentName(holderPkg, TestAccountService::class.java.name)

    @Before fun setUp() {
        holderSecrets.putAll(mapOf(Secrets.ACCESS to holderToken.encodeToByteArray(), Secrets.ACCESS_UNTIL to Long.MAX_VALUE.toString().encodeToByteArray()))
        TestAccountService.current = holder
    }

    @After fun tearDown() {
        TestAccountService.current = null
        ShadowBinder.reset()
    }

    /** The main app installed with the service (this release or later). */
    private fun holderInstalled(): TestAccountService {
        val service = Robolectric.setupService(TestAccountService::class.java)
        val intent = Intent(AccountClient.ACTION).setPackage(holderPkg)
        pm.addResolveInfoForIntent(intent, ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply { packageName = holderPkg; name = component.className; applicationInfo = ApplicationInfo().apply { packageName = holderPkg } }
        })
        shadowOf(app).setComponentNameAndServiceForBindService(component, service.onBind(intent))
        return service
    }

    private fun client() = AccountClient(app, own, holderPackage = holderPkg)

    @Test fun bindsToHolderWhenPresent() = runTest {
        holderInstalled()
        val c = client()
        assertEquals(AccountClient.Source.Holder, c.connect())
        assertEquals(holderToken, c.accessToken())
        assertEquals(AccountState.SignedIn("user-1"), c.state())
        assertTrue("the app's own store is never used", ownSecrets.values.isEmpty())
    }

    @Test fun fallsBackToOwnSignInWhenHolderAbsent() = runTest {
        ownSecrets.putAll(mapOf(Secrets.ACCESS to "own-token".encodeToByteArray()))
        val c = client()
        assertEquals(AccountClient.Source.OwnSignIn, c.connect())
        assertEquals("own-token", c.accessToken())
    }

    @Test fun fallsBackWhenHolderTooOld() = runTest {
        // the main app is there, but from before this release: no service for the IAccount action
        pm.installPackage(PackageInfo().apply { packageName = holderPkg; applicationInfo = ApplicationInfo().apply { packageName = holderPkg } })
        val c = client()
        assertEquals(AccountClient.Source.OwnSignIn, c.connect())
        assertNull("signed out on its own until it signs in", c.accessToken())
    }

    @Test fun callerWithOtherSignatureRefused() {
        val service = holderInstalled()
        val binder = IAccount.Stub.asInterface(service.onBind(Intent(AccountClient.ACTION)))
        val strangerUid = Process.myUid() + 1
        pm.setPackagesForUid(strangerUid, "com.stranger")
        pm.installPackage(PackageInfo().apply {
            packageName = "com.stranger"
            applicationInfo = ApplicationInfo().apply { packageName = "com.stranger"; uid = strangerUid }
            @Suppress("DEPRECATION")
            signatures = arrayOf(Signature("0badc0de"))
        })
        ShadowBinder.setCallingUid(strangerUid)
        for (call in listOf<() -> Unit>({ binder.state() }, { binder.accessToken() }, { binder.signOut() })) {
            try {
                call()
                fail("a caller signed with another key was served")
            } catch (e: SecurityException) {
                // refused by the service itself, even if the permission were missing
            }
        }
        assertEquals("nothing signed out", holderToken, holderSecrets.getString(Secrets.ACCESS))
        // the same app (same key) is served
        ShadowBinder.setCallingUid(Process.myUid())
        assertTrue(binder.state().contains("\"signedIn\":true"))
    }

    @Test fun aSignOutReachesBoundClients() = runTest {
        holderInstalled()
        val c = client()
        c.connect()
        assertEquals(AccountState.SignedIn("user-1"), c.state.value)
        holder.signOut() // from the main app, or the server refused its refresh token
        ShadowLooper.idleMainLooper()
        assertEquals(AccountState.SignedOut, c.state.value)
        assertNull(c.accessToken())
    }

    @Test fun signOutThroughTheHolderSignsEveryAppOut() = runTest {
        holderInstalled()
        val c = client()
        c.connect()
        c.signOut()
        assertNull(holderSecrets.getString(Secrets.ACCESS))
        assertEquals(AccountState.SignedOut, holder.state.value)
    }

    /**
     * Review (phase 1b, 10): a lost Keystore key ([SecretsLost], a checked exception) must not escape on the binder
     * thread, where only runtime exceptions become a reply and anything else takes the main app down.
     */
    @Test fun aLostKeyInTheHolderIsARuntimeErrorForTheCaller() {
        val service = holderInstalled()
        val lost = object : Secrets by holderSecrets {
            override fun get(name: String): ByteArray? = throw SecretsLost()
            override fun getString(name: String): String? = throw SecretsLost()
        }
        TestAccountService.current = TokenHolder(lost, { holderEndpoint }, now = { 0L })
        val binder = IAccount.Stub.asInterface(service.onBind(Intent(AccountClient.ACTION)))
        for (call in listOf<() -> Unit>({ binder.accessToken() }, { binder.signOut() })) {
            try {
                call()
            } catch (e: RuntimeException) {
                // a reply the caller can handle
            }
        }
    }

    /** The holder's refresh was refused because this phone was unlinked elsewhere: the borrowing app hears that, not "signed out". */
    @Test fun anUnlinkedHolderIsDeviceUnlinkedHere() = runTest {
        holderSecrets.putAll(mapOf(Secrets.ACCESS_UNTIL to "0".encodeToByteArray(), Secrets.REFRESH to "r0".encodeToByteArray()))
        holderEndpoint.refreshAnswer = { throw TokenRefused(TokenRefused.DEVICE_UNLINKED) }
        holderInstalled()
        val c = client()
        c.connect()
        for (call in listOf<suspend () -> Unit>({ c.accessToken() }, { c.renew(holderToken) })) {
            try {
                call()
                fail("unlinked was said as signed out")
            } catch (e: DeviceUnlinked) {
                // the app erases on it
            }
        }
        assertNull(holderSecrets.getString(Secrets.ACCESS))
    }

    /**
     * Fix of the unlink device run: the API answered 401 `device_unlinked` to the holder's token, here first. The main
     * app (holder) drops that session at once, so both apps agree the phone is signed out without the main app opened.
     */
    @Test fun anUnlinkedAnswerToTheHoldersTokenSignsTheHolderOut() = runTest {
        holderInstalled()
        val c = client()
        assertEquals(holderToken, c.accessToken())
        c.signOutUnlinked(holderToken)
        assertNull(holderSecrets.getString(Secrets.ACCESS))
        assertEquals(AccountState.SignedOut, holder.state.value)
        assertTrue("the unlinked flag is kept, as after a refused refresh", holder.unlinked())
        assertEquals(AccountState.SignedOut, c.state())
    }

    /** A report that arrives after the person signed in again in the main app leaves the new sign-in alone. */
    @Test fun aLateUnlinkedReportLeavesANewerHolderSignInAlone() = runTest {
        holderInstalled()
        val c = client()
        val refused = c.accessToken()
        val newer = FakeTokenEndpoint.jwt("user-1", n = 8)
        holderSecrets.putAll(mapOf(Secrets.ACCESS to newer.encodeToByteArray()))
        c.signOutUnlinked(refused)
        assertEquals(newer, holderSecrets.getString(Secrets.ACCESS))
        assertEquals(AccountState.SignedIn("user-1"), c.state())
    }

    /** A call that never got a token (the holder's refresh said unlinked) has nothing to report: the holder is left. */
    @Test fun anUnlinkedReportWithoutATokenTellsTheHolderNothing() = runTest {
        holderInstalled()
        val c = client()
        c.accessToken()
        c.signOutUnlinked(null)
        assertEquals(holderToken, holderSecrets.getString(Secrets.ACCESS))
    }

    @Test fun anUnlinkedOwnSignInIsDeviceUnlinked() = runTest {
        val ownEndpoint = FakeTokenEndpoint().apply { refreshAnswer = { throw TokenRefused(TokenRefused.DEVICE_UNLINKED) } }
        val mine = TokenHolder(ownSecrets, { ownEndpoint }, now = { 0L })
        ownSecrets.putAll(mapOf(Secrets.ACCESS to "own-token".encodeToByteArray(), Secrets.ACCESS_UNTIL to "0".encodeToByteArray(), Secrets.REFRESH to "r0".encodeToByteArray()))
        val c = AccountClient(app, mine, holderPackage = holderPkg)
        try {
            c.accessToken()
            fail("unlinked was said as signed out")
        } catch (e: DeviceUnlinked) {
        }
        try {
            c.renew("own-token")
            fail("unlinked was said as signed out")
        } catch (e: DeviceUnlinked) {
        }
    }

    @Test fun aPlainRefusalOfTheOwnSignInIsSignedOut() = runTest {
        val ownEndpoint = FakeTokenEndpoint().apply { refreshAnswer = { throw TokenRefused("invalid_grant") } }
        val mine = TokenHolder(ownSecrets, { ownEndpoint }, now = { 0L })
        ownSecrets.putAll(mapOf(Secrets.ACCESS to "own-token".encodeToByteArray(), Secrets.ACCESS_UNTIL to "0".encodeToByteArray(), Secrets.REFRESH to "r0".encodeToByteArray()))
        val c = AccountClient(app, mine, holderPackage = holderPkg)
        assertNull(c.accessToken())
        assertNull(c.renew("own-token"))
    }

    @Test fun aNetworkFailureInTheHolderIsAnIOExceptionHere() = runTest {
        holderSecrets.putAll(mapOf(Secrets.ACCESS_UNTIL to "0".encodeToByteArray(), Secrets.REFRESH to "r0".encodeToByteArray()))
        holderEndpoint.refreshAnswer = { throw java.io.IOException("offline") }
        holderInstalled()
        val c = client()
        c.connect()
        try {
            c.accessToken()
            fail()
        } catch (e: java.io.IOException) {
            // as the app's own holder says it
        }
        assertEquals("kept signed in", holderToken, holderSecrets.getString(Secrets.ACCESS))
    }
}
