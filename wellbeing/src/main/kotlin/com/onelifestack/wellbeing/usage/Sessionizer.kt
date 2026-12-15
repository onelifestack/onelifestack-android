package com.onelifestack.wellbeing.usage

/**
 * What the reader carries from one read to the next (kept in the store with the rows it led to).
 *
 * @property version bumped by every stored read; a read is stored only over the version it started from, so two
 *   readers racing can't both add the same minutes.
 * @property eventsFrom the next read asks for events from here: just after the last event processed. Events the
 *   system had not shown yet at the last read (it flushes them late) are still picked up.
 * @property readUntil the end of the last read that had Usage Access (`device_meta.usageUntil`): the phone was on
 *   then. Null before the first one.
 * @property front the app in front, if any, as far as the events tell.
 * @property openStart when [front]'s current session started; null while the screen is off.
 * @property pausedAt [front] left the front then; it closes there unless it comes back within [Sessionizer.MERGE_MS]
 *   (moving between two screens of one app is a pause and a resume).
 */
data class TrackerState(
    val version: Long = 0,
    val eventsFrom: Long,
    val readUntil: Long? = null,
    val front: String? = null,
    val openStart: Long? = null,
    val pausedAt: Long? = null,
    val screenOn: Boolean = true,
    val tracking: Tracking = Tracking.OK,
    val zones: ZoneLog,
    /** The activity (class) of [front] that is in front: only its own pause counts. */
    val frontClass: String? = null,
    /** When [front] last resumed. */
    val resumedAt: Long? = null,
) {
    /** The session still running at [now], if any: shown live, stored only once it ends. */
    fun open(now: Long): Span? {
        val app = front ?: return null
        val s = openStart ?: return null
        val e = pausedAt ?: now
        return if (e > s) Span(app, s, e) else null
    }
}

/**
 * Foreground events → finished per-app sessions. Rules:
 * - an app's session runs from its RESUMED until it pauses (and doesn't come back within [MERGE_MS]), another app
 *   comes to the front, the screen turns off, or the phone shuts down;
 * - the screen turning on doesn't start one (a glance at the lock screen isn't app time): the next RESUMED does;
 * - a PAUSED of an app that isn't in front is late noise (an app's STOPPED can land after the next app's RESUMED);
 * - [ignored] apps (the launcher, the system UI) count as nothing in front;
 * - a phone that restarted since the last known moment ([bootAt] after it) ends any open session at that moment, never
 *   later: what happened between it and the shutdown is unknown, and inventing it would be worse.
 */
object Sessionizer {
    const val MERGE_MS = 5_000L

    /** The screensaver comes to the front as an app's activity (a TV left alone, a phone charging): nobody is using it. */
    const val SCREENSAVER = "android.service.dreams.DreamActivity"

    class Out(val closed: List<Span>, val screenOns: List<Long>, val state: TrackerState)

    fun run(st: TrackerState, events: List<UsageEvent>, now: Long, bootAt: Long, ignored: Set<String> = emptySet()): Out {
        var front = st.front
        var start = st.openStart
        var paused = st.pausedAt
        var screenOn = st.screenOn
        var frontClass = st.frontClass
        var resumedAt = st.resumedAt
        val closed = mutableListOf<Span>()
        val ons = mutableListOf<Long>()
        // the last moment the phone is known to have been on
        var alive = maxOf(st.readUntil ?: Long.MIN_VALUE, st.eventsFrom - 1)
        var booted = bootAt <= alive
        var lastEvent: Long? = null

        fun close(at: Long) {
            val app = front
            val s = start
            if (app != null && s != null && at > s) closed += Span(app, s, at)
            start = null
        }

        // nothing in front any more: the session ends at the pause, if one is pending, else at [at]
        fun clear(at: Long) {
            close(paused ?: at)
            front = null
            paused = null
            frontClass = null
            resumedAt = null
        }

        fun settle(t: Long) {
            val p = paused
            if (p != null && t - p > MERGE_MS) clear(p)
        }

        fun rebooted() {
            clear(paused ?: alive)
            screenOn = true
            booted = true
        }

        for (e in events.sortedBy { it.time }) {
            if (!booted && e.time >= bootAt) rebooted()
            settle(e.time)
            val t = e.time
            when (e.type) {
                UsageEvent.Type.RESUMED -> when {
                    e.pkg in ignored || e.cls == SCREENSAVER -> clear(t)
                    e.pkg == front -> {
                        paused = null // back within the merge window: one session
                        frontClass = e.cls
                        resumedAt = t
                        if (start == null && screenOn) start = t
                    }
                    else -> {
                        clear(t)
                        front = e.pkg
                        frontClass = e.cls
                        resumedAt = t
                        start = if (screenOn) t else null
                    }
                }
                // only the screen in front pausing counts: Android 10+ reports the previous screen's STOPPED after
                // the next screen of the same app resumed
                UsageEvent.Type.PAUSED ->
                    if (e.pkg == front && paused == null && (e.cls.isEmpty() || frontClass.isNullOrEmpty() || e.cls == frontClass)) paused = t
                UsageEvent.Type.SCREEN_OFF -> {
                    clear(t)
                    screenOn = false
                }
                UsageEvent.Type.SCREEN_ON -> {
                    screenOn = true
                    ons += t
                    // resumed a moment before the screen reported on (no lock screen): it's in use from now
                    val r = resumedAt
                    if (front != null && start == null && paused == null && r != null && t - r <= MERGE_MS) start = t
                }
                UsageEvent.Type.SHUTDOWN -> {
                    clear(t)
                    screenOn = false
                }
                // a start can come after "screen on" and the last run's shutdown, all at once: from here an app in
                // front is in use, as after any restart ([rebooted])
                UsageEvent.Type.STARTUP -> {
                    clear(t)
                    screenOn = true
                }
            }
            alive = maxOf(alive, t)
            lastEvent = t
        }
        if (!booted && now >= bootAt) rebooted()
        settle(now)
        val next = st.copy(
            eventsFrom = lastEvent?.let { it + 1 } ?: st.eventsFrom,
            readUntil = now,
            front = front,
            openStart = start,
            pausedAt = paused,
            screenOn = screenOn,
            frontClass = frontClass,
            resumedAt = resumedAt,
        )
        return Out(closed, ons, next)
    }
}
