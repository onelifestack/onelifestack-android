package com.onelifestack.android.ui

import com.onelifestack.android.FakeBrowser
import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.AccountCheck
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.browserSignIn
import com.onelifestack.core.contract.RecoveryCode
import com.onelifestack.core.contract.RecoveryFile
import com.onelifestack.android.net.PairClaimed
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.pairing.NewDeviceDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen glue on the fake server and virtual time (phase 2c: the review asked for model-level tests). */
class AppControllerTest {
    private val server = FakeServerApi()
    private val secrets = MemorySecrets()
    private val browser = FakeBrowser(server, secrets)
    private val root = ByteArray(16) { (it * 7).toByte() }
    private val code = RecoveryCode.rootToCode(root)

    private fun TestScope.controller(api: ServerApi = server, scope: CoroutineScope = backgroundScope) = AppController(
        api = api,
        secrets = secrets,
        name = "Test phone",
        elapsedMs = { testScheduler.currentTime },
        scope = scope,
        dispatcher = StandardTestDispatcher(testScheduler),
        flows = AccountFlows(api, secrets, "Test phone", { 0 }, { root.copyOf() }),
        browser = browser,
    )

    private fun TestScope.started(api: ServerApi = server, scope: CoroutineScope = backgroundScope) =
        controller(api, scope).also { it.retryStart(); runCurrent() }

    /** This phone signed in as the first device of a@b.c (a fresh code, confirmed). */
    private suspend fun signedInFirstDevice() {
        val t = server.mint("a@b.c").token
        secrets.putAll(mapOf(Secrets.ACCESS to t.encodeToByteArray()))
        val f = AccountFlows(server, secrets, "Test phone", { 0 }, { root.copyOf() })
        f.finish(f.freshForEmptyAccount(f.signedIn(t))!!)
    }

    @Test fun welcomeOffersTheFamilyListAndBackComesBack() = runTest {
        val c = started()
        c.goFamily()
        assertEquals(Screen.Family(Screen.Welcome()), c.screen.value)
        c.back()
        assertEquals(Screen.Welcome(), c.screen.value)
    }

    @Test fun startsOnWelcomeAndANewAccountFromTheBrowserGoesUpToItsRecoveryCode() = runTest {
        val c = started()
        assertEquals(Screen.Welcome(), c.screen.value)
        c.browserSignIn() // the account is made on the sign-in page
        runCurrent()
        val shown = c.screen.value as Screen.ShowRecovery
        assertEquals(code, shown.code)
        assertEquals(7, RecoveryCode.groups(shown.code).size)
        assertTrue(RecoveryCode.groups(shown.code).all { it.length == 4 })
        assertTrue(server.devices.isEmpty())
        // the recovery file: the web's name and layout, with the account's email
        val (name, text) = c.recoveryFile(shown, java.time.LocalDate.of(2026, 12, 2))
        assertEquals("OneLifeStack recovery code ${code.takeLast(4)}.txt", name)
        assertEquals(RecoveryFile.text(code, "a@b.c", java.time.LocalDate.of(2026, 12, 2)), text)
        assertEquals(code, RecoveryFile.codeFrom(text.encodeToByteArray())) // the file round trip
    }

    // ---- the confirm step ----

    private fun TestScope.createdUpToConfirm(c: AppController): Screen.ConfirmRecovery {
        c.browserSignIn()
        runCurrent()
        c.recoveryKept(c.screen.value as Screen.ShowRecovery)
        return c.screen.value as Screen.ConfirmRecovery
    }

    @Test fun typingTheLastGroupConfirmsTheCodeAndClaimsTheAccount() = runTest {
        val c = started()
        val confirm = createdUpToConfirm(c)
        c.confirmTyped(confirm, " ${code.takeLast(4).lowercase()} ")
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        assertEquals(1, server.devices.size)
        assertTrue(AccountCheck.opens(root, com.onelifestack.android.account.ServerCheck.Blob(server.accounts["a@b.c"]!!.check!!)))
    }

