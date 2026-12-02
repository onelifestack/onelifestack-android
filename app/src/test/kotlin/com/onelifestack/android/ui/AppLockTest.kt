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
     * A new activity's start as MainActivity runs it: [AppLock.onStart] from the gate the ViewModel [held], then the
     * read ([AppLock.afterRead], the ViewModel now holding the first gate). The gate it ends on, and whether it opens
     * the confirm (it does when it locks now, not when it was already locked).
     */
    private fun recreated(held: AppLock.Gate, known: Boolean?, enabled: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long): Pair<AppLock.Gate, Boolean> {
        val first = AppLock.onStart(AppLock.Gate.FIRST, known, true, unlockedAt, stoppedAt, now, held)
        val after = AppLock.afterRead(first, enabled, true, unlockedAt, stoppedAt, now + 50, held = first)
        return after to (after == AppLock.Gate.LOCKED && first != AppLock.Gate.LOCKED)
    }

    /**
     * PR #21 review, minor 2: locked, the screen-lock confirm covers the activity, so onStop stamps `stoppedAt`. If the
     * activity is then recreated within the minute (a rotation or theme change under the confirm), a fresh gate plus
     * the "away for a minute" rule would open it. The gate the ViewModel held keeps it locked.
     */
    @Test fun aRecreatedActivityWhileTheConfirmIsUpStaysLocked() {
        val unlockedAt = 1_000L
        val stoppedAt = 70_000L // the confirm screen came up over the locked page
        val now = 75_000L // the activity is recreated 5 s later
        // nothing held (what the old code did): opened unlocked
        assertEquals(AppLock.Gate.OPEN to false, recreated(AppLock.Gate.OPEN, true, true, unlockedAt, stoppedAt, now))
        // held locked: locked, and no second confirm (the first one's result comes back to the new activity)
        assertEquals(AppLock.Gate.LOCKED to false, recreated(AppLock.Gate.LOCKED, true, true, unlockedAt, stoppedAt, now))
        assertEquals(AppLock.Gate.LOCKED to false, recreated(AppLock.Gate.LOCKED, null, true, unlockedAt, stoppedAt, now))
        // the lock turned off or the screen lock removed meanwhile: nothing to wait for
        val start = AppLock.onStart(AppLock.Gate.FIRST, true, true, unlockedAt, stoppedAt, now, held = AppLock.Gate.LOCKED)
        assertEquals(AppLock.Gate.OPEN, AppLock.afterRead(start, enabled = false, deviceSecure = true, unlockedAt, stoppedAt, now, held = start))
        assertEquals(AppLock.Gate.OPEN, AppLock.afterRead(start, enabled = true, deviceSecure = false, unlockedAt, stoppedAt, now, held = start))
    }

    /**
     * Recreated during the read after a minute away (covered, not locked yet): stays covered, then locks and opens the
     * confirm itself (review of this fix, low 2: not a locked page with no prompt).
     */
    @Test fun aRecreatedActivityDuringTheReadAfterAMinuteAwayLocksAndAsks() {
        val covered = AppLock.onStart(AppLock.Gate.OPEN, true, true, unlockedAt = 1_000, stoppedAt = 5_000, now = 65_000)
        assertEquals(AppLock.Gate.CHECKING, covered)
        // onStop stamped stoppedAt a moment ago, so the minute rule alone would open it
        assertEquals(AppLock.Gate.CHECKING, AppLock.onStart(AppLock.Gate.FIRST, true, true, 1_000, 65_100, 65_200, held = covered))
        assertEquals(AppLock.Gate.LOCKED to true, recreated(covered, true, true, unlockedAt = 1_000, stoppedAt = 65_100, now = 65_200))
        // a fresh start not read yet, recreated during the read, the setting off: covered (no locked page), then open
        val fresh = AppLock.onStart(AppLock.Gate.FIRST, null, true, unlockedAt = null, stoppedAt = null, now = 0)
        assertEquals(AppLock.Gate.CHECKING, AppLock.onStart(AppLock.Gate.FIRST, null, true, null, 100, 200, held = fresh))
        assertEquals(AppLock.Gate.OPEN to false, recreated(fresh, null, false, unlockedAt = null, stoppedAt = 100, now = 200))
    }

    @Test fun recentsIsHiddenWhileAppLockIsOn() {
        assertTrue(AppLock.secureWindow(enabled = true, deviceSecure = true))
        assertFalse(AppLock.secureWindow(enabled = false, deviceSecure = true))
        assertFalse(AppLock.secureWindow(enabled = true, deviceSecure = false)) // it can't lock, so no point
    }
}
