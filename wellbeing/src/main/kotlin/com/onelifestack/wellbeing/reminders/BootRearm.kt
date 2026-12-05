package com.onelifestack.wellbeing.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * After a restart or an update of this app the reminder alarm is gone: one check now re-arms the next one (and shows
 * a clock slot due in the last 10 minutes), so the phone doesn't wait for the 15-minute job. Pure, for the JVM tests.
 */
object BootRearm {
    /** The only intents acted on. Not LOCKED_BOOT_COMPLETED: the database lives in credential-protected storage. */
    val ACTIONS = setOf("android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED")

    /** True when [action] was one of [ACTIONS]: [check] ran (its failure logged) and [schedule] kept the job. */
    suspend fun run(
        action: String?,
        check: suspend () -> Unit,
        schedule: () -> Unit,
        log: (String, Throwable?) -> Unit,
    ): Boolean {
        if (action !in ACTIONS) return false
        try {
            check()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("reminder re-arm after restart failed", e)
        } finally {
            runCatching { schedule() }.onFailure { log("job not scheduled after restart", it) }
        }
        return true
    }
}

/**
 * BOOT_COMPLETED and MY_PACKAGE_REPLACED: not exported (only the system delivers them, so only this app and the system
 * reach it); any other intent is ignored.
 */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in BootRearm.ACTIONS) return
        val app = context.applicationContext
        val done = goAsync()
        receiverScope.launch {
            try {
                BootRearm.run(
                    intent.action,
                    // no usage read here: the check's own work is local, and its presence fetch is cut at 3 s
                    check = { ScreenTimeService.get(app).remindersNow(read = false) },
                    schedule = { ScreenTimeService.schedule(app) },
                    log = { msg, e -> Log.w("MyDigitalWellBeing", msg, e) },
                )
            } finally {
                done.finish()
            }
        }
    }
}
