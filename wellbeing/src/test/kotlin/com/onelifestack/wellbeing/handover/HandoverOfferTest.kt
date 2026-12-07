package com.onelifestack.wellbeing.handover

import com.onelifestack.core.handover.Handover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Review #2: what the handover card on Home offers. With the main app syncing this phone and this app's sync off, the
 * card says so and offers sync, switched on by default; declined, Home says plainly that this phone's screen time no
 * longer reaches the account until sync is on here, once the import is done (before it, the main app still sends it).
 */
class HandoverOfferTest {
    private fun answered(syncOn: Boolean, hasData: Boolean = true, handedOver: Boolean = false) =
        MainApp.Lookup.Answered(Handover.State(remindersOn = !handedOver, reminderIds = emptySet(), hasData = hasData, handedOver = handedOver, syncOn = syncOn))

    private fun of(agreed: Boolean = false, done: Boolean = false, mainSynced: Boolean = false, syncOn: Boolean = false, ready: Boolean = true, lookup: MainApp.Lookup? = null) =
        HandoverOffer.of(agreed, done, mainSynced, syncOn, ready, lookup)

    @Test fun mainAppSyncOnAndThisAppsOffTheCardOffersSyncSwitchedOn() {
        val o = of(lookup = answered(syncOn = true))
        assertEquals(HandoverOffer.Ask(askSync = true, mainSyncOn = true), o)
        assertEquals("on by default", true, (o as HandoverOffer.Ask).syncDefault)
    }

    @Test fun thisAppAlreadySyncingNothingToOfferButTheHandoverItself() {
        assertEquals(HandoverOffer.Ask(askSync = false, mainSyncOn = true), of(syncOn = true, lookup = answered(syncOn = true)))
    }

    @Test fun mainAppNotSyncingNoSyncOffer() {
        assertEquals(HandoverOffer.Ask(askSync = false, mainSyncOn = false), of(lookup = answered(syncOn = false)))
    }

    @Test fun declinedTheGapIsSaidOnceTheImportIsDoneUntilSyncIsOn() {
        assertEquals(HandoverOffer.SyncGap, of(agreed = true, done = true, mainSynced = true))
        assertNull("sync turned on here: no gap", of(agreed = true, done = true, mainSynced = true, syncOn = true))
        assertNull("the main app didn't sync either: nothing lost", of(agreed = true, done = true))
    }

    /** Review of the fixes, finding 3: between the yes and the import nothing false is said. */
    @Test fun afterTheYesUntilTheImportItSaysWhatItWaitsFor() {
        assertEquals(HandoverOffer.Pending(waitingForAccess = true, syncOffAhead = true), of(agreed = true, mainSynced = true, ready = false))
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = false), of(agreed = true, mainSynced = true, syncOn = true))
    }

    @Test fun nothingToAskWithoutAMainAppWithData() {
        assertNull(of(lookup = MainApp.Lookup.Absent))
        assertNull(of(lookup = MainApp.Lookup.Unknown))
        assertNull(of(lookup = answered(syncOn = true, hasData = false)))
    }

    /** Handed over before this app's data was cleared: imported again without asking (review #5). */
    @Test fun alreadyHandedOverThereIsNotAskedAgain() {
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = false), of(syncOn = true, lookup = answered(syncOn = true, handedOver = true)))
        assertEquals(HandoverOffer.Pending(waitingForAccess = false, syncOffAhead = true), of(lookup = answered(syncOn = true, handedOver = true)))
    }
}
