package com.onelifestack.core.contract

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
