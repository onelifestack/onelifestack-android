package com.onelifestack.android.usage

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Process
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap

/** [UsageSource] over UsageStatsManager. */
class AndroidUsageSource(private val context: Context) : UsageSource {
    private val usm = context.getSystemService(UsageStatsManager::class.java)

    /** AppOps, not the permission check: Usage Access is an app-op the person turns on in settings. */
    override fun hasAccess(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return when (mode) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT ->
                context.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
            else -> false
        }
    }

    override val screenEvents: Boolean get() = Build.VERSION.SDK_INT >= 28

    override fun events(from: Long, to: Long): List<UsageEvent> {
        if (to <= from) return emptyList()
        val out = ArrayList<UsageEvent>()
        val events = try {
            usm?.queryEvents(from, to) ?: return emptyList()
        } catch (e: SecurityException) { // revoked between the check and the read: the reader checks again
            return emptyList()
        }
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val type = map(e.eventType) ?: continue
            out += UsageEvent(e.timeStamp, type, e.packageName.orEmpty(), e.className.orEmpty())
        }
        return out
    }

    private fun map(t: Int): UsageEvent.Type? = when (t) {
        UsageEvents.Event.ACTIVITY_RESUMED -> UsageEvent.Type.RESUMED // = MOVE_TO_FOREGROUND (1)
        UsageEvents.Event.ACTIVITY_PAUSED -> UsageEvent.Type.PAUSED // = MOVE_TO_BACKGROUND (2)
        ACTIVITY_STOPPED -> UsageEvent.Type.PAUSED
        SCREEN_INTERACTIVE -> UsageEvent.Type.SCREEN_ON
        SCREEN_NON_INTERACTIVE -> UsageEvent.Type.SCREEN_OFF
        DEVICE_SHUTDOWN -> UsageEvent.Type.SHUTDOWN
        else -> null
    }

    private companion object {
        // the constants' values, so they read on every API level (added in 28 and 29)
        const val SCREEN_INTERACTIVE = 15
        const val SCREEN_NON_INTERACTIVE = 16
        const val ACTIVITY_STOPPED = 23
        const val DEVICE_SHUTDOWN = 26
    }
}

/** Names and icons of apps on this phone. Icons are kept in memory only (their set says which apps were used). */
class AppInfo(private val context: Context) {
    private val pm = context.packageManager
    private val icons = LruCache<String, Bitmap>(48)

    /** The app's label, or null when the phone doesn't show it to us (package visibility) or it's gone. */
    fun name(pkg: String): String? = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().takeIf { it.isNotBlank() }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    fun icon(pkg: String, sizePx: Int): Bitmap? {
        icons.get(pkg)?.let { return it }
        return try {
            pm.getApplicationIcon(pkg).toBitmap(sizePx, sizePx).also { icons.put(pkg, it) }
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    /** The home screen and the system UI: time "in" them is time with no app in front. */
    fun ignored(): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val launcher = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        return setOfNotNull(launcher, "com.android.systemui")
    }
}
