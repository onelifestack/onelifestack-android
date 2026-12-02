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
     * [held]: the gate the ViewModel kept from the activity before this one (PR #21 review, minor 2). An activity
     * recreated while the screen-lock confirm covered it, or during the read, has a `stoppedAt` only seconds old, so
     * the "away for a minute" rule alone would open it. Held locked stays locked (the confirm already asked; its result
     * comes back here); held covered stays covered until the read, which then locks and asks if the setting is on.
     */
    fun onStart(
        current: Gate, known: Boolean?, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long,
        held: Gate = Gate.OPEN,
    ): Gate = when {
        current == Gate.LOCKED || held == Gate.LOCKED -> Gate.LOCKED
        known == false -> Gate.OPEN
        held == Gate.CHECKING -> Gate.CHECKING
        needsUnlock(true, deviceSecure, unlockedAt, stoppedAt, now) -> Gate.CHECKING
        else -> Gate.OPEN
    }

    /**
     * After the read: locked when it must ask now; otherwise open (a locked one stays locked until unlocked). A gate
     * [held] from a recreated activity (locked or covered) locks too while the setting is on.
     */
    fun afterRead(
        current: Gate, enabled: Boolean, deviceSecure: Boolean, unlockedAt: Long?, stoppedAt: Long?, now: Long,
        held: Gate = Gate.OPEN,
    ): Gate = when {
        needsUnlock(enabled, deviceSecure, unlockedAt, stoppedAt, now) -> Gate.LOCKED
        (current == Gate.LOCKED || held != Gate.OPEN) && enabled && deviceSecure -> Gate.LOCKED
        else -> Gate.OPEN
    }

    /** FLAG_SECURE while App lock is on (and can lock): Recents and screenshots show nothing of the app. */
    fun secureWindow(enabled: Boolean, deviceSecure: Boolean) = enabled && deviceSecure
}
