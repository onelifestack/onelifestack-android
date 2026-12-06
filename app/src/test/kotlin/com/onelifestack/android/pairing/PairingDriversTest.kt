package com.onelifestack.android.pairing

import com.onelifestack.android.FakeServerApi
import com.onelifestack.core.contract.B64
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Both pairing drivers against the in-memory server, on virtual time (plan 4 phase 2: "a fake server"). */
class PairingDriversTest {
    private val server = FakeServerApi()
    private val root = ByteArray(16) { (it + 40).toByte() }
    private val states = mutableListOf<NewDeviceDriver.State>()

    private fun claimerToken(): String {
        val a = server.addAccount("owner@example.com")
        return "claimer".also { server.sessions[it] = a.user.id }
    }

    private fun TestScope.newDevice() = NewDeviceDriver(server, "New phone", { testScheduler.currentTime }) { states += it }

    private fun lastCode() = states.filterIsInstance<NewDeviceDriver.State.ShowCode>().last()

    /** The shown code without its display dash (the fake server, unlike the real one, wants it bare). */
    private val NewDeviceDriver.State.ShowCode.bare get() = code.replace("-", "")

    @Test fun typedCodeRunMovesTheRootAndTokenAfterBothConfirm() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        val code = lastCode().code.replace("-", "")
        val claimer = ClaimerDriver(server, token)
        val compare = async { claimer.start(code) }
        advanceTimeBy(10_000)
        val confirm = states.filterIsInstance<NewDeviceDriver.State.Confirm>().single()
        assertEquals(compare.await().digits, confirm.digits)
        assertEquals("owner@example.com", confirm.accountEmail)
        assertEquals("New phone", compare.await().deviceName)

        claimer.approve(root)
        advanceTimeBy(10_000)
        assertFalse("nothing is collected before the person confirms", joined.isCompleted)
        assertFalse(server.pairs.values.single().collected)

