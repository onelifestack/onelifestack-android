package com.onelifestack.wellbeing.account

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.content.pm.Signature
import com.onelifestack.account.AccountClient
import com.onelifestack.account.AccountState
import com.onelifestack.account.Secrets
import com.onelifestack.account.TokenEndpoint
import com.onelifestack.account.TokenHolder
import com.onelifestack.core.net.ApiError
import com.onelifestack.core.net.Bearers
import com.onelifestack.core.net.Http
import com.onelifestack.core.net.ServerClock
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.EverydayRunner
import com.onelifestack.wellbeing.sync.FakeWire
import com.onelifestack.wellbeing.sync.HttpEverydayApi
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * fix/account-client-binding: the main app is installed (same key) but doesn't answer the bind (a slow cold start, an
 * OEM auto-start block). Wired as ScreenTimeService wires it, My Digital Well Being must not flip into its own browser
 * sign-in: that would hold a second sign-in (maybe another account, or a stale token from before the main app was
 * installed) next to the main app's, sync with it, and on a 404 for a device "not on the account" erase this phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HolderMissTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val pm get() = shadowOf(app.packageManager)
    private val key = Signature("cafe")
    private val component = ComponentName(AccountClient.HOLDER_PACKAGE, "com.onelifestack.app.Account")

    private val now = Instant.parse("2026-12-08T10:00:00Z").toEpochMilli()
    private val secrets = MemorySecrets()
    private val endpoint = object : TokenEndpoint {
        override suspend fun exchange(code: String, verifier: String, redirectUri: String) = error("not used")
        override suspend fun refresh(refreshToken: String) = error("not used")
    }
    private val ownTokens = TokenHolder(secrets, { endpoint }, now = { now })
    private var clock = 0L
    private val account by lazy { AccountClient(app, ownTokens, now = { clock }) }

    private val wire = FakeWire()
    private val api by lazy {
        HttpEverydayApi(
            Http("https://ols.test", wire.client, ServerClock { 0L }, object : Bearers {
                override suspend fun fresh(token: String) = token
                override suspend fun renew(failed: String) = account.renew(failed)
            }),
        ) { account.accessToken() }
    }
    private val unlinkedSignIn by lazy {
        UnlinkedSignIn(secrets, accountSignedIn = { account.state() is AccountState.SignedIn }, token = account::accessToken, forget = account::signOutUnlinked)
    }
    private val db = MemoryLocalStore()
    private val store = NoOutbox(db)
    private val runner by lazy { EverydayRunner({ store }, api, { "Pixel" }, { now }, { ZoneId.of("UTC") }, forgetSignIn = unlinkedSignIn::unlinked) }
    private val device = "0f8fad5b-d9cb-469f-a165-70867728950e"

    @Before fun setUp() {
        @Suppress("DEPRECATION")
        pm.getInternalMutablePackageInfo(app.packageName).signatures = arrayOf(key)
        pm.installPackage(PackageInfo().apply {
            packageName = AccountClient.HOLDER_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = AccountClient.HOLDER_PACKAGE }
            @Suppress("DEPRECATION")
            signatures = arrayOf(key)
        })
        pm.addResolveInfoForIntent(Intent(AccountClient.ACTION).setPackage(AccountClient.HOLDER_PACKAGE), ResolveInfo().apply {
            serviceInfo = ServiceInfo().apply {
                packageName = AccountClient.HOLDER_PACKAGE
                name = component.className
                applicationInfo = ApplicationInfo().apply { packageName = AccountClient.HOLDER_PACKAGE }
            }
        })
        shadowOf(app).declareComponentUnbindable(component) // the bind is refused, every time
        // a stale sign-in of this app's own, from before the main app was installed
        secrets.putAll(
            mapOf(
                Secrets.ACCESS to "stale-own".encodeToByteArray(),
                Secrets.REFRESH to "R0".encodeToByteArray(),
                Secrets.ACCESS_UNTIL to (now + 600_000).toString().encodeToByteArray(),
            ),
        )
        db.setKv(Everyday.DEVICE, device)
        db.setKv(Everyday.SYNC, "on")
        db.setKv(Everyday.CURSOR, "12")
        store.tx { Own.hour(store, device, "com.a", now - 3_600_000, 600, now) }
    }

    @Test fun aMissedBindIsOfflineNotOwnSignIn() = runTest {
        // Settings' Sign in (startSignIn) opens the main app when this is Holder: never this app's browser sign-in
        assertEquals(AccountClient.Source.Holder, account.connect())
        clock += 60_000 // retried: still refused
        assertEquals(AccountClient.Source.Holder, account.connect())

        // a sync round: as offline (status 0), the stale own token never sent, nothing erased
        try {
            runner.round()
            fail("the round went through")
        } catch (e: ApiError) {
            assertEquals(0, e.status)
        }
        assertTrue("no call made", wire.seen.isEmpty())
        assertEquals(device, db.kv(Everyday.DEVICE))
        assertTrue(Everyday.syncChoice(db))
        assertTrue(db.hours.isNotEmpty())
    }

    @Test fun aMissedBindKeepsTheUnlinkedMark() = runTest {
        // a 401 device_unlinked: marked here first; the main app can't be told now (it hears it on its next call)
        try {
            unlinkedSignIn.unlinked("A1")
            fail("the main app was told without being reached")
        } catch (e: IOException) {
            assertEquals(AccountClient.UNREACHABLE, e.message)
        }
        assertNotNull(secrets.getString(UnlinkedSignIn.MARK))
        try {
            unlinkedSignIn.signedIn()
            fail("the account answered without the main app")
        } catch (e: IOException) {
            // ScreenTimeService.accountView: not known (null), holder; Settings shows neither Sign in nor signed out
        }
        assertNotNull("not cleared by a read that never reached the main app", secrets.getString(UnlinkedSignIn.MARK))
        assertEquals("the stale own sign-in untouched", "stale-own", secrets.getString(Secrets.ACCESS))
    }
}
