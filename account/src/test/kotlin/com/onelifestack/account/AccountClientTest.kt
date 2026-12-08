package com.onelifestack.account

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import android.content.Context
import android.content.ContextWrapper
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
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

    private val sa get() = shadowOf(app)
    private val ourKey = Signature("cafe")

    /** Monotonic time as the client's backoff reads it. */
    private var clock = 1_000_000L

    @Before fun setUp() {
        @Suppress("DEPRECATION")
        pm.getInternalMutablePackageInfo(app.packageName).signatures = arrayOf(ourKey)
        // callbacks inline on the binding thread (the client binds off the main thread); unbinding is quiet, as on Android
        sa.setBindServiceCallsOnServiceConnectedDirectly(true)
        sa.setUnbindServiceCallsOnServiceDisconnected(false)
        holderSecrets.putAll(mapOf(Secrets.ACCESS to holderToken.encodeToByteArray(), Secrets.ACCESS_UNTIL to Long.MAX_VALUE.toString().encodeToByteArray()))
        TestAccountService.current = holder
    }

    @After fun tearDown() {
        TestAccountService.current = null
        ShadowBinder.reset()
    }

    /** The main app installed with the service (this release or later), signed with [key]; its service answers [binder]. */
    private fun holderInstalled(key: Signature = ourKey, binder: ((TestAccountService) -> IBinder?)? = null): TestAccountService {
        val service = Robolectric.setupService(TestAccountService::class.java)
        val intent = Intent(AccountClient.ACTION).setPackage(holderPkg)
        pm.installPackage(PackageInfo().apply {
            packageName = holderPkg
            applicationInfo = ApplicationInfo().apply { packageName = holderPkg }
            @Suppress("DEPRECATION")
            signatures = arrayOf(key)
        })
        pm.addResolveInfoForIntent(intent, ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply { packageName = holderPkg; name = component.className; applicationInfo = ApplicationInfo().apply { packageName = holderPkg } }
        })
        sa.setComponentNameAndServiceForBindService(component, if (binder != null) binder(service) else service.onBind(intent))
        return service
    }

    private fun client(timeoutMs: Long = 3_000, context: Context = app) =
        AccountClient(context, own, holderPackage = holderPkg, connectTimeoutMs = timeoutMs, now = { clock })

    /** Every binding the client asked for (still bound or let go since). */
    private fun binds() = (sa.boundServiceConnections + sa.unboundServiceConnections).toSet().size

    private suspend fun assertUnreachable(call: suspend () -> Unit) {
        try {
            call()
            fail("answered without the main app")
        } catch (e: IOException) {
            assertEquals(AccountClient.UNREACHABLE, e.message)
        }
    }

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

    // ---- the binding (fix/account-client-binding) ----

    /** A slow cold start of the main app: no answer within the timeout is not "own sign-in", and isn't remembered. */
    @Test fun aTimeoutThenSuccess() = runTest {
        ownSecrets.putAll(mapOf(Secrets.ACCESS to "own-token".encodeToByteArray()))
        holderInstalled()
        sa.setBindServiceCallsOnServiceConnectedDirectly(false)
        ShadowLooper.pauseMainLooper() // onServiceConnected never comes
        val c = client(timeoutMs = 100)
        assertEquals("the main app is there: never own sign-in", AccountClient.Source.Holder, c.connect())
        assertUnreachable { c.accessToken() }
        assertTrue("the timed-out binding was let go", sa.boundServiceConnections.isEmpty())
        ShadowLooper.unPauseMainLooper() // the late callback of the let-go binding is ignored
        sa.setBindServiceCallsOnServiceConnectedDirectly(true)
        clock += AccountClient.RETRY_FIRST_MS
        assertEquals(holderToken, c.accessToken())
        assertEquals(AccountClient.Source.Holder, c.connect())
        assertEquals(AccountState.SignedIn("user-1"), c.state())
        assertEquals("one binding held", 1, sa.boundServiceConnections.size)
    }

    /** The main app's service bound with no binder (Robolectric gives onServiceConnected(null); Android onNullBinding). */
    @Test fun aNullBindingThenSuccess() = runTest {
        val service = holderInstalled(binder = { null })
        val c = client()
        assertEquals(AccountClient.Source.Holder, c.connect())
        assertUnreachable { c.state() }
        assertTrue(sa.boundServiceConnections.isEmpty())
        sa.setComponentNameAndServiceForBindService(component, service.onBind(Intent(AccountClient.ACTION)))
        clock += AccountClient.RETRY_FIRST_MS
        assertEquals(AccountState.SignedIn("user-1"), c.state())
    }

    /** An OEM auto-start block: bindService says no. Never own sign-in, and retried only after a growing wait. */
    @Test fun aRefusedBindBacksOff() = runTest {
        ownSecrets.putAll(mapOf(Secrets.ACCESS to "own-token".encodeToByteArray()))
        holderInstalled()
        sa.declareComponentUnbindable(component)
        val c = client()
        assertEquals(AccountClient.Source.Holder, c.connect())
        assertEquals(1, binds())
        assertTrue("a refused binding is let go too", sa.boundServiceConnections.isEmpty())
        assertUnreachable { c.accessToken() }
        assertUnreachable { c.renew("own-token") }
        assertUnreachable { c.state() }
        assertUnreachable { c.signOut() }
        assertEquals("not hammered while backing off", 1, binds())
        assertEquals("the own sign-in is untouched", "own-token", ownSecrets.getString(Secrets.ACCESS))
        clock += AccountClient.RETRY_FIRST_MS - 1
        c.connect()
        assertEquals(1, binds())
        clock += 1
        c.connect()
        assertEquals("retried after 2 s", 2, binds())
        clock += 2 * AccountClient.RETRY_FIRST_MS - 1
        c.connect()
        assertEquals("then waits twice as long", 2, binds())
        clock += 1
        assertEquals(AccountClient.Source.Holder, c.connect())
        assertEquals(3, binds())
        assertTrue(sa.boundServiceConnections.isEmpty())
    }

    @Test fun aCancelledBindUnbinds() = runTest {
        holderInstalled()
        sa.setBindServiceCallsOnServiceConnectedDirectly(false)
        ShadowLooper.pauseMainLooper()
        val c = client(timeoutMs = 30_000)
        val job = launch(Dispatchers.Default) { c.connect() }
        val until = System.currentTimeMillis() + 5_000
        while (sa.boundServiceConnections.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(5)
        val pending = sa.boundServiceConnections.single()
        job.cancelAndJoin()
        assertTrue("the cancelled binding was let go", sa.boundServiceConnections.isEmpty())
        assertTrue(pending in sa.unboundServiceConnections)
        ShadowLooper.unPauseMainLooper()
        sa.setBindServiceCallsOnServiceConnectedDirectly(true)
        // a cancelled caller isn't the main app's miss: binds again at once
        assertEquals(holderToken, c.accessToken())
    }

    @Test fun aDisconnectUnbindsTheOldConnection() = runTest {
        holderInstalled()
        val c = client()
        c.connect()
        val first = sa.boundServiceConnections.single()
        first.onServiceDisconnected(component) // the main app's process died
        assertTrue("the old binding is let go", first in sa.unboundServiceConnections)
        assertTrue(sa.boundServiceConnections.isEmpty())
        assertEquals("the next call binds again, at once", holderToken, c.accessToken())
        val second = sa.boundServiceConnections.single()
        assertNotSame(first, second)
        second.onBindingDied(component)
        assertTrue(second in sa.unboundServiceConnections)
        assertTrue(sa.boundServiceConnections.isEmpty())
        assertEquals(AccountState.SignedIn("user-1"), c.state())
        assertEquals(1, sa.boundServiceConnections.size)
    }

    @Test fun closeLetsGoOfTheMainApp() = runTest {
        holderInstalled()
        val c = client()
        c.close() // nothing bound yet: nothing to do
        c.connect()
        val bound = sa.boundServiceConnections.single()
        c.close()
        assertTrue(sa.boundServiceConnections.isEmpty())
        assertTrue(bound in sa.unboundServiceConnections)
        c.close() // twice is fine
        assertEquals("the next call binds again", holderToken, c.accessToken())
        assertEquals(1, sa.boundServiceConnections.size)
    }

    /** Issue #44: a com.onelifestack.app signed with another key is no main app (and that is remembered). */
    @Test fun aHolderWithAnotherKeyIsNoMainApp() = runTest {
        ownSecrets.putAll(mapOf(Secrets.ACCESS to "own-token".encodeToByteArray()))
        holderInstalled(key = Signature("0badc0de"))
        val c = client()
        assertEquals(AccountClient.Source.OwnSignIn, c.connect())
        assertEquals("own-token", c.accessToken())
        clock += 3_600_000
        assertEquals(AccountClient.Source.OwnSignIn, c.connect())
        assertEquals("never bound", 0, binds())
    }

    /** The holder's calls are synchronous binder calls: none on the caller's (main) thread. */
    @Test fun noBinderCallOnTheMainThread() = runTest {
        val fake = ThreadCheckingAccount()
        holderInstalled(binder = { fake })
        val c = client()
        assertEquals(Looper.getMainLooper().thread, Thread.currentThread()) // the test runs on the main thread
        c.connect()
        c.accessToken()
        fake.token = null
        c.accessToken() // null: the state is read again
        c.renew("t")
        c.state()
        c.signOutUnlinked("t")
        c.signOut()
        assertEquals(setOf("listen", "state", "accessToken", "unlinked", "signOut"), fake.calls.toSet())
        assertEquals("binder calls on the main thread", emptyList<String>(), fake.onMain)
    }

    /**
     * My Routines review: a long-lived client (a foreground service) must not pin the main app's process at its own
     * priority. Robolectric drops the flags, so a context in front of the app records them.
     */
    @Test fun bindsWithoutLendingPriority() = runTest {
        holderInstalled()
        val flags = mutableListOf<Int>()
        val recording = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun bindService(service: Intent, conn: ServiceConnection, f: Int): Boolean {
                flags += f
                return super.bindService(service, conn, f)
            }
        }
        val c = client(context = recording)
        c.connect()
        val f = flags.single()
        assertTrue("created on demand", f and Context.BIND_AUTO_CREATE != 0)
        assertTrue("priority waived", f and Context.BIND_WAIVE_PRIORITY != 0)
        assertTrue("not raised to foreground", f and Context.BIND_NOT_FOREGROUND != 0)
        assertFalse(f and Context.BIND_IMPORTANT != 0)
        // and a sign-out in the main app still reaches the bound client (the listener works under these flags)
        holder.signOut()
        ShadowLooper.idleMainLooper()
        assertEquals(AccountState.SignedOut, c.state.value)
    }
}

/** A holder whose calls note the thread they arrive on (a local Stub: asInterface calls it directly). */
class ThreadCheckingAccount : IAccount.Stub() {
    val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
    val onMain = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile var token: String? = "t1"

    private fun note(name: String) {
        calls += name
        if (Thread.currentThread() == Looper.getMainLooper().thread) onMain += name
    }

    override fun state(): String {
        note("state")
        return """{"signedIn":true,"userId":"u"}"""
    }

    override fun accessToken(): String? {
        note("accessToken")
        return token
    }

    override fun signOut() = note("signOut")
    override fun listen(listener: IAccountListener?) = note("listen")
    override fun unlinked(token: String?) = note("unlinked")
}