        nd.confirm()
        val j = joined.await()!!
        assertArrayEquals(root, j.root)
        assertEquals("owner@example.com", j.accountEmail)
        assertEquals(server.sessions[j.token], server.sessions[token])
        assertEquals(1, server.readyCalls)
        assertTrue(states.last() is NewDeviceDriver.State.Collecting)
    }

    @Test fun aBrowserSignedInPhoneApprovingByCodeIsToldWhyInPlainWords() = runTest {
        val token = claimerToken()
        server.pkceSessions += token
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        val r = async { runCatching { ClaimerDriver(server, token).start(lastCode().bare) } }
        advanceTimeBy(10_000)
        val failed = r.await().exceptionOrNull() as PairingFailed
        assertEquals("pkce_claimer", failed.reason)
        assertEquals(PairingFailed("pkce_claimer").plain, failed.plain)
        assertTrue(failed.plain, failed.plain.contains("can't approve") && failed.plain.contains("sign in"))
        joined.cancel()
    }

    @Test fun eachServerRefusalHasItsOwnPlainWords() {
        val generic = PairingFailed("something_else").plain
        for (code in listOf("pkce_claimer", "claimer_gone")) assertTrue(code, PairingFailed(code).plain != generic)
    }

    @Test fun theQrPathPinsTheKeyAndIdFromTheQr() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        val qr = PairQr.parse(lastCode().qr)!!
        val compare = async { ClaimerDriver(server, token, qr.newPub, qr.id).start(qr.code) }
        advanceTimeBy(10_000)
        assertEquals(6, compare.await().digits.length)
        joined.cancel()
    }

    @Test fun aServerAnsweringAnotherKeyThanTheQrAbortsBeforeRevealing() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        val qr = PairQr.parse(lastCode().qr)!!
        val wrong = ByteArray(32) { 5 }
        val r = async { runCatching { ClaimerDriver(server, token, wrong, qr.id).start(qr.code) } }
        advanceTimeBy(10_000)
        assertEquals("new_pub_mismatch", (r.await().exceptionOrNull() as PairingFailed).reason)
        assertNull(server.pairs.values.single().claimerPub)
        joined.cancel()
    }

    @Test fun theCodeRotatesEvery30sWithReplacesAndStopsOnceClaimed() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        val first = server.pairs.keys.single()
        advanceTimeBy(31_000)
        assertTrue(server.calls.contains("pairCreate:replaces=$first"))
        assertEquals(1, server.pairs.size) // the replaced pairing is closed
        val claimer = async { ClaimerDriver(server, token).start(lastCode().bare) }
        advanceTimeBy(5_000)
        claimer.await()
        val creates = server.calls.count { it.startsWith("pairCreate") }
        advanceTimeBy(120_000)
        assertEquals(creates, server.calls.count { it.startsWith("pairCreate") })
        joined.cancel()
    }

    @Test fun aRelaySwappingTheNonceAfterTheRevealAbortsTheClaimer() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { runCatching { nd.run() } }
        runCurrent()
        val swapping = object : com.onelifestack.android.net.ServerApi by server {
            var reads = 0
            override suspend fun pairClaimerView(token: String, id: String) =
                server.pairClaimerView(token, id).let { v ->
                    if (v.nonce != null && ++reads > 1) v.copy(nonce = B64.encode(ByteArray(32) { 7 })) else v
                }
        }
        val r = async { runCatching { ClaimerDriver(swapping, token).start(lastCode().bare) } }
        advanceTimeBy(10_000)
        assertEquals("nonce_changed", (r.await().exceptionOrNull() as PairingFailed).reason)
        joined.cancel()
    }

    @Test fun aGarbageSealedRootFailsTheNewDeviceCleanly() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { runCatching { nd.run() } }
        runCurrent()
        val claimer = async { ClaimerDriver(server, token).start(lastCode().bare) }
        advanceTimeBy(10_000)
        claimer.await()
        server.pairs.values.single().sealed = "garbage!!"
        nd.confirm()
        advanceTimeBy(10_000)
        assertEquals("root_cannot_open", (joined.await().exceptionOrNull() as PairingFailed).reason)
    }

    /** Review 1 (phase 2c): a code nobody claims stops after 10 minutes, instead of rotating forever. */
    @Test fun aCodeNobodyClaimsExpiresAfterTenMinutesAndStopsCallingTheServer() = runTest {
        val nd = newDevice()
        val joined = async { nd.run() }
        advanceTimeBy(11 * 60_000L)
        val creates = server.calls.count { it.startsWith("pairCreate") }
        assertTrue("it rotated meanwhile", creates in 15..25)
        advanceTimeBy(60 * 60_000L)
        assertEquals(creates, server.calls.count { it.startsWith("pairCreate") })
        assertTrue(joined.isCompleted)
        assertNull(joined.await())
        assertEquals(NewDeviceDriver.State.Expired, states.last())
    }

    /** The cap holds while the server can't be reached too (the retries must not outlive it). */
    @Test fun anUnreachableServerStillStopsAfterTenMinutes() = runTest {
        var calls = 0
        var down = false
        val flaky = object : com.onelifestack.android.net.ServerApi by server {
            override suspend fun pairCreate(newPub: ByteArray, name: String, replaces: kotlin.Pair<String, String>?) =
                if (down) { calls++; throw com.onelifestack.core.net.ApiError(0, "network", "offline") } else server.pairCreate(newPub, name, replaces)
            override suspend fun pairPoll(id: String, secret: String) =
                if (down) { calls++; throw com.onelifestack.core.net.ApiError(0, "network", "offline") } else server.pairPoll(id, secret)
        }
        val nd = NewDeviceDriver(flaky, "New phone", { testScheduler.currentTime }) { states += it }
        val joined = async { nd.run() }
        runCurrent()
        down = true
        advanceTimeBy(11 * 60_000L)
        val seen = calls
        advanceTimeBy(60 * 60_000L)
        assertEquals(seen, calls)
        assertNull(joined.await())
    }

    /** Review 1: after "They match" the cap starts again, so a join that never arrives stops polling too. */
    @Test fun aJoinThatNeverArrivesStopsPollingTenMinutesAfterConfirm() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        val claimer = async { ClaimerDriver(server, token).start(lastCode().bare) }
        advanceTimeBy(10_000)
        claimer.await()
        nd.confirm() // the claimer never approves
        advanceTimeBy(5 * 60_000L)
        assertTrue("still collecting within the cap", states.last() is NewDeviceDriver.State.Collecting)
        advanceTimeBy(6 * 60_000L)
        val polls = server.polls
        advanceTimeBy(60 * 60_000L)
        assertEquals(polls, server.polls)
        assertNull(joined.await())
        assertEquals(NewDeviceDriver.State.Expired, states.last())
    }

    /** Minor (phase 2c): once claimed, the screen stops saying the code changes every 30 seconds. */
    @Test fun theShownCodeSaysWhenItWasClaimed() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        runCurrent()
        assertFalse(lastCode().claimed)
        server.pairClaim(token, lastCode().bare, B64.encode(ByteArray(32) { 1 })) // a claimer that never reveals
        advanceTimeBy(2_500)
        assertTrue(lastCode().claimed)
        joined.cancel()
    }

    /**
     * Review follow-up 3 (PR #11): a server answering 410 to every poll must not drive a tight create loop; new
     * pairings are at least 2 s apart. (Without the gap the loop never yields to virtual time; the fake gives up after
     * 500 creates so the test fails instead of hanging.)
     */
    @Test fun aServerThatAlwaysAnswers410GetsAtMostOneNewCodeEveryTwoSeconds() = runTest {
        var creates = 0
        val gone = object : com.onelifestack.android.net.ServerApi by server {
            override suspend fun pairCreate(newPub: ByteArray, name: String, replaces: kotlin.Pair<String, String>?): com.onelifestack.android.net.PairCreated {
                check(++creates <= 500) { "tight create loop" }
                return server.pairCreate(newPub, name, replaces)
            }
            override suspend fun pairPoll(id: String, secret: String): com.onelifestack.android.net.PairPoll =
                throw com.onelifestack.core.net.ApiError(410, "expired", "gone")
        }
        val nd = NewDeviceDriver(gone, "New phone", { testScheduler.currentTime }) { states += it }
        val joined = async { runCatching { nd.run() } }
        advanceTimeBy(60_000)
        assertTrue("$creates creates in a minute", creates <= 30)
        joined.cancel()
    }

    /**
     * Review follow-up 4 (PR #11): a claim late in the 10-minute window restarts the clock, so the two people have
     * time to get to the digits and compare them.
     */
    @Test fun aClaimLateInTheWindowRestartsTheClock() = runTest {
        val token = claimerToken()
        val nd = newDevice()
        val joined = async { nd.run() }
        advanceTimeBy(9 * 60_000L + 50_000) // 9:50
        server.pairClaim(token, lastCode().bare, B64.encode(ByteArray(32) { 1 })) // the other device claims...
        advanceTimeBy(2_500)
        assertTrue(lastCode().claimed)
        advanceTimeBy(60_000) // ...and is slow to go on: 10:52
        assertFalse("still waiting on the claimer", joined.isCompleted)
        assertTrue(states.last() is NewDeviceDriver.State.ShowCode)
        advanceTimeBy(10 * 60_000L) // the restarted cap still ends it
        assertNull(joined.await())
        assertEquals(NewDeviceDriver.State.Expired, states.last())
    }

    @Test fun qrPayloadsRoundTripAndBadOnesAreRefused() {
        val pub = ByteArray(32) { (it * 11).toByte() }
        val qr = PairQr.build("id-1", "ABCD2345", pub)
        val p = PairQr.parse(qr)!!
        assertEquals("id-1", p.id)
        assertArrayEquals(pub, p.newPub)
        assertNull(PairQr.parse("ols-pair:2:id:code:" + qr.substringAfterLast(':')))
        assertNull(PairQr.parse("https://example.com"))
        assertEquals("ABCD-2345", PairQr.display("abcd2345"))
        assertEquals("ABCD2345", PairQr.normalise(" abcd-2345 "))
        assertNull(PairQr.normalise("ABCD-234I")) // no I L O U in Crockford base32
    }
}