    @Test fun aWrongLastGroupIsSaidAndMakesNoCall() = runTest {
        val counting = com.onelifestack.android.CountingApi(server)
        val c = started(counting.api)
        val confirm = createdUpToConfirm(c)
        val before = counting.count
        c.confirmTyped(confirm, code.substring(25, 29)) // the group before the last
        runCurrent()
        val s = c.screen.value as Screen.ConfirmRecovery
        assertEquals("That isn't the last group of your code. Check it and try again.", s.error)
        assertEquals(before, counting.count)
        assertTrue(server.devices.isEmpty())
    }

    @Test fun pickingTheSavedRecoveryFileConfirmsTheCode() = runTest {
        val c = started()
        val confirm = createdUpToConfirm(c)
        val file = RecoveryFile.text(code, "a@b.c", java.time.LocalDate.of(2026, 12, 2)).replace("\n", "\r\n")
        c.confirmFile(confirm) { file.encodeToByteArray() }
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        assertEquals(1, server.devices.size)
    }

    @Test fun anOtherOrBrokenFileDoesNotConfirmAndMakesNoCall() = runTest {
        val counting = com.onelifestack.android.CountingApi(server)
        val c = started(counting.api)
        val confirm = createdUpToConfirm(c)
        val before = counting.count
        val older = RecoveryFile.text(RecoveryCode.rootToCode(ByteArray(16) { 9 }), "a@b.c", java.time.LocalDate.of(2026, 12, 1))
        c.confirmFile(confirm) { older.encodeToByteArray() }
        runCurrent()
        assertEquals("That file doesn't hold this code. Pick the file you just saved.", (c.screen.value as Screen.ConfirmRecovery).error)
        c.confirmFile(c.screen.value as Screen.ConfirmRecovery) { throw java.io.IOException("gone") }
        runCurrent()
        assertEquals("That file couldn't be opened. Pick it again, or type the code.", (c.screen.value as Screen.ConfirmRecovery).error)
        assertEquals(before, counting.count)
        assertTrue(server.devices.isEmpty())
    }

    // ---- signing in with the code ----

    private fun TestScope.signedInUpToCode(c: AppController): Screen.EnterRecovery {
        val a = server.addAccount("a@b.c")
        a.check = AccountCheck.seal(root)
        server.devices += FakeServerApi.Device("web-1", a.user.id, "", "", "web-session")
        c.browserSignIn()
        runCurrent()
        return c.screen.value as Screen.EnterRecovery
    }

    @Test fun aWrongCodeSaysSoAndMakesNoNetworkCall() = runTest {
        val counting = com.onelifestack.android.CountingApi(server)
        val c = started(counting.api)
        val s = signedInUpToCode(c)
        assertTrue(s.takesTypedCode)
        val before = counting.count
        val typo = code.replaceRange(5, 6, if (code[5] == 'Z') "Y" else "Z")
        c.enterCode(s, typo)
        runCurrent()
        assertEquals("That code doesn't look right; check it and try again.", (c.screen.value as Screen.EnterRecovery).error)
        c.enterCodeFile(c.screen.value as Screen.EnterRecovery) { "Shopping list\nmilk\n".encodeToByteArray() }
        runCurrent()
        assertEquals("That code doesn't look right; check it and try again.", (c.screen.value as Screen.EnterRecovery).error)
        c.enterCodeFile(c.screen.value as Screen.EnterRecovery) { ByteArray(16 * 1024 + 1) { 'x'.code.toByte() } }
        runCurrent()
        assertEquals("That code doesn't look right; check it and try again.", (c.screen.value as Screen.EnterRecovery).error)
        assertEquals("no network call for a code that isn't one", before, counting.count)
        assertEquals(null, secrets.get(Secrets.ROOT))
    }

