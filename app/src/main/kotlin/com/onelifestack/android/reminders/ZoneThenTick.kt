package com.onelifestack.android.reminders

import com.onelifestack.android.account.Secrets
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.core.sync.SyncDb
import kotlinx.coroutines.CancellationException

/**
 * The background reminder check (`ScreenTimeService.remindersNow`: the 15-minute job, "check soon", the alarms):
 * this phone's zone first ([Onboarding.zoneIfDone]: once onboarding is over, a new account made here only, nothing
 * once a zone is stored), then the tick, so an install from before issue #20's fix, or one whose device id came after
 * onboarding, arms in its zone even if the app is never opened again. A failed guess is logged and the tick still runs.
 */
suspend fun zoneThenTick(
    store: () -> SyncDb,
    self: () -> String?,
    runner: ReminderRunner,
    secrets: Secrets,
    sdk: Int,
    zone: () -> String?,
    log: (String, Throwable?) -> Unit,
    now: () -> Long = System::currentTimeMillis,
): List<Due> {
    try {
        Onboarding(secrets, sdk, SyncedReminders(store, self, now), zone).zoneIfDone()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("zone not set", e)
    }
    return runner.tick()
}
