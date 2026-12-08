package com.onelifestack.wellbeing.ui

import com.onelifestack.core.handover.Handover
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.handover.HandoverOffer
import com.onelifestack.wellbeing.handover.MainApp
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.sync.ForegroundRound
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review #2 (controller's ruling): the main app is signed in with sync on at the handover and this app's sync is off.
 * Home's handover card says so and offers sync here, switched on by default. Yes with it on: sync turns on, then the
 * import starts in the background. Declined: Home says plainly that this phone's screen time no longer reaches the
 * account until sync is on here, with a way to turn it on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HandoverCardTest {
    /** The phone: the main app's answer, this app's marks and sync, as the service keeps them ([HandoverOffer.of]). */
    private class Phone : AppController.ScreenTime {
        var main: MainApp.Lookup = MainApp.Lookup.Answered(Handover.State(true, setOf("starter-water"), hasData = true, handedOver = false, syncOn = true))
        var agreed = false
        var done = false
        var ready = true
        var mainSynced = false
        var syncOn = false
        val yeses = ArrayList<Boolean>()

        /** While set, the next card read waits for it (a main app slow to answer). */
        var gate: CompletableDeferred<Unit>? = null
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
        override suspend fun handoverOffer(): HandoverOffer? {
            val asked = if (agreed || done) null else main
            val before = HandoverOffer.of(agreed, done, mainSynced, syncOn, ready, asked)
            gate?.let { g -> gate = null; g.await(); return before } // answers what it read before it waited
            return before
        }
        var signedIn = true
        /** The main app holds the sign-in but didn't answer (ScreenTimeService.signedIn throws then). */
        var unreachable = false
        override suspend fun signedIn(): Boolean {
            if (unreachable) throw java.io.IOException("holder_unreachable")
            return signedIn
        }
        var importListener: (() -> Unit)? = null
        override fun onImportDone(listener: () -> Unit) { importListener = listener }
        override fun clearImportDone(listener: () -> Unit) { if (importListener === listener) importListener = null }
        override suspend fun agreeHandover(mainSyncOn: Boolean) {
            yeses += mainSyncOn
            agreed = true
            if (mainSyncOn) mainSynced = true
        }
    }

    private val phone = Phone()
    private var turnOns = 0
    private var turnOnFails = false

    private var signIns = 0
    private val account = object : AppController.Account {
        override suspend fun startSignIn(): Any? { signIns++; return null }
        override suspend fun finishSignIn(redirect: String) = true
        override suspend fun cancelSignIn() = Unit
    }

    private var fronts = 0
    private var clock = 0L
    private val foreground = com.onelifestack.wellbeing.sync.ForegroundRound(now = { clock }, syncOn = { true }, kick = { fronts++; true })

    private fun TestScope.onHome(): AppController {
        val c = AppController(
            account = account,
            cameToFront = foreground::cameToFront, // wired as AppModel wires it
            scope = this,
            dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(MemorySecrets(), 34, MemoryReminders()),
            screenTime = phone,
            turnOnSync = {
                turnOns++
                if (turnOnFails) throw IllegalStateException("offline")
                phone.syncOn = true
            },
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

    @Test fun mainAppSyncOnAndThisAppsOffTheCardSaysSoAndOffersSyncOnByDefault() = runTest {
        val c = onHome()
        assertEquals(HandoverOffer.Ask(askSync = true, mainSyncOn = true), c.home.handover)
        assertTrue("the sync switch starts on", c.home.handoverSync)
        c.handoverYes()
        advanceUntilIdle()
        assertEquals("sync turned on here, with the same account", 1, turnOns)
        assertEquals("then the yes, and the import in the background", listOf(true), phone.yeses)
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = false), c.home.handover)
        phone.done = true // the import is stored
        c.onStart()
        advanceUntilIdle()
        assertNull("nothing left to say: sync is on here", c.home.handover)
    }

    /** Device pass finding 4: the background import finishing refreshes Home at once, no tab change or reopen needed. */
    @Test fun homeLeavesBringingYourScreenTimeOverOnceTheImportIsDone() = runTest {
        val c = onHome()
        c.handoverYes()
        advanceUntilIdle()
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = false), c.home.handover)
        phone.done = true // the background import stored it...
        phone.importListener!!() // ...and said so
        advanceUntilIdle()
        assertNull("Home read the card again", c.home.handover)
    }

    /** Review of #36, 4: a controller that is gone (its view model cleared) no longer listens; a newer one stays. */
    @Test fun aClosedControllerStopsListeningForTheImportButANewerOneKeepsIt() = runTest {
        val old = onHome()
        val newer = onHome()
        val newest = phone.importListener
        old.close()
        assertTrue("the newer one still listens", phone.importListener === newest)
        newer.close()
        assertNull(phone.importListener)
    }

    /** Device pass finding 5: after an unlink this app is signed out, so the card offers Sign in, not "Turn sync on". */
    @Test fun signedOutAfterAnUnlinkTheSyncCardOffersSignIn() = runTest {
        phone.done = true
        phone.mainSynced = true
        phone.signedIn = false
        val c = onHome()
        assertEquals(HandoverOffer.SyncGap, c.home.handover)
        assertTrue(c.home.handoverSignedOut)
        c.handoverTurnOnSync()
        advanceUntilIdle()
        assertEquals("no turn-on that could only be refused", 0, turnOns)
        c.handoverSignIn()
        advanceUntilIdle()
        assertEquals(1, signIns)

        phone.signedIn = true // signed in again
        c.onStart()
        advanceUntilIdle()
        assertFalse(c.home.handoverSignedOut)
        c.handoverTurnOnSync()
        advanceUntilIdle()
        assertEquals(1, turnOns)
    }

    /** PR #45 review: the main app not answering is no sign-out: the card keeps "Turn sync on", never Sign in. */
    @Test fun anUnansweringMainAppKeepsTurnSyncOn() = runTest {
        phone.done = true
        phone.mainSynced = true
        phone.unreachable = true
        val c = onHome()
        assertEquals(HandoverOffer.SyncGap, c.home.handover)
        assertFalse("not said signed out", c.home.handoverSignedOut)
    }

    /** Device pass finding 7: the app coming to the front asks for a sync round (throttled by [ForegroundRound]). */
    @Test fun comingToTheFrontAsksForASyncRound() = runTest {
        val c = onHome()
        val before = fronts
        clock += ForegroundRound.GAP_MS
        c.onStart()
        advanceUntilIdle()
        assertEquals(before + 1, fronts)
        clock += 60_000
        c.onStart() // a minute later: within the window
        advanceUntilIdle()
        assertEquals(before + 1, fronts)
    }

    @Test fun declinedTheCardAndHomeSayTheGapPlainlyUntilSyncIsOnHere() = runTest {
        val c = onHome()
        c.handoverSyncSwitch(false)
        assertFalse(c.home.handoverSync)
        c.handoverYes()
        advanceUntilIdle()
        assertEquals("sync left off", 0, turnOns)
        assertEquals(listOf(true), phone.yeses)
        // until the import is done the main app still sends it: said as what happens once it has moved
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = true), c.home.handover)
        phone.done = true
        c.onStart()
        advanceUntilIdle()
        assertEquals(HandoverOffer.SyncGap, c.home.handover)
        // the gap stays on Home until sync is turned on here, from the card
        c.handoverTurnOnSync()
        advanceUntilIdle()
        assertEquals(1, turnOns)
        assertNull(c.home.handover)
    }

    @Test fun aTurnOnThatFailsCountsAsDeclinedAndIsSaid() = runTest {
        turnOnFails = true
        val c = onHome()
        c.handoverYes()
        advanceUntilIdle()
        assertEquals(1, turnOns)
        assertEquals("the handover still goes ahead", listOf(true), phone.yeses)
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = true), c.home.handover)
        assertEquals(AppController.SYNC_FAILED, c.home.handoverNote)
    }

    @Test fun aMainAppThatDoesntSyncAsksNoSync() = runTest {
        phone.main = MainApp.Lookup.Answered(Handover.State(true, emptySet(), hasData = true, handedOver = false, syncOn = false))
        val c = onHome()
        assertEquals(HandoverOffer.Ask(askSync = false, mainSyncOn = false), c.home.handover)
        c.handoverYes()
        advanceUntilIdle()
        assertEquals(0, turnOns)
        phone.done = true
        c.onStart()
        advanceUntilIdle()
        assertNull("no gap: the account wasn't getting this phone's time before either", c.home.handover)
    }

    /** Review of the fixes, finding 3: Usage Access or notifications skipped here: the card says the import waits. */
    @Test fun afterTheYesWithoutUsageAccessTheCardSaysWhatItWaitsFor() = runTest {
        phone.ready = false
        phone.syncOn = true
        val c = onHome()
        c.handoverYes()
        advanceUntilIdle()
        assertEquals(HandoverOffer.Pending(waitingForAccess = true, syncOffAhead = false), c.home.handover)
    }

    /** Review of the fixes, finding 4: a card read that began before the yes and answers after it is dropped. */
    @Test fun anOlderCardReadNeverBringsTheQuestionBack() = runTest {
        val c = onHome()
        val gate = CompletableDeferred<Unit>()
        phone.gate = gate
        c.onStart() // Home read again: the card read waits on the main app
        runCurrent()
        c.handoverYes()
        advanceUntilIdle()
        val after = c.home.handover
        assertTrue(after is HandoverOffer.Pending)
        gate.complete(Unit) // the older read answers Ask now
        advanceUntilIdle()
        assertEquals(after, c.home.handover)
    }

    /**
     * #40 items 6 and 11: after an unlink the card said "Sync is off… Turn sync on to send it again" next to "You're
     * signed out on this phone". Signed out, the card shows only the sign-in prompt (its Sign in button), none of the
     * turn-on copy.
     */
    @Test fun signedOutTheCardShowsOnlyTheSignInPrompt() {
        assertEquals(listOf(AppController.SYNC_GAP, Everyday.PRIVACY), AppController.syncOfferText(HandoverOffer.SyncGap, signedOut = false))
        assertEquals(emptyList<String>(), AppController.syncOfferText(HandoverOffer.SyncGap, signedOut = true))
        val ahead = HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = true)
        assertEquals(listOf(AppController.SYNC_OFF_AHEAD, Everyday.PRIVACY), AppController.syncOfferText(ahead, signedOut = false))
        assertEquals(emptyList<String>(), AppController.syncOfferText(ahead, signedOut = true))
        assertEquals(emptyList<String>(), AppController.syncOfferText(HandoverOffer.Pending(false, false), signedOut = false))
    }
}
