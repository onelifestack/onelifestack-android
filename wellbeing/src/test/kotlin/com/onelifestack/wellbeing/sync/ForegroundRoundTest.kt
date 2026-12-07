package com.onelifestack.wellbeing.sync

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Device pass finding 7: opening the app with sync on starts one round (so an unlink elsewhere is seen without a local
 * change first), at most once per 5 minutes; with sync off, none.
 */
class ForegroundRoundTest {
    private var now = 1_000_000L
    private var syncOn = true
    private var kicks = 0
    private var queued = true
    private val f = ForegroundRound(now = { now }, syncOn = { syncOn }, kick = { kicks++; queued })

    @Test fun theFirstOpenWithSyncOnStartsARound() = runTest {
        f.cameToFront()
        assertEquals(1, kicks)
    }

    @Test fun atMostOneRoundPerFiveMinutes() = runTest {
        f.cameToFront()
        now += 4 * 60_000
        f.cameToFront()
        assertEquals(1, kicks)
        now += 60_000
        f.cameToFront()
        assertEquals(2, kicks)
    }

    @Test fun syncOffStartsNoneAndDoesntUseUpTheWindow() = runTest {
        syncOn = false
        f.cameToFront()
        assertEquals(0, kicks)
        syncOn = true
        now += 1_000
        f.cameToFront()
        assertEquals(1, kicks)
    }

    @Test fun aClockSetBackDoesntBlockRoundsForGood() = runTest {
        f.cameToFront()
        now -= 60 * 60_000
        f.cameToFront()
        assertEquals(2, kicks)
    }

    /** Review of #36, 5: a round already running ignores the request (KEEP): the window isn't spent, the next open asks. */
    @Test fun aRequestThatWasIgnoredDoesntSpendTheWindow() = runTest {
        queued = false
        f.cameToFront()
        assertEquals(1, kicks)
        queued = true
        now += 1_000
        f.cameToFront()
        assertEquals("asked again", 2, kicks)
        now += 1_000
        f.cameToFront()
        assertEquals("now spent", 2, kicks)
    }
}
