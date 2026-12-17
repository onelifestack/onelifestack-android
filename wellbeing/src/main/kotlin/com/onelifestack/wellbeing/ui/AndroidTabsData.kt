package com.onelifestack.wellbeing.ui

import android.content.Context
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.BuildConfig
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.UUID

/** [TabsData] over the encrypted database. Every call runs off the main thread. */
class AndroidTabsData(
    context: Context,
    private val service: ScreenTimeService,
    private val reminders: SyncedReminders,
) : TabsData {
    private val app = context.applicationContext

    override fun now() = System.currentTimeMillis()
    override fun phoneZone(): String = ZoneId.systemDefault().id
    override fun selfId() = service.deviceId()

    override fun usage(from: Long, to: Long): UsageRows {
        val db = service.store()
        return db.tx { UsageRows(db.hoursBetween(from, to), db.sessionsBetween(from, to), db.allApps(), db.allDevices()) }
    }

    override fun snapshot() = service.reminders.snapshot()
    override fun upcoming() = service.reminders.upcoming()
    /** A save also sets the reminder zone to this phone's if none is stored yet (issue #16). */
    override fun saveReminder(before: Reminder?, after: Reminder) = reminders.save(before, after, phoneZone())
    override fun deleteReminder(id: String) = reminders.delete(id)

    override fun saveSettings(patch: Map<String, JsonValue>) {
        val me = selfId()
        val db = service.store()
        db.tx { Own.settings(db, me, patch, now()) }
        ScreenTimeService.checkSoon(app) // the check re-arms reminders under the new quiet hours or zone
        ScreenTimeService.syncSoon(app) // and the change goes up (with sync on)
    }

    override fun syncOn() = service.syncOn()
    override fun syncNotice() = Everyday.notice(service.store())

    /** The account as last known; unreadable (a Keystore failure) counts as signed out, so Settings offers Sign in. */
    override suspend fun account(): AccountView = try {
        service.accountView()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AccountView(signedIn = false, holder = false)
    }
    override suspend fun familyAvailable(): Boolean = withContext(Dispatchers.IO) { service.familyAvailable() }

    override fun newId() = UUID.randomUUID().toString()
    override val version: String = BuildConfig.VERSION_NAME
}
