package com.onelifestack.android.usage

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

/** `app_meta` categories (RECORDS.md). */
object Categories {
    val ALL = listOf("Social", "Video", "Work", "Games", "Browsing", "Music", "Travel", "Other")

    /** A small built-in map of common apps (spec 5.3); anything else is Other until the person recategorises it. */
    private val MAP = mapOf(
        // Social
        "com.whatsapp" to "Social", "com.whatsapp.w4b" to "Social", "com.instagram.android" to "Social",
        "com.facebook.katana" to "Social", "com.facebook.lite" to "Social", "com.facebook.orca" to "Social",
        "com.twitter.android" to "Social", "com.snapchat.android" to "Social", "org.telegram.messenger" to "Social",
        "com.reddit.frontpage" to "Social", "com.linkedin.android" to "Social", "com.discord" to "Social",
        "org.thoughtcrime.securesms" to "Social", "com.pinterest" to "Social", "com.zhiliaoapp.musically" to "Social",
        "com.google.android.apps.messaging" to "Social", "com.samsung.android.messaging" to "Social",
        "com.instagram.barcelona" to "Social", "com.bsky.app" to "Social",
        // Video
        "com.google.android.youtube" to "Video", "com.netflix.mediaclient" to "Video",
        "com.amazon.avod.thirdpartyclient" to "Video", "in.startv.hotstar" to "Video", "com.jio.media.ondemand" to "Video",
        "tv.twitch.android.app" to "Video", "com.disney.disneyplus" to "Video", "com.google.android.apps.youtube.kids" to "Video",
        "com.mxtech.videoplayer.ad" to "Video", "com.graymatrix.did" to "Video",
        // Work
        "com.google.android.gm" to "Work", "com.microsoft.office.outlook" to "Work", "com.slack" to "Work",
        "com.microsoft.teams" to "Work", "us.zoom.videomeetings" to "Work", "com.google.android.apps.docs" to "Work",
        "com.google.android.apps.docs.editors.docs" to "Work", "com.google.android.apps.docs.editors.sheets" to "Work",
        "com.google.android.calendar" to "Work", "com.notion.id" to "Work", "com.google.android.keep" to "Work",
        "com.microsoft.office.officehubrow" to "Work", "com.google.android.apps.meetings" to "Work",
        "com.todoist" to "Work", "com.atlassian.android.jira.core" to "Work", "com.github.android" to "Work",
        // Games
        "com.supercell.clashofclans" to "Games", "com.supercell.clashroyale" to "Games", "com.king.candycrushsaga" to "Games",
        "com.tencent.ig" to "Games", "com.pubg.imobile" to "Games", "com.dts.freefireth" to "Games",
        "com.mojang.minecraftpe" to "Games", "com.roblox.client" to "Games", "com.activision.callofduty.shooter" to "Games",
        "com.innersloth.spacemafia" to "Games", "com.ludo.king" to "Games", "com.chess" to "Games",
        // Browsing
        "com.android.chrome" to "Browsing", "org.mozilla.firefox" to "Browsing", "com.brave.browser" to "Browsing",
        "com.microsoft.emmx" to "Browsing", "com.opera.browser" to "Browsing", "com.sec.android.app.sbrowser" to "Browsing",
        "com.duckduckgo.mobile.android" to "Browsing", "com.google.android.googlequicksearchbox" to "Browsing",
        // Music
        "com.spotify.music" to "Music", "com.google.android.apps.youtube.music" to "Music", "com.jio.media.jiobeats" to "Music",
        "com.gaana" to "Music", "com.amazon.mp3" to "Music", "com.apple.android.music" to "Music",
        "com.soundcloud.android" to "Music", "com.bsbportal.music" to "Music",
        // Travel
        "com.google.android.apps.maps" to "Travel", "com.ubercab" to "Travel", "com.olacabs.customer" to "Travel",
        "com.makemytrip" to "Travel", "com.airbnb.android" to "Travel", "com.booking" to "Travel",
        "in.redbus.android" to "Travel", "com.rapido.passenger" to "Travel", "com.ixigo.train.ixitrain" to "Travel",
        "cris.org.in.prs.ima" to "Travel", "com.waze" to "Travel",
    )

    fun of(appId: String): String = MAP[appId] ?: "Other"
}