    @Test fun theTypedCodeOpensTheAccount() = runTest {
        val c = started()
        val s = signedInUpToCode(c)
        c.enterCode(s, code.replace("-", " ").lowercase())
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
    }

    @Test fun theRecoveryFileOpensTheAccount() = runTest {
        val c = started()
        val s = signedInUpToCode(c)
        val file = "﻿My notes\r\n" + RecoveryFile.text(code, "a@b.c", java.time.LocalDate.of(2026, 12, 1)).replace("\n", "\r\n")
        c.enterCodeFile(s) { file.encodeToByteArray() }
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
    }

    /** Back from the code step: the browser's sign-in is ended on the server and its tokens leave the phone. */
    @Test fun backFromTheCodeStepEndsTheBrowsersSignIn() = runTest {
        val c = started()
        signedInUpToCode(c)
        val token = secrets.getString(Secrets.ACCESS)!!
        c.back()
        runCurrent()
        assertEquals(Screen.Welcome(), c.screen.value)
        assertEquals(listOf<String?>(token), browser.discarded)
        assertTrue(token in server.ended)
        assertEquals(null, secrets.getString(Secrets.ACCESS))
    }

    // ---- the browser sign-in (phase 1b) ----

    @Test fun signInOpensTheBrowserAndWaits() = runTest {
        val c = started()
        val launched = mutableListOf<Any>()
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { c.browserLaunch.collect { launched += it } }
        runCurrent()
        c.signInWithBrowser()
        runCurrent()
        assertEquals(listOf<Any>(FakeBrowser.LAUNCH), launched)
        assertEquals(Screen.SignIn(again = false, waiting = true), c.screen.value)
        // back from the browser without finishing: the screen stops waiting, and Sign in opens it again
        c.onStart()
        assertEquals(Screen.SignIn(again = false), c.screen.value)
    }

    @Test fun noBrowserSaysSo() = runTest {
        val c = started()
        c.signInWithBrowser()
        runCurrent()
        c.browserMissing()
        val s = c.screen.value as Screen.SignIn
        assertEquals(AppController.NO_BROWSER, s.error)
        assertTrue(!s.busy && !s.waiting)
    }

    @Test fun aDeclinedSignInGoesBackToSignInAndKeepsNothing() = runTest {
        val c = started()
        browser.answer = FakeBrowser.declined
        c.browserSignIn()
        runCurrent()
        assertEquals(AppController.SIGN_IN_CANCELLED, (c.screen.value as Screen.SignIn).error)
        assertEquals(null, secrets.get(Secrets.ROOT))
        assertTrue(server.accounts.isEmpty())
    }

    @Test fun aRefusedOrStaleRedirectIsSaidPlainly() = runTest {
        val c = started()
        browser.answer = FakeBrowser.refused()
        c.browserSignIn()
        runCurrent()
        assertEquals(AppController.SIGN_IN_REFUSED, (c.screen.value as Screen.SignIn).error)
        browser.answer = FakeBrowser.refused(com.onelifestack.account.SignInFailed.STATE_MISMATCH)
        c.browserSignIn()
        runCurrent()
        assertEquals(AppController.SIGN_IN_STALE, (c.screen.value as Screen.SignIn).error)
    }

    @Test fun offlineAtTheRedirectSaysSoAndStoresNothing() = runTest {
        val c = started()
        browser.answer = FakeBrowser.offline
        c.browserSignIn()
        runCurrent()
        val s = c.screen.value as Screen.SignIn
        assertNotNull(s.error)
        assertTrue(!s.busy)
        assertEquals(null, secrets.get(Secrets.ROOT))
    }

