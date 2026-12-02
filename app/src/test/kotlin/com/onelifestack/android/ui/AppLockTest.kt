package com.onelifestack.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {
    @Test fun offOrNoScreenLockNeverAsks() {
        assertFalse(AppLock.needsUnlock(enabled = false, deviceSecure = true, unlockedAt = null, stoppedAt = null, now = 0))
        assertFalse(AppLock.needsUnlock(enabled = true, deviceSecure = false, unlockedAt = null, stoppedAt = null, now = 0))
    }

    @Test fun onAsksOnOpenThenOnlyAfterAMinuteAway() {
        assertTrue(AppLock.needsUnlock(true, true, unlockedAt = null, stoppedAt = null, now = 1_000))
        // a file picker or the lock screen: away for seconds
        assertFalse(AppLock.needsUnlock(true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 20_000))
        assertTrue(AppLock.needsUnlock(true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 65_000))
        // still in front since the unlock
        assertFalse(AppLock.needsUnlock(true, true, unlockedAt = 70_000, stoppedAt = 5_000, now = 500_000))
    }

    // ---- PR #19 review, minor 7: nothing shows before the setting is read; Recents shows nothing while it's on ----

    @Test fun theAppOpensCoveredUntilTheSettingIsRead() {
        assertEquals(AppLock.Gate.CHECKING, AppLock.Gate.FIRST)
        // a fresh start on a phone with a screen lock: covered until the Keystore read says on or off
        val start = AppLock.onStart(AppLock.Gate.FIRST, known = null, deviceSecure = true, unlockedAt = null, stoppedAt = null, now = 1_000)
        assertEquals(AppLock.Gate.CHECKING, start)
        assertEquals(AppLock.Gate.LOCKED, AppLock.afterRead(start, enabled = true, deviceSecure = true, unlockedAt = null, stoppedAt = null, now = 1_100))
        assertEquals(AppLock.Gate.OPEN, AppLock.afterRead(start, enabled = false, deviceSecure = true, unlockedAt = null, stoppedAt = null, now = 1_100))
    }

    @Test fun noCoverWhenItCouldNeverLock() {
        // no screen lock: it can never ask, so nothing to wait for
        assertEquals(AppLock.Gate.OPEN, AppLock.onStart(AppLock.Gate.FIRST, null, deviceSecure = false, unlockedAt = null, stoppedAt = null, now = 0))
        // lock on, back from a file picker after seconds: shown at once
        assertEquals(AppLock.Gate.OPEN, AppLock.onStart(AppLock.Gate.OPEN, true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 20_000))
        // away for a minute: covered again until the read
        assertEquals(AppLock.Gate.CHECKING, AppLock.onStart(AppLock.Gate.OPEN, true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 65_000))
        // still locked stays locked
        assertEquals(AppLock.Gate.LOCKED, AppLock.onStart(AppLock.Gate.LOCKED, true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 20_000))
    }

    @Test fun lockKnownOffNeverCoversTheAppOnReturn() {
        // App lock off: never unlocked, so unlockedAt stays null; back from a picker or another app must not swap the
        // screens out (that would drop the editor's and Settings' unsaved fields)
        assertEquals(AppLock.Gate.OPEN, AppLock.onStart(AppLock.Gate.OPEN, known = false, deviceSecure = true, unlockedAt = null, stoppedAt = 5_000, now = 8_000))
        assertEquals(AppLock.Gate.OPEN, AppLock.onStart(AppLock.Gate.FIRST, known = false, deviceSecure = true, unlockedAt = null, stoppedAt = null, now = 0))
        // not read yet in this process: covered until it is
        assertEquals(AppLock.Gate.CHECKING, AppLock.onStart(AppLock.Gate.FIRST, known = null, deviceSecure = true, unlockedAt = null, stoppedAt = null, now = 0))
        // known on: covered when it has to ask
        assertEquals(AppLock.Gate.CHECKING, AppLock.onStart(AppLock.Gate.OPEN, known = true, deviceSecure = true, unlockedAt = 1_000, stoppedAt = 5_000, now = 65_000))
    }

    /**
     * PR #21 review, minor 2: locked, the screen-lock confirm covers the activity, so onStop stamps `stoppedAt`. If the
     * activity is then recreated (not a config change) within a minute, its gate starts fresh and the "away for a
     * minute" rule alone would open it. The ViewModel's "locked, waiting for confirm" flag keeps it locked.
     */
    @Test fun aRecreatedActivityWhileWaitingForTheConfirmStaysLocked() {
        val unlockedAt = 1_000L
        val stoppedAt = 70_000L // the confirm screen came up over the locked page
        val now = 75_000L // the activity is recreated 5 s later
        // without the flag (what the old code did): opened unlocked
        assertEquals(AppLock.Gate.OPEN, AppLock.onStart(AppLock.Gate.FIRST, true, true, unlockedAt, stoppedAt, now, waitingForConfirm = false))
        // with it: locked at once, and the read keeps it locked
        val start = AppLock.onStart(AppLock.Gate.FIRST, true, true, unlockedAt, stoppedAt, now, waitingForConfirm = true)
        assertEquals(AppLock.Gate.LOCKED, start)
        assertEquals(AppLock.Gate.LOCKED, AppLock.afterRead(start, true, true, unlockedAt, stoppedAt, now, waitingForConfirm = true))
        // not read yet in this process either: still locked, never a blank cover that the read could open
        assertEquals(AppLock.Gate.LOCKED, AppLock.onStart(AppLock.Gate.FIRST, null, true, unlockedAt, stoppedAt, now, waitingForConfirm = true))
        // the lock turned off or the screen lock removed meanwhile: nothing to wait for
        assertEquals(AppLock.Gate.OPEN, AppLock.afterRead(start, enabled = false, deviceSecure = true, unlockedAt, stoppedAt, now, waitingForConfirm = true))
        assertEquals(AppLock.Gate.OPEN, AppLock.afterRead(start, enabled = true, deviceSecure = false, unlockedAt, stoppedAt, now, waitingForConfirm = true))
        // which gate leaves the flag set: any but open
        assertTrue(AppLock.waiting(AppLock.Gate.LOCKED))
        assertTrue(AppLock.waiting(AppLock.Gate.CHECKING))
        assertFalse(AppLock.waiting(AppLock.Gate.OPEN))
    }

    /** The same, recreated during the read after a minute away (covered, not locked yet): it doesn't open either. */
    @Test fun aRecreatedActivityDuringTheReadAfterAMinuteAwayStaysCovered() {
        val covered = AppLock.onStart(AppLock.Gate.OPEN, true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 65_000)
        assertEquals(AppLock.Gate.CHECKING, covered)
        val waiting = AppLock.waiting(covered)
        // recreated: onStop stamped stoppedAt a moment ago, so the minute rule alone would open it
        val again = AppLock.onStart(AppLock.Gate.FIRST, true, true, unlockedAt = 1_000, stoppedAt = 65_100, now = 65_200, waitingForConfirm = waiting)
        assertEquals(AppLock.Gate.LOCKED, AppLock.afterRead(again, true, true, unlockedAt = 1_000, stoppedAt = 65_100, now = 65_300, waitingForConfirm = waiting))
        // a fresh start with the setting off: covered for the read, then open
        val fresh = AppLock.onStart(AppLock.Gate.FIRST, null, true, unlockedAt = null, stoppedAt = null, now = 0)
        assertEquals(AppLock.Gate.OPEN, AppLock.afterRead(fresh, false, true, null, null, 10, waitingForConfirm = AppLock.waiting(fresh)))
    }

    @Test fun recentsIsHiddenWhileAppLockIsOn() {
        assertTrue(AppLock.secureWindow(enabled = true, deviceSecure = true))
        assertFalse(AppLock.secureWindow(enabled = false, deviceSecure = true))
        assertFalse(AppLock.secureWindow(enabled = true, deviceSecure = false)) // it can't lock, so no point
    }
}
