package com.onelifestack.android.ui

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.AccountCheck
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.contract.RecoveryCode
import com.onelifestack.android.contract.RecoveryFile
import com.onelifestack.android.net.PairClaimed
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.net.User
import com.onelifestack.android.pairing.ClaimerDriver
import com.onelifestack.android.pairing.NewDeviceDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen glue on the fake server and virtual time (phase 2c: the review asked for model-level tests). */
class AppControllerTest {
    private val server = FakeServerApi()
    private val secrets = MemorySecrets()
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
    )

    private fun TestScope.started(api: ServerApi = server, scope: CoroutineScope = backgroundScope) =
        controller(api, scope).also { it.retryStart(); runCurrent() }

    private fun creates() = server.calls.count { it.startsWith("pairCreate") }

    private fun AppController.shownCode() = ((screen.value as Screen.ShowCode).state as NewDeviceDriver.State.ShowCode)

    /** This phone signed in as the first device of a@b.c (a fresh code, confirmed). */
    private suspend fun signedInFirstDevice() {
        server.addAccount("a@b.c")
        val f = AccountFlows(server, secrets, "Test phone", { 0 }, { root.copyOf() })
        f.finish(f.freshForEmptyAccount(f.signIn("a@b.c", "pw"))!!)
    }

    @Test fun startsOnWelcomeAndCreatesAnAccountUpToItsRecoveryCode() = runTest {
        val c = started()
        assertEquals(Screen.Welcome(), c.screen.value)
        c.create("a@b.c", "password", "A", "")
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
        c.create("a@b.c", "password", "A", "")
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
        c.signIn(false, "a@b.c", "pw")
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

    // ---- review 1: pairing in the background ----

    @Test fun leavingTheForegroundStopsTheCodeAndComingBackShowsAFreshOne() = runTest {
        val c = started()
        c.showCode()
        runCurrent()
        val first = c.shownCode().code
        c.onStop(changingConfigurations = false)
        val stopped = creates()
        val polls = server.polls
        advanceTimeBy(60 * 60_000L)
        assertEquals("no rotation while stopped", stopped, creates())
        assertEquals("no polling while stopped", polls, server.polls)
        c.onStart()
        runCurrent()
        assertEquals(stopped + 1, creates())
        assertNotEquals(first, c.shownCode().code)
    }

    @Test fun rotatingTheScreenKeepsThePairing() = runTest {
        val c = started()
        c.showCode()
        runCurrent()
        val code = c.shownCode().code
        c.onStop(changingConfigurations = true)
        c.onStart()
        runCurrent()
        assertEquals(code, c.shownCode().code)
    }

    @Test fun tenMinutesWithoutAClaimSaysTheCodeExpired() = runTest {
        val c = started()
        c.showCode()
        advanceTimeBy(11 * 60_000L)
        assertEquals(Screen.ShowCode(NewDeviceDriver.State.Expired), c.screen.value)
        val n = creates()
        advanceTimeBy(60 * 60_000L)
        assertEquals(n, creates())
    }

    // ---- review 2: the finishing step ----

    @Test fun theFinishingStepCannotBeCancelledAndACutOffJoinResumesWithoutAWipe() = runTest {
        val owner = server.addAccount("owner@x.y")
        server.sessions["claimer"] = owner.user.id
        val gate = CompletableDeferred<Unit>()
        val slowMe = object : ServerApi by server {
            override suspend fun me(token: String): User {
                gate.await()
                return server.me(token)
            }
        }
        val process1 = CoroutineScope(backgroundScope.coroutineContext + Job())
        val c = started(slowMe, process1)
        c.showCode()
        runCurrent()
        val claimer = ClaimerDriver(server, "claimer")
        val compare = async { claimer.start(c.shownCode().code.replace("-", "")) }
        advanceTimeBy(10_000)
        compare.await()
        c.confirmJoin()
        claimer.approve(root)
        advanceTimeBy(5_000)
        assertEquals(Screen.Finishing, c.screen.value)

        c.back()
        c.onStop(changingConfigurations = false)
        runCurrent()
        assertEquals("Back and leaving the app don't cancel it", Screen.Finishing, c.screen.value)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))

        // the process dies mid-finish: the next start resumes it, and "Sign in with another device" wipes nothing
        process1.cancel()
        val c2 = started()
        assertEquals(Screen.Home("owner@x.y"), c2.screen.value)
        val clears = secrets.cleared // the join's own first clear, of an empty store
        c2.showCode()
        runCurrent()
        assertTrue(c2.screen.value is Screen.Home)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertEquals("showCode wiped nothing", clears, secrets.cleared)
        assertEquals(1, server.devices.size) // resumed: registered
        assertEquals(1, creates()) // only the first controller's code
        gate.complete(Unit) // let the first process's step end; it finds the device and check already done
        runCurrent()
        assertEquals(1, server.devices.size)
    }

    /** Review 2: the join is under NonCancellable, so even the model being cleared mid-step doesn't cut it off. */
    @Test fun clearingTheModelMidFinishStillStoresTheJoin() = runTest {
        val owner = server.addAccount("owner@x.y")
        server.sessions["claimer"] = owner.user.id
        val gate = CompletableDeferred<Unit>()
        val slowMe = object : ServerApi by server {
            override suspend fun me(token: String): User {
                gate.await()
                return server.me(token)
            }
        }
        val c = started(slowMe)
        c.showCode()
        runCurrent()
        val claimer = ClaimerDriver(server, "claimer")
        val compare = async { claimer.start(c.shownCode().code.replace("-", "")) }
        advanceTimeBy(10_000)
        compare.await()
        c.confirmJoin()
        claimer.approve(root)
        advanceTimeBy(5_000)
        assertEquals(Screen.Finishing, c.screen.value)
        c.clear() // cancels the step's job
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, server.devices.size)
        assertEquals(owner.user.id, secrets.getString(Secrets.USER_ID))
        assertEquals(Screen.Home("owner@x.y"), c.screen.value)
    }

    /**
     * Review follow-up 5 (PR #11): Back, or "use email instead", in the moment between the root arriving and the
     * Finishing step starting must not cut that step off: the join is stored and the phone lands on Home.
     */
    @Test fun backTheMomentTheRootArrivesStillFinishesTheJoin() {
        for (leave in listOf<(AppController) -> Unit>({ it.back() }, { it.useEmailInstead() })) {
            val server = FakeServerApi()
            val secrets = MemorySecrets()
            runTest {
                val owner = server.addAccount("owner@x.y")
                server.sessions["claimer"] = owner.user.id
                var onDone: () -> Unit = {}
                val pressing = object : ServerApi by server {
                    override suspend fun pairPoll(id: String, secret: String) =
                        server.pairPoll(id, secret).also { if (it.status == "done") onDone() }

                    // a real call suspends (the fake's don't): that is where a cancelled step notices
                    override suspend fun me(token: String): User {
                        kotlinx.coroutines.delay(100)
                        return server.me(token)
                    }
                }
                val c = AppController(
                    pressing, secrets, "Test phone", { testScheduler.currentTime }, backgroundScope,
                    StandardTestDispatcher(testScheduler), flows = AccountFlows(pressing, secrets, "Test phone", { 0 }, { root.copyOf() }),
                )
                c.retryStart()
                runCurrent()
                onDone = { leave(c) } // the person presses it as the answer comes in
                c.showCode()
                runCurrent()
                val code = ((c.screen.value as Screen.ShowCode).state as NewDeviceDriver.State.ShowCode).code
                val claimer = ClaimerDriver(server, "claimer")
                val compare = async { claimer.start(code.replace("-", "")) }
                advanceTimeBy(10_000)
                compare.await()
                c.confirmJoin()
                claimer.approve(root)
                advanceTimeBy(10_000)
                assertArrayEquals(root, secrets.get(Secrets.ROOT))
                assertNotNull(secrets.getString(Secrets.TOKEN))
                assertEquals(1, server.devices.size)
                assertEquals(Screen.Home("owner@x.y"), c.screen.value)
            }
        }
    }

    /**
     * Review follow-up 2 (PR #13): while the join is being stored (a call inside it suspends), Back and every other
     * way off the screen leave Finishing alone, nothing cancels the step, and the root is stored exactly once. Red
     * with `withContext(NonCancellable)` removed from [AppController.showCode] (the cancelled step never ends).
     */
    @Test fun nothingLeavesFinishingEarlyAndTheRootIsStoredOnce() = runTest {
        val owner = server.addAccount("owner@x.y")
        server.sessions["claimer"] = owner.user.id
        val gate = CompletableDeferred<Unit>()
        var joins = 0
        val suspending = object : ServerApi by server {
            override suspend fun me(token: String): User { // inside joinedByPairing, after the root is kept
                joins++
                gate.await()
                return server.me(token)
            }
        }
        var rootWrites = 0 // one join writes it twice: kept with the token first, then with the user
        val counting = object : Secrets by secrets {
            override fun putAll(values: Map<String, ByteArray>) {
                if (Secrets.ROOT in values) rootWrites++
                secrets.putAll(values)
            }
        }
        val c = AppController(
            suspending, counting, "Test phone", { testScheduler.currentTime }, backgroundScope,
            StandardTestDispatcher(testScheduler), flows = AccountFlows(suspending, counting, "Test phone", { 0 }, { root.copyOf() }),
        )
        c.retryStart()
        runCurrent()
        c.showCode()
        runCurrent()
        val claimer = ClaimerDriver(server, "claimer")
        val compare = async { claimer.start(c.shownCode().code.replace("-", "")) }
        advanceTimeBy(10_000)
        compare.await()
        c.confirmJoin()
        claimer.approve(root)
        advanceTimeBy(5_000)
        assertEquals(Screen.Finishing, c.screen.value)
        for (leave in listOf<(AppController) -> Unit>({ it.back() }, { it.useEmailInstead() }, { it.goTypeCode() }, { it.goSignIn() }, { it.showCode() }, { it.clear() })) {
            leave(c)
            runCurrent()
            assertEquals(Screen.Finishing, c.screen.value)
        }
        gate.complete(Unit)
        runCurrent()
        assertEquals(Screen.Home("owner@x.y"), c.screen.value)
        assertEquals("one join", 1, joins)
        assertEquals(2, rootWrites)
        assertEquals(1, server.devices.size)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
    }

    /** Brings the controller (this phone) to the moment the root and token arrived; [api] serves this phone. */
    private suspend fun TestScope.pairedUpToFinishing(c: AppController) {
        server.addAccount("owner@x.y")
        pairedUpToFinishingExisting(c)
    }

    /** Second review M1: a finishing step that fails after storing the root lands on Home (resumed), never Welcome. */
    @Test fun aFailedFinishingStepNeverLeavesTheAccountBehindWelcome() = runTest {
        val limited = object : ServerApi by server {
            override suspend fun me(token: String): User = throw com.onelifestack.android.net.ApiError(429, "rate_limited", "slow down")
        }
        val c = started(limited)
        pairedUpToFinishing(c)
        advanceTimeBy(5_000)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        c.back()
        assertTrue(c.screen.value !is Screen.Welcome)
    }

    /** Second review M2: a key mismatch found on resume is still shown after a trip to Devices and back. */
    @Test fun theKeyMismatchNoteSurvivesLeavingHome() = runTest {
        signedInFirstDevice()
        server.accounts["a@b.c"]!!.check = AccountCheck.seal(ByteArray(16) { 9 })
        val gate = CompletableDeferred<Unit>()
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

    /** Second review M2: a pairing whose root doesn't open the account's check says so on Home. */
    @Test fun aJoinWhoseRootDoesNotOpenTheCheckSaysSo() = runTest {
        val c = started()
        server.addAccount("owner@x.y").check = AccountCheck.seal(ByteArray(16) { 9 }) // another root's check
        pairedUpToFinishingExisting(c)
        advanceTimeBy(5_000)
        assertNotNull((c.screen.value as Screen.Home).note)
    }

    private suspend fun TestScope.pairedUpToFinishingExisting(c: AppController) {
        val owner = server.accounts["owner@x.y"]!!
        server.sessions["claimer"] = owner.user.id
        c.showCode()
        runCurrent()
        val claimer = ClaimerDriver(server, "claimer")
        val compare = async { claimer.start(c.shownCode().code.replace("-", "")) }
        advanceTimeBy(10_000)
        compare.await()
        c.confirmJoin()
        claimer.approve(root)
    }

    /** Review 3: a code that became pending while "Check the numbers" was up is not sent. */
    @Test fun approveIsRefusedWhileTheCodeIsPending() = runTest {
        signedInFirstDevice()
        val newPhone = NewDeviceDriver(server, "New phone", { testScheduler.currentTime }) {}
        val joining = async { runCatching { newPhone.run() } }
        runCurrent()
        val p = server.pairs.values.single()
        val c = started()
        c.goScan() // the fake's codes aren't Crockford, so scan rather than type
        c.scanned(com.onelifestack.android.pairing.PairQr.build(p.id, p.code, com.onelifestack.android.contract.B64.decode(p.newPub)))
        advanceTimeBy(10_000)
        val approve = c.screen.value as Screen.Approve
        secrets.putAll(mapOf(Secrets.CODE_PENDING to byteArrayOf(1)))
        c.approve(approve)
        runCurrent()
        assertNotNull((c.screen.value as Screen.Approve).error)
        assertEquals(null, server.pairs.values.single().sealed)
        joining.cancel()
    }

    @Test fun showCodeWithAnAccountStoredResumesInsteadOfPairing() = runTest {
        signedInFirstDevice()
        val c = started()
        c.lostSeen() // any way of reaching Welcome while an account is stored
        c.showCode()
        runCurrent()
        assertEquals(Screen.Home("a@b.c"), c.screen.value)
        assertEquals(0, creates())
        assertNotNull(secrets.get(Secrets.ROOT))
    }

    // ---- review 3: an unconfirmed code ----

    @Test fun aPendingCodeSurvivesASignInAgain() = runTest {
        val c = started()
        val confirm = createdUpToConfirm(c)
        server.sessions.clear() // the server ends the sign-in before the code is confirmed
        c.confirmTyped(confirm, code.takeLast(4))
        runCurrent()
        val again = c.screen.value as Screen.SignIn
        assertTrue(again.again)

        c.signIn(true, "a@b.c", "password")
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
        c.create("a@b.c", "password", "A", "")
        runCurrent()
        c.goTypeCode()
        c.claimTyped("ABCD-2345")
        runCurrent()
        val s = c.screen.value as Screen.TypeCode
        assertNotNull(s.error)
        assertEquals(0, claims)
    }

    // ---- minors ----

    @Test fun aResumeThatFindsAnotherRootsCheckSaysSo() = runTest {
        signedInFirstDevice()
        server.accounts["a@b.c"]!!.check = AccountCheck.seal(ByteArray(16) { 9 })
        val c = started()
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertNotNull(home.note)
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
