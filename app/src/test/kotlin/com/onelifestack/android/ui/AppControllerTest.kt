package com.onelifestack.android.ui

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.AccountCheck
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.account.WordList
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
    private val english = WordList.english(java.io.File("src/main/assets/bip39-english.txt").readText())
    private val root = ByteArray(16) { (it * 7).toByte() }

    private fun TestScope.controller(api: ServerApi = server, scope: CoroutineScope = backgroundScope) = AppController(
        api = api,
        secrets = secrets,
        name = "Test phone",
        wordList = { english },
        elapsedMs = { testScheduler.currentTime },
        scope = scope,
        dispatcher = StandardTestDispatcher(testScheduler),
        flows = AccountFlows(api, secrets, "Test phone", { 0 }, { root.copyOf() }),
    )

    private fun TestScope.started(api: ServerApi = server, scope: CoroutineScope = backgroundScope) =
        controller(api, scope).also { it.retryStart(); runCurrent() }

    private fun creates() = server.calls.count { it.startsWith("pairCreate") }

    private fun AppController.shownCode() = ((screen.value as Screen.ShowCode).state as NewDeviceDriver.State.ShowCode)

    /** This phone signed in as the first device of a@b.c (fresh words, checked). */
    private suspend fun signedInFirstDevice() {
        server.addAccount("a@b.c")
        val f = AccountFlows(server, secrets, "Test phone", { 0 }, { root.copyOf() })
        f.finish(f.freshForEmptyAccount(f.signIn("a@b.c", "pw"))!!)
    }

    @Test fun startsOnWelcomeAndCreatesAnAccountUpToItsWords() = runTest {
        val c = started()
        assertEquals(Screen.Welcome(), c.screen.value)
        c.create("a@b.c", "password", "A", "")
        runCurrent()
        val words = c.screen.value as Screen.ShowWords
        assertEquals(english.toWords(root), words.words)
        assertTrue(server.devices.isEmpty())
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

    // ---- review 3: unconfirmed words ----

    @Test fun pendingWordsSurviveASignInAgain() = runTest {
        val c = started()
        c.create("a@b.c", "password", "A", "")
        runCurrent()
        val shown = c.screen.value as Screen.ShowWords
        c.wordsWritten(shown)
        val quiz = c.screen.value as Screen.Quiz
        server.sessions.clear() // the server ends the sign-in before the quiz is checked
        c.checkQuiz(quiz, quiz.quiz.positions.map { shown.words[it] })
        runCurrent()
        val again = c.screen.value as Screen.SignIn
        assertTrue(again.again)

        c.signIn(true, "a@b.c", "password")
        runCurrent()
        val words = c.screen.value as Screen.ShowWords
        assertEquals(english.toWords(root), words.words)
        assertTrue(server.devices.isEmpty())
    }

    @Test fun noClaimOrApproveWhileTheWordsArePending() = runTest {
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
