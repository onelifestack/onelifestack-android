package com.onelifestack.wellbeing.account

import com.onelifestack.core.net.ApiError
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.handover.HandoverOffer
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.EverydayRunner
import com.onelifestack.wellbeing.sync.FakeEverydayServer
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.ui.Screen
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/**
 * Unlink device run, FAIL: after an unlink this app erased, but Home's card still offered "Turn sync on" (the main
 * app's sign-in still said signed in, as it learns of the unlink only when opened), and tapping it said "check your
 * connection". Now this app keeps its own signed-out mark ([UnlinkedSignIn]) and the card offers Sign in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnlinkedSignInTest {
    private val secrets = MemorySecrets()

    /** The main app as an older build would answer: still signed in with its cached token, and nothing dropped. */
    private var accountIn = true
    private var token: String? = "A1"
    private var told = 0
    private val signIn = UnlinkedSignIn(
        secrets,
        accountSignedIn = { accountIn },
        token = { token },
        refused = { "A1" },
        forget = { told++ },
    )

    private val now = 1_765_000_000_000L
    private val server = FakeEverydayServer { now }
    private val db = MemoryLocalStore()
    private val runner = EverydayRunner(
        { NoOutbox(db) }, server.client("s1"), { "Pixel" }, { now }, { ZoneId.of("UTC") },
        forgetSignIn = signIn::unlinked, // as ScreenTimeService wires it
    )

    private fun unlinkedEverywhere() {
        server.refuse = { ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") }
    }

    @Test fun signedInUntilAnUnlinkThenSignedOutWhileTheAccountHandsOutTheSameToken() = runTest {
        assertTrue(signIn.signedIn())
        signIn.unlinked()
        assertEquals("the account is told", 1, told)
        assertFalse("the main app's cached sign-in doesn't count", signIn.signedIn())
        assertFalse("still, on the next read", signIn.signedIn())
        token = "A2" // signed in again (in the main app)
        assertTrue(signIn.signedIn())
        token = "A1"
        assertTrue("the mark went with the new sign-in", signIn.signedIn())
    }

    @Test fun theAccountSayingSignedOutEndsTheMark() = runTest {
        signIn.unlinked()
        accountIn = false
        assertFalse(signIn.signedIn())
        accountIn = true // signed in again, even with a token that compares equal
        assertTrue(signIn.signedIn())
    }

    @Test fun aSignInFinishedHereEndsTheMark() = runTest {
        signIn.unlinked()
        signIn.signedInHere()
        assertTrue(signIn.signedIn())
    }

    @Test fun anAccountThatCantBeAskedStaysSignedOut() = runTest {
        signIn.unlinked()
        val offline = UnlinkedSignIn(secrets, { true }, { throw java.io.IOException("offline") }, { null })
        assertFalse(offline.signedIn())
    }

    @Test fun theMarkHoldsNoToken() = runTest {
        signIn.unlinked()
        assertFalse(secrets.values.values.any { it.decodeToString().contains("A1") })
    }

    // ---- Home's card over the real runner ----

    private class Phone(val signIn: UnlinkedSignIn, val db: MemoryLocalStore) : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
        override suspend fun handoverOffer(): HandoverOffer? =
            if (Everyday.syncChoice(db)) null else HandoverOffer.SyncGap // imported, the main app synced, off here
        override suspend fun signedIn() = signIn.signedIn() // as ScreenTimeService.accountView
    }

    private fun TestScope.onHome(): AppController {
        val c = AppController(
            scope = this,
            dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(MemorySecrets(), 34, MemoryReminders()),
            screenTime = Phone(signIn, db),
            turnOnSync = runner::turnOn,
        )
        c.start()
        advanceUntilIdle()
        while (c.screen.value is Screen.Onboard) {
            c.skipStep()
            advanceUntilIdle()
        }
        return c
    }

    private val AppController.home get() = screen.value as Screen.Home

    @Test fun afterAnUnlinkEraseTheCardOffersSignInThoughTheAccountStillSaysSignedIn() = runTest {
        db.setKv(Everyday.DEVICE, "0f8fad5b-d9cb-469f-a165-70867728950e")
        db.setKv(Everyday.SYNC, "on")
        db.setKv(Everyday.CURSOR, "12")
        unlinkedEverywhere()
        runCatching { runner.round() } // the job's round: erased, sync off
        assertFalse(Everyday.syncChoice(db))
        assertTrue("the main app's state is unchanged", accountIn)

        val c = onHome()
        assertEquals(HandoverOffer.SyncGap, c.home.handover)
        assertTrue("Sign in, not Turn sync on", c.home.handoverSignedOut)
    }

    @Test fun aTurnOnFromTheCardAnsweredUnlinkedSaysSignInNotCheckYourConnection() = runTest {
        val c = onHome()
        assertFalse("signed in as far as anyone knows", c.home.handoverSignedOut)
        unlinkedEverywhere()
        c.handoverTurnOnSync()
        advanceUntilIdle()
        assertNotEquals(AppController.SYNC_FAILED, c.home.handoverNote)
        assertNull("the card's own Sign in copy says it", c.home.handoverNote)
        assertTrue(c.home.handoverSignedOut)
        assertFalse(Everyday.syncChoice(db))
    }
}
