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

    /**
     * What the window shows: [CHECKING] a blank cover while the setting is read (the Keystore, off the main thread),
     * [LOCKED] the locked page, [OPEN] the app. It starts covered, so the app never shows before the read says.
     */
    enum class Gate {
        CHECKING, LOCKED, OPEN;

        companion object {
            val FIRST = CHECKING
        }
    }

    /**
     * On start, before the read: [known] is the setting as last read or set in this process (null: not yet). Known
     * off never covers (the screens stay, with their unsaved fields); otherwise covered when the app would have to ask
     * if the lock were on. Locked stays locked.
     */
    fun onStart(current: Gate, known: Boolean?, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long): Gate = when {
        current == Gate.LOCKED -> Gate.LOCKED
        known == false -> Gate.OPEN
        needsUnlock(true, deviceSecure, unlockedAt, stoppedAt, now) -> Gate.CHECKING
        else -> Gate.OPEN
    }

    /** After the read: locked when it must ask now; otherwise open (a locked one stays locked until unlocked). */
    fun afterRead(current: Gate, enabled: Boolean, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long): Gate = when {
        needsUnlock(enabled, deviceSecure, unlockedAt, stoppedAt, now) -> Gate.LOCKED
        current == Gate.LOCKED && enabled && deviceSecure -> Gate.LOCKED
        else -> Gate.OPEN
    }

    /** FLAG_SECURE while App lock is on (and can lock): Recents and screenshots show nothing of the app. */
    fun secureWindow(enabled: Boolean, deviceSecure: Boolean) = enabled && deviceSecure
}
