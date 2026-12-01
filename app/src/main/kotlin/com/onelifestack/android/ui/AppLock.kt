package com.onelifestack.android.ui

/**
 * Settings → App lock: OneLifeStack asks for this phone's own screen lock (PIN, pattern, password or the biometrics
 * set up for it) through the system's confirm-credential screen, so no biometric library or permission is needed.
 * The app locks again only after it has been away for [AWAY_MS]: a file picker or the lock screen itself coming and
 * going doesn't ask twice.
 */
object AppLock {
    const val KEY = "app_lock"
    const val AWAY_MS = 60_000L

    /** Ask now? [unlockedAt]: the last unlock this process saw (null: none); [stoppedAt]: when the app last left. */
    fun needsUnlock(enabled: Boolean, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long): Boolean {
        if (!enabled || !deviceSecure) return false
        if (unlockedAt == null) return true
        return stoppedAt != null && stoppedAt >= unlockedAt && now - stoppedAt >= AWAY_MS
    }
}