    /** "Sign in again" with another account: refused, that sign-in ended, and this phone's account stays. */
    @Test fun signingInAgainAsAnotherAccountIsRefusedAndKeepsThePhonesAccount() = runTest {
        signedInFirstDevice()
        val c = started()
        server.sessions.clear() // the server ended this phone's sign-in
        c.goDevices()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).again)
        browser.email = "someone@else.org"
        c.browserSignIn()
        runCurrent()
        val s = c.screen.value as Screen.SignIn
        assertTrue(s.again)
        assertEquals("That's a different account from the one on this phone.", s.error)
        assertEquals(1, browser.discarded.size)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertEquals(1, server.devices.size)
    }

    @Test fun signingInAgainAsTheSameAccountKeepsTheDevice() = runTest {
        signedInFirstDevice()
        val device = secrets.getString(Secrets.DEVICE_ID)
        val c = started()
        server.sessions.clear()
        c.goDevices()
        runCurrent()
        c.browserSignIn()
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        assertEquals(device, secrets.getString(Secrets.DEVICE_ID))
        assertEquals(1, server.devices.size) // re-bound, not a second device
    }

    /**
     * Review (phase 1b, Important 3/4): a redirect this phone didn't ask for (a web page's link, another app, the
     * system re-delivering an old redirect after process death) leaves a signed-in phone's screen alone.
     */
    @Test fun aRedirectWithNothingPendingChangesNothing() = runTest {
        signedInFirstDevice()
        val c = started()
        val home = c.screen.value
        assertTrue(home is Screen.Home)
        c.browserReturned(FakeBrowser.REDIRECT)
        runCurrent()
        assertEquals(home, c.screen.value)
        assertNotNull(secrets.get(Secrets.ROOT))
    }

    /** A redirect that arrives while the stored sign-in is still being read waits for it (a cold start from the browser). */
    @Test fun aRedirectAtColdStartWaitsForTheStart() = runTest {
        browser.pending = true // asked before the process died
        val c = controller()
        c.retryStart()
        c.browserReturned(FakeBrowser.REDIRECT)
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.ShowRecovery)
    }

    // ---- review 3: an unconfirmed code ----

    /** Review 3: a code that became pending while "Check the numbers" was up is not sent. */
    @Test fun approveIsRefusedWhileTheCodeIsPending() = runTest {
        signedInFirstDevice()
        val newPhone = NewDeviceDriver(server, "New phone", { testScheduler.currentTime }) {}
        val joining = async { runCatching { newPhone.run() } }
        runCurrent()
        val p = server.pairs.values.single()
        val c = started()
        c.goScan() // the fake's codes aren't Crockford, so scan rather than type
        c.scanned(com.onelifestack.android.pairing.PairQr.build(p.id, p.code, com.onelifestack.core.contract.B64.decode(p.newPub)))
        advanceTimeBy(10_000)
        val approve = c.screen.value as Screen.Approve
        secrets.putAll(mapOf(Secrets.CODE_PENDING to byteArrayOf(1)))
        c.approve(approve)
        runCurrent()
        assertNotNull((c.screen.value as Screen.Approve).error)
        assertEquals(null, server.pairs.values.single().sealed)
        joining.cancel()
    }

    @Test fun aPendingCodeSurvivesASignInAgain() = runTest {
        val c = started()
        val confirm = createdUpToConfirm(c)
        server.sessions.clear() // the server ends the sign-in before the code is confirmed
        c.confirmTyped(confirm, code.takeLast(4))
        runCurrent()
        val again = c.screen.value as Screen.SignIn
        assertTrue(again.again)

        c.browserSignIn()
        runCurrent()
        val shown = c.screen.value as Screen.ShowRecovery
        assertEquals(code, shown.code)
        assertTrue(!shown.confirmed)
        assertTrue(server.devices.isEmpty())
    }

    @Test fun noClaimOrApproveWhileTheCodeIsPending() = runTest {
        var claims = 0
        val counting = object : ServerApi by server {
            override suspend fun pairClaim(token: String, code: String, claimerCommit: String): PairClaimed {
                claims++
                return server.pairClaim(token, code, claimerCommit)
            }
        }
        val c = started(counting)
        c.browserSignIn()
        runCurrent()
        c.goTypeCode()
        c.claimTyped("ABCD-2345")
        runCurrent()
        val s = c.screen.value as Screen.TypeCode
        assertNotNull(s.error)
        assertEquals(0, claims)
    }

    // ---- minors ----

    /** Second review M2: a key mismatch found on resume is still shown after a trip to Devices and back. */
    @Test fun theKeyMismatchNoteSurvivesLeavingHome() = runTest {
        signedInFirstDevice()
        server.accounts["a@b.c"]!!.check = AccountCheck.seal(ByteArray(16) { 9 })
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowCheck = object : ServerApi by server {
            override suspend fun getCheck(token: String): com.onelifestack.android.account.ServerCheck {
                gate.await()
                return server.getCheck(token)
            }
        }
        val c = started(slowCheck)
        c.goDevices() // before the resume's answer
        gate.complete(Unit)
        runCurrent()
        c.back()
        assertNotNull((c.screen.value as Screen.Home).note)
    }

    @Test fun aResumeThatFindsAnotherRootsCheckSaysSo() = runTest {
        signedInFirstDevice()
        server.accounts["a@b.c"]!!.check = AccountCheck.seal(ByteArray(16) { 9 })
        val c = started()
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertNotNull(home.note)
    }

    // ---- PR #10 review ----

    /**
     * Review 3: back from the browser with the redirect, `onStart` and [AppController.browserReturned] both write the
     * screen. Whichever runs first, the screen stays busy through the exchange: no Sign in button mid-exchange.
     */
    @Test fun theSignInScreenStaysBusyWhenOnStartRunsBeforeTheRedirectIsHandled() = runTest {
        val c = started()
        c.signInWithBrowser()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).waiting)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        browser.gate = gate
        c.browserReturned(FakeBrowser.REDIRECT) // its coroutine hasn't run yet
        c.onStart()
        assertEquals(Screen.SignIn(again = false, busy = true), c.screen.value)
        runCurrent() // mid-exchange
        c.onStart()
        assertEquals(Screen.SignIn(again = false, busy = true), c.screen.value)
        c.signInWithBrowser() // a tap that got through is ignored while busy
        runCurrent()
        assertEquals(1, browser.prepared)
        gate.complete(Unit)
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.ShowRecovery)
    }

    @Test fun aStrayRedirectOnTheSignInScreenLeavesItAsItWas() = runTest {
        val c = started()
        c.signInWithBrowser()
        runCurrent()
        c.onStart() // back without finishing
        val before = c.screen.value
        browser.pending = false
        c.browserReturned(FakeBrowser.REDIRECT)
        runCurrent()
        assertEquals(before, c.screen.value)
    }

    /**
     * Review 4: the token holder could not store a rotated token and dropped the sign-in mid-call (the root stays).
     * The 401 that follows is "Sign in again", the same as a sign-in the server ended.
     */
    @Test fun aSignInDroppedMidCallGoesToSignInAgain() = runTest {
        signedInFirstDevice()
        val dropping = object : ServerApi by server {
            override suspend fun listDevices(token: String): List<com.onelifestack.android.net.DeviceView> {
                secrets.remove(Secrets.ACCESS, Secrets.REFRESH, Secrets.ACCESS_UNTIL)
                throw com.onelifestack.core.net.ApiError(401, "unauthorized", "You're signed out. Sign in again.")
            }
        }
        val c = started(dropping)
        c.goDevices()
        runCurrent()
        val s = c.screen.value as Screen.SignIn
        assertTrue(s.again)
        assertNotNull(secrets.get(Secrets.ROOT))
    }

    private class CountingLock : com.onelifestack.account.TokenLock {
        var held = 0
        override suspend fun <T> locked(block: () -> T): T { held++; return block() }
    }

    /** Review 5: the controller's own token writes (and the account flows it builds) go through the token lock. */
    @Test fun tokenWritesTakeTheTokenLock() = runTest {
        val lock = CountingLock()
        val c = AppController(
            api = server, secrets = secrets, name = "Test phone", elapsedMs = { testScheduler.currentTime },
            scope = backgroundScope, dispatcher = StandardTestDispatcher(testScheduler), browser = browser,
            tokenLock = lock,
        )
        c.retryStart()
        runCurrent()
        c.browserSignIn() // a new account: its root and token are kept
        runCurrent()
        val shown = c.screen.value as Screen.ShowRecovery // the default flows: a random root, so its own code
        val afterKeep = lock.held
        assertTrue("the account flows keep the token under the lock", afterKeep > 0)
        server.sessions.clear()
        c.recoveryKept(shown)
        c.confirmTyped(c.screen.value as Screen.ConfirmRecovery, shown.code.takeLast(4))
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).again)
        assertTrue("signed out under the lock", lock.held > afterKeep)
    }

    // ---- review of the PR #10 fixes ----

    /**
     * Fix review 1: a 401 in a claim cancels the claim's own job (signedOut → cancelJobs) and then waits for the token
     * lock (a refresh in flight). The removal and "Sign in again" still happen; the spinner never stays.
     */
    @Test fun a401InAClaimWhileARefreshHoldsTheLockStillGoesToSignInAgain() = runTest {
        signedInFirstDevice()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var slow = false
        val lock = object : com.onelifestack.account.TokenLock {
            override suspend fun <T> locked(block: () -> T): T {
                if (slow) gate.await() // a refresh holds the lock
                return block()
            }
        }
        val refusing = object : ServerApi by server {
            override suspend fun pairClaim(token: String, code: String, claimerCommit: String): PairClaimed =
                throw com.onelifestack.core.net.ApiError(401, "unauthorized", "You're signed out. Sign in again.")
        }
        val c = AppController(
            api = refusing, secrets = secrets, name = "Test phone", elapsedMs = { testScheduler.currentTime },
            scope = backgroundScope, dispatcher = StandardTestDispatcher(testScheduler), browser = browser,
            tokenLock = lock,
        )
        c.retryStart()
        runCurrent()
        slow = true
        c.goTypeCode()
        c.claimTyped("ABCD-2345")
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue("was ${c.screen.value}", (c.screen.value as? Screen.SignIn)?.again == true)
        assertEquals(null, secrets.get(Secrets.ACCESS))
    }

    /** Fix review 2: a late 401 from an earlier call never undoes a sign-in exchange under way. */
    @Test fun aLate401LeavesTheExchangeUnderWayAlone() = runTest {
        signedInFirstDevice()
        val c = started()
        server.sessions.clear()
        c.goDevices()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).again)
        c.signInWithBrowser()
        runCurrent()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        browser.gate = gate
        c.browserReturned(FakeBrowser.REDIRECT)
        runCurrent()
        val busy = c.screen.value as Screen.SignIn
        assertTrue(busy.busy)
        c.loadDevices() // an earlier screen's call answers 401 now
        runCurrent()
        assertEquals(busy, c.screen.value)
        gate.complete(Unit)
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
    }

    /** Fix review 7: a redirect delivered twice is exchanged once. */
    @Test fun aRedirectDeliveredTwiceIsExchangedOnce() = runTest {
        val c = started()
        c.signInWithBrowser()
        runCurrent()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        browser.gate = gate
        c.browserReturned(FakeBrowser.REDIRECT)
        runCurrent()
        c.browserReturned(FakeBrowser.REDIRECT)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, browser.completed)
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.ShowRecovery)
    }

    @Test fun aFailedTokenRemovalOnSignOutDoesNotCrash() = runTest {
        signedInFirstDevice()
        val c = started()
        server.sessions.clear()
        secrets.removeFails = true
        c.goDevices()
        runCurrent()
        val s = c.screen.value as Screen.SignIn
        assertTrue(s.again)
    }
}
