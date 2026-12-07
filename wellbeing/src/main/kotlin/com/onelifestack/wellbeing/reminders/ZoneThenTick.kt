package com.onelifestack.wellbeing.reminders

import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.LocalStore
import kotlinx.coroutines.CancellationException

/**
 * The background reminder check (`ScreenTimeService.remindersNow`: the 15-minute job, "check soon", the alarms), once
 * onboarding is over: this phone's zone first, then the tick, so an install from before issue #20's fix arms in its
 * zone even if the app is never opened again. The zone is only a guess ([SyncedReminders.zoneIfUnset]: nothing once a
 * zone is stored, nothing while [zoneFromAccount]); its failure is logged and the tick still runs.
 */
suspend fun zoneThenTick(
    store: () -> LocalStore,
    self: () -> String?,
    runner: ReminderRunner,
    zone: () -> String?,
    log: (String, Throwable?) -> Unit,
    now: () -> Long = System::currentTimeMillis,
): List<Due> {
    try {
        zone()?.let { SyncedReminders(store, self, now, synced = { zoneFromAccount(store()) }).zoneIfUnset(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("zone not set", e)
    }
    return runner.tick()
}

/**
 * Issue #20 ruling (joined phones): with sync on, the reminder zone comes from the account, never from a guess here
 * (with none, Settings offers "Use this phone's time zone"). Read from this phone's own sync choice, never from the
 * account's sign-in: a bind to the main app that is slow, refused or dead reads as signed out and would let a guess
 * through. Sync on while signed out counts too (its next sign-in would send the guess up).
 */
fun zoneFromAccount(db: LocalStore): Boolean = db.tx { Everyday.syncChoice(db) }