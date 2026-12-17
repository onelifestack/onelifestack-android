package com.onelifestack.wellbeing.reminders

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.onelifestack.wellbeing.MainActivity
import com.onelifestack.wellbeing.R
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Reminders as notifications (spec 5.5): the reminder's own words, never usage numbers; actions Done (only when the
 * reminder counts it) · Snooze 10 min · Skip, each recorded as a synced `reminder_event` by [ReminderActionReceiver].
 */
object ReminderNotifier {
    const val CHANNEL = "wellbeing_reminders"
    private const val TAG = "reminder"

    fun canShow(context: Context): Boolean {
        if (com.onelifestack.wellbeing.ui.Device.isTv(context)) return false // a TV accepts notifications and shows none
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return false
        val ch = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL)
        return ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Your wellbeing reminders: water, breaks, walks and the ones you add."
            },
        )
    }

    private fun id(reminderId: String, slot: String) = "$reminderId|$slot".hashCode()

    @android.annotation.SuppressLint("MissingPermission") // canShow checked the grant just before
    fun show(context: Context, d: Due) {
        if (!canShow(context)) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("${d.icon} ${d.title}".trim())
            .setContentText(d.message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(d.message))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (d.markDone) b.addAction(0, "Done", action(context, d, "done"))
        b.addAction(0, "Snooze 10 min", action(context, d, "snoozed"))
        b.addAction(0, "Skip", action(context, d, "skipped"))
        NotificationManagerCompat.from(context).notify(TAG, id(d.reminderId, d.slot), b.build())
    }

    /** Every reminder notification this app shows (an erase or delete took their reminders, #40 item 5). */
    fun cancelAll(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.activeNotifications.filter { it.tag == TAG }.forEach { nm.cancel(TAG, it.id) }
    }

    fun dismiss(context: Context, reminderId: String, slot: String) =
        NotificationManagerCompat.from(context).cancel(TAG, id(reminderId, slot))

    private fun action(context: Context, d: Due, action: String): PendingIntent {
        val i = Intent(context, ReminderActionReceiver::class.java)
            .setAction("com.onelifestack.wellbeing.REMINDER_$action")
            .putExtra(ReminderActionReceiver.REMINDER, d.reminderId)
            .putExtra(ReminderActionReceiver.SLOT, d.slot)
            .putExtra(ReminderActionReceiver.ACTION, action)
        return PendingIntent.getBroadcast(
            context, "${d.reminderId}|${d.slot}|$action".hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/**
 * The next reminder check as inexact alarms (`setAndAllowWhileIdle`, no exact-alarm permission). Android may deliver
 * such an alarm late by three quarters of the time it was set ahead (an hour at most from Android 12), and a clock slot
 * 10 minutes late is never shown ([Engine.LATE_MS]). So a check further ahead is reached in steps ([next]): each wake
 * finds nothing due yet and arms again from nearer, and the reminder comes at most [LATE_OK_MS] late, also when Doze
 * holds the 15-minute job back. A restart or an update re-arms it at once ([ReminderBootReceiver]).
 */
object ReminderAlarm {
    /** How late the last step may come (an alarm set up to 6 min 40 s ahead). */
    const val LATE_OK_MS = 5 * 60_000L

    /** When to wake for a check due at [at]: then, when near enough; else so early that even a late wake is before it. */
    fun next(now: Long, at: Long): Long {
        val ahead = at - now
        return if (ahead * 3 / 4 <= LATE_OK_MS) at else now + ahead * 4 / 7 // 4/7 + 3/4 of it = all of it
    }

    private fun intent(context: Context) = PendingIntent.getBroadcast(
        context, 1, Intent(context, ReminderAlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun arm(context: Context, at: Long?, now: Long = System.currentTimeMillis()) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        if (at == null) {
            am.cancel(intent(context))
            return
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next(now, at), intent(context))
    }
}

/** Is the screen on and unlocked (this phone in use)? */
fun phoneInUse(context: Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java)
    val km = context.getSystemService(KeyguardManager::class.java)
    return pm?.isInteractive == true && km?.isKeyguardLocked != true
}

/** Work started from a receiver runs here, off the main thread (the database must never open on it). */
internal val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** The alarm: one reminder check (a read of this phone's use first), which arms the next step. Not exported. */
class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        receiverScope.launch {
            try {
                ScreenTimeService.get(context).remindersNow(read = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MyDigitalWellBeing", "reminder check failed", e)
            } finally {
                done.finish()
            }
        }
    }
}

/** Done · Snooze 10 min · Skip from a notification: recorded, the notification goes, the next check is armed. */
class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(REMINDER) ?: return
        val slot = intent.getStringExtra(SLOT) ?: return
        val action = intent.getStringExtra(ACTION)?.takeIf { it in setOf("done", "snoozed", "skipped") } ?: return
        val done = goAsync()
        receiverScope.launch {
            try {
                if (ScreenTimeService.get(context).reminderAction(reminderId, slot, action)) {
                    ReminderNotifier.dismiss(context, reminderId, slot)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("MyDigitalWellBeing", "reminder action failed", e) // the notification stays, to be answered again
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val REMINDER = "reminderId"
        const val SLOT = "slot"
        const val ACTION = "action"
    }
}
