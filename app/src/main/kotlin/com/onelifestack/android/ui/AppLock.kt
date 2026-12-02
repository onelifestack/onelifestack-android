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
     *
     * [waitingForConfirm]: the ViewModel's "locked, waiting for the screen-lock confirm" ([waiting]). It outlives the
     * activity, so one recreated while the confirm covered it (its `stoppedAt` only seconds old) starts locked too,
     * never opened by the "away for a minute" rule.
     */
    fun onStart(
        current: Gate, known: Boolean?, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long,
        waitingForConfirm: Boolean = false,
    ): Gate = when {
        current == Gate.LOCKED || waitingForConfirm -> Gate.LOCKED
        known == false -> Gate.OPEN
        needsUnlock(true, deviceSecure, unlockedAt, stoppedAt, now) -> Gate.CHECKING
        else -> Gate.OPEN
    }

    /** After the read: locked when it must ask now; otherwise open (a locked one stays locked until unlocked). */
    fun afterRead(
        current: Gate, enabled: Boolean, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long,
        waitingForConfirm: Boolean = false,
    ): Gate = when {
        needsUnlock(enabled, deviceSecure, unlockedAt, stoppedAt, now) -> Gate.LOCKED
        (current == Gate.LOCKED || waitingForConfirm) && enabled && deviceSecure -> Gate.LOCKED
        else -> Gate.OPEN
    }

    /**
     * The ViewModel's flag for [gate]: set while not open (locked until the confirm comes back OK, or covered while the
     * read decides, which only happens when it would lock if the setting is on), cleared once open. A recreate during
     * the read therefore can't open it either; a setting read as off still opens ([afterRead]).
     */
    fun waiting(gate: Gate) = gate != Gate.OPEN

    /** FLAG_SECURE while App lock is on (and can lock): Recents and screenshots show nothing of the app. */
    fun secureWindow(enabled: Boolean, deviceSecure: Boolean) = enabled && deviceSecure
}
