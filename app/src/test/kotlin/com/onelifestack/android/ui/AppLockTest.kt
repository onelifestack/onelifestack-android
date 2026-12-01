package com.onelifestack.android.ui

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
}
