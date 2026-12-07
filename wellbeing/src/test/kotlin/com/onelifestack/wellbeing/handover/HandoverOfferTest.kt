package com.onelifestack.wellbeing.handover

import com.onelifestack.core.handover.Handover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Review #2: what the handover card on Home offers. With the main app syncing this phone and this app's sync off, the
 * card says so and offers sync, switched on by default; declined, Home says plainly that this phone's screen time no
 * longer reaches the account until sync is on here.
 */
class HandoverOfferTest {
    private fun answered(syncOn: Boolean, hasData: Boolean = true, handedOver: Boolean = false) =
        MainApp.Lookup.Answered(Handover.State(remindersOn = !handedOver, reminderIds = emptySet(), hasData = hasData, handedOver = handedOver, syncOn = syncOn))

    @Test fun mainAppSyncOnAndThisAppsOffTheCardOffersSyncSwitchedOn() {
        val o = HandoverOffer.of(agreed = false, mainSynced = false, wellbeingSyncOn = false, lookup = answered(syncOn = true))
        assertEquals(HandoverOffer.Ask(askSync = true, mainSyncOn = true), o)
        assertEquals("on by default", true, (o as HandoverOffer.Ask).syncDefault)
    }

    @Test fun thisAppAlreadySyncingNothingToOfferButTheHandoverItself() {
        assertEquals(
            HandoverOffer.Ask(askSync = false, mainSyncOn = true),
            HandoverOffer.of(agreed = false, mainSynced = false, wellbeingSyncOn = true, lookup = answered(syncOn = true)),
        )
    }

    @Test fun mainAppNotSyncingNoSyncOffer() {
        assertEquals(
            HandoverOffer.Ask(askSync = false, mainSyncOn = false),
            HandoverOffer.of(agreed = false, mainSynced = false, wellbeingSyncOn = false, lookup = answered(syncOn = false)),
        )
    }

    @Test fun declinedAfterTheYesHomeSaysTheGapUntilSyncIsOn() {
        assertEquals(HandoverOffer.SyncGap, HandoverOffer.of(agreed = true, mainSynced = true, wellbeingSyncOn = false, lookup = null))
        assertNull("sync turned on here: no gap", HandoverOffer.of(agreed = true, mainSynced = true, wellbeingSyncOn = true, lookup = null))
        assertNull("the main app didn't sync either: nothing lost", HandoverOffer.of(agreed = true, mainSynced = false, wellbeingSyncOn = false, lookup = null))
    }

    @Test fun nothingToAskWithoutAMainAppWithData() {
        assertNull(HandoverOffer.of(false, false, false, MainApp.Lookup.Absent))
        assertNull(HandoverOffer.of(false, false, false, MainApp.Lookup.Unknown))
        assertNull(HandoverOffer.of(false, false, false, answered(syncOn = true, hasData = false)))
    }

    /** Handed over before this app's data was cleared: imported again without asking (review #5), the gap still said. */
    @Test fun alreadyHandedOverThereIsNotAskedAgain() {
        assertNull(HandoverOffer.of(false, false, true, answered(syncOn = true, handedOver = true)))
        assertEquals(HandoverOffer.SyncGap, HandoverOffer.of(false, false, false, answered(syncOn = true, handedOver = true)))
    }
}
