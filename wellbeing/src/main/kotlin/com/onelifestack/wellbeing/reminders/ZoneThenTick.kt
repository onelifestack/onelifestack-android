package com.onelifestack.wellbeing.reminders

import com.onelifestack.core.sync.SyncDb
import com.onelifestack.wellbeing.sync.SyncedReminders
import kotlinx.coroutines.CancellationException

/**
 * The background reminder check (`ScreenTimeService.remindersNow`: the 15-minute job, "check soon", the alarms), once
 * onboarding is over: this phone's zone first, then the tick, so an install from before issue #20's fix arms in its
 * zone even if the app is never opened again. The zone is only a guess ([SyncedReminders.zoneIfUnset]: nothing once a
 * zone is stored, nothing while [synced]); its failure is logged and the tick still runs.
 */
suspend fun zoneThenTick(
    store: () -> SyncDb,
    self: () -> String?,
    runner: ReminderRunner,
    zone: () -> String?,
    synced: () -> Boolean,
    log: (String, Throwable?) -> Unit,
    now: () -> Long = System::currentTimeMillis,
): List<Due> {
    try {
        zone()?.let { SyncedReminders(store, self, now, synced = synced).zoneIfUnset(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("zone not set", e)
    }
    return runner.tick()
}
