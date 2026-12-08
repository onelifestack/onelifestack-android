package com.onelifestack.wellbeing.account

import com.onelifestack.core.net.ApiError
import com.onelifestack.core.net.Bearers
import com.onelifestack.core.net.Http
import com.onelifestack.core.net.ServerClock
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.handover.HandoverOffer
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.EverydayRunner
import com.onelifestack.wellbeing.sync.FakeEverydayServer
import com.onelifestack.wellbeing.sync.FakeWire
import com.onelifestack.wellbeing.sync.HttpEverydayApi
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.ui.Screen
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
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
        signIn.unlinked("A1")
        assertEquals("the account is told", 1, told)
        assertFalse("the main app's cached sign-in doesn't count", signIn.signedIn())
        assertFalse("still, on the next read", signIn.signedIn())
        token = "A2" // signed in again (in the main app)
        assertTrue(signIn.signedIn())
        token = "A1"
        assertTrue("the mark went with the new sign-in", signIn.signedIn())
    }

    @Test fun theAccountSayingSignedOutEndsTheMark() = runTest {
        signIn.unlinked("A1")
        accountIn = false
        assertFalse(signIn.signedIn())
        accountIn = true // signed in again, even with a token that compares equal
        assertTrue(signIn.signedIn())
    }

    @Test fun aSignInFinishedHereEndsTheMark() = runTest {
        signIn.unlinked("A1")
        signIn.signedInHere()
        assertTrue(signIn.signedIn())
    }

    @Test fun anAccountThatCantBeAskedStaysSignedOut() = runTest {
        signIn.unlinked("A1")
        val offline = UnlinkedSignIn(secrets, { true }, { throw java.io.IOException("offline") })
        assertFalse(offline.signedIn())
    }

    /**
     * PR #38 review 3: the refused call's token isn't known (null). The mark is the account's token at that moment, not
     * "any": a sign-out and sign-in again in the main app between two reads here counts as a new sign-in.
     */
    @Test fun noRefusedTokenMarksTheAccountsTokenNowSoASignOutAndInAgainCounts() = runTest {
        signIn.unlinked(null)
        assertFalse("signed out on the same sign-in", signIn.signedIn())
        // signed out and back in, in the main app, with no read here in between
        token = "B1"
        assertTrue(signIn.signedIn())
        assertNull(secrets.getString(UnlinkedSignIn.MARK))
    }

    @Test fun noRefusedTokenAndTheAccountSignedOutLeavesNoMark() = runTest {
        token = null
        signIn.unlinked(null)
        assertNull(secrets.getString(UnlinkedSignIn.MARK))
        val unlinkedAccount = UnlinkedSignIn(secrets, { true }, { throw com.onelifestack.account.DeviceUnlinked() })
        unlinkedAccount.unlinked(null)
        assertNull("the account's own sign-in ended as unlinked: it says signed out", secrets.getString(UnlinkedSignIn.MARK))
    }

    /** The account can't be asked at the unlink: signed out here until the account says signed out (the safe side). */
    @Test fun noRefusedTokenAndNoAnswerStaysSignedOutUntilTheAccountSaysSo() = runTest {
        var offline = true
        val s = UnlinkedSignIn(secrets, { accountIn }, { if (offline) throw java.io.IOException("offline") else token })
        s.unlinked(null)
        offline = false
        token = "B1"
        assertFalse(s.signedIn())
        accountIn = false
        assertFalse(s.signedIn())
        accountIn = true
        assertTrue(s.signedIn())
    }

    @Test fun theMarkHoldsNoToken() = runTest {
        signIn.unlinked("A1")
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

    private fun TestScope.onHome(signIn: UnlinkedSignIn = this@UnlinkedSignInTest.signIn): AppController {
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

    // ---- the token the refused call itself sent (PR #38 review 2) ----

    private fun sha256(t: String) =
        MessageDigest.getInstance("SHA-256").digest(t.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * The round's call is sent with T1; while it is in flight another call is handed T2; then T1's call is answered
     * 401 `device_unlinked`. The mark and the report are about T1 (the call's own token), not the last one handed out.
     * The account here is a main app that ignores the report and still answers T1 to a read.
     */
    @Test fun theMarkAndTheReportAreAboutTheTokenTheRefusedCallSent() = runTest {
        val handOut = ArrayDeque(listOf("T1", "T2"))
        val reported = mutableListOf<String?>()
        val t1 = UnlinkedSignIn(secrets, { true }, { "T1" }, forget = { reported += it })
        val wire = FakeWire().answer(401, """{"status":401,"code":"device_unlinked"}""")
        var other: String? = null
        wire.onRequest = { other = handOut.removeFirst() } // while T1's call is in flight, another call is handed T2
        val http = Http("https://ols.test", wire.client, ServerClock { 0L }, object : Bearers {
            override suspend fun fresh(token: String) = token
            override suspend fun renew(failed: String): String? = null
        })
        val api = HttpEverydayApi(http) { handOut.removeFirst() }
        val r = EverydayRunner({ NoOutbox(db) }, api, { "Pixel" }, { now }, { ZoneId.of("UTC") }, forgetSignIn = t1::unlinked)
        db.setKv(Everyday.DEVICE, "0f8fad5b-d9cb-469f-a165-70867728950e")
        db.setKv(Everyday.SYNC, "on")
        db.setKv(Everyday.CURSOR, "12")

        // on real time: the wire answers on OkHttp's thread, which the test's virtual clock would time out
        val failure = withContext(Dispatchers.Default) { runCatching { r.round() }.exceptionOrNull() }

        assertEquals("unlinked", ApiError.DEVICE_UNLINKED, (failure as? ApiError)?.code ?: failure.toString())
        assertEquals("Bearer T1", wire.seen.single().request.header("Authorization"))
        assertEquals("T2", other)
        assertEquals(listOf<String?>("T1"), reported)
        assertEquals(sha256("T1"), secrets.getString(UnlinkedSignIn.MARK))
        assertFalse("Sign in: the account still answers T1", t1.signedIn())
        val c = onHome(t1)
        assertTrue("the card says Sign in", c.home.handoverSignedOut)
    }

    /**
     * PR #38 review minor: a main-app refresh that hangs must not hold up the erase. The token call here blocks a real
     * thread and never checks for cancellation (as a binder call does), so only a wait that stops by itself helps.
     */
    @Test fun noRefusedTokenAndAnAccountThatBlocksStillMarksAndReturns() = runTest {
        val release = java.util.concurrent.CountDownLatch(1)
        val hung = UnlinkedSignIn(
            secrets, { true },
            token = { release.await(); "late" }, // blocks, ignores cancellation
            waitMs = 300,
            io = Dispatchers.IO,
        )
        try {
            hung.unlinked(null) // would never return without the bounded wait
            assertEquals("falls back to ANY, the safe side", "any", secrets.getString(UnlinkedSignIn.MARK))
            assertFalse("ANY answers without asking the token", hung.signedIn())
        } finally {
            release.countDown()
        }
    }

    /** PR #38 review minor 1: a rotated token that is also dead is refused again and marked again; no stuck state. */
    @Test fun existingBehaviourARotatedDeadTokenIsMarkedAgainWhenItsOwnCallIsRefused() = runTest {
        signIn.unlinked("T1")
        token = "T2" // the main app rotated before it heard of the unlink
        assertTrue("one read can't tell a rotation from a new sign-in", signIn.signedIn())
        signIn.unlinked("T2") // the next call is refused too
        assertFalse(signIn.signedIn())
    }
}
