package com.onelifestack.wellbeing.usage

/**
 * Screen time on this phone (plan 4 phase 3), as pure Kotlin: the Android pieces ([UsageSource]'s
 * UsageStatsManager reader, the Room store, the WorkManager job) only feed and keep it.
 */
data class UsageEvent(val time: Long, val type: Type, val pkg: String = "", val cls: String = "") {
    enum class Type {
        /** An activity of [pkg] came to the front (UsageEvents ACTIVITY_RESUMED / MOVE_TO_FOREGROUND). */
        RESUMED,

        /** An activity of [pkg] left the front (ACTIVITY_PAUSED / MOVE_TO_BACKGROUND, ACTIVITY_STOPPED). */
        PAUSED,

        /** The screen turned on (SCREEN_INTERACTIVE, API 28+): a pickup. */
        SCREEN_ON,

        /** The screen turned off (SCREEN_NON_INTERACTIVE, API 28+). */
        SCREEN_OFF,

        /** The phone shut down (DEVICE_SHUTDOWN, API 29+). */
        SHUTDOWN,

        /** The phone started (DEVICE_STARTUP, API 29+). Some report the last run's [SHUTDOWN] just before it. */
        STARTUP,
    }
}

/** UsageEvents.Event type codes → [UsageEvent.Type] (the values, so they read on every API level). */
object UsageEventCodes {
    fun of(code: Int): UsageEvent.Type? = when (code) {
        1 -> UsageEvent.Type.RESUMED // ACTIVITY_RESUMED = MOVE_TO_FOREGROUND
        2 -> UsageEvent.Type.PAUSED // ACTIVITY_PAUSED = MOVE_TO_BACKGROUND
        // ACTIVITY_STOPPED (23) is not read: it comes after the PAUSED of the same screen, often after the next
        // screen of the same app (even of the same class) resumed, where it would end a session still going
        15 -> UsageEvent.Type.SCREEN_ON // SCREEN_INTERACTIVE (28+)
        16 -> UsageEvent.Type.SCREEN_OFF // SCREEN_NON_INTERACTIVE (28+)
        26 -> UsageEvent.Type.SHUTDOWN // DEVICE_SHUTDOWN (29+)
        27 -> UsageEvent.Type.STARTUP // DEVICE_STARTUP (29+)
        else -> null
    }
}

/** Where the events come from: UsageStatsManager on the phone, recorded sequences in the tests. */
interface UsageSource {
    /** Usage Access is on now. Off, the system may answer reads with nothing at all, which is not "no use". */
    fun hasAccess(): Boolean

    /** The phone reports screen on/off (API 28+); below that pickups are unknown, not zero. */
    val screenEvents: Boolean

    /** Events with [from] ≤ time < [to], in time order. */
    fun events(from: Long, to: Long): List<UsageEvent>
}

/** `device_meta.tracking` (contract/RECORDS.md). */
enum class Tracking(val wire: String) { OK("ok"), NO_ACCESS("no_access"), NONE("none") }

/** A finished stretch of one app in front: `session` (RECORDS.md) without its ids. */
data class Span(val appId: String, val start: Long, val end: Long) {
    init {
        require(end > start) { "empty span" }
    }
}
