package com.onelifestack.wellbeing.sync

import java.util.concurrent.atomic.AtomicLong

/**
 * The app came to the front (device pass finding 7): with sync on, one everyday round is asked for ([kick], the same
 * "sync soon" a local change uses), so an unlink elsewhere is seen when the app opens rather than after the next local
 * change. At most once per [gapMs] (5 minutes) in this process; with sync off nothing is asked and the window isn't
 * used up. A clock set back doesn't hold rounds off: an earlier time than the last counts as past the gap. [kick]
 * answers whether a round will start from now on; false (one already running ignored the request) leaves the window
 * unspent, so the next time the app comes to the front asks again (review of #36, 5).
 */
class ForegroundRound(
    private val now: () -> Long,
    private val syncOn: suspend () -> Boolean,
    private val kick: () -> Boolean,
    private val gapMs: Long = GAP_MS,
) {
    private val last = AtomicLong(NEVER)

    suspend fun cameToFront() {
        val t = now()
        val was = last.get()
        if (was != NEVER && t >= was && t - was < gapMs) return
        if (!syncOn()) return
        if (!last.compareAndSet(was, t)) return // another call took this window
        if (!kick()) last.compareAndSet(t, was) // ignored: not spent
    }

    companion object {
        const val GAP_MS = 5 * 60_000L
        private const val NEVER = Long.MIN_VALUE
    }
}
