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

    @Test fun recentsIsHiddenWhileAppLockIsOn() {
        assertTrue(AppLock.secureWindow(enabled = true, deviceSecure = true))
        assertFalse(AppLock.secureWindow(enabled = false, deviceSecure = true))
        assertFalse(AppLock.secureWindow(enabled = true, deviceSecure = false)) // it can't lock, so no point
    }
}
