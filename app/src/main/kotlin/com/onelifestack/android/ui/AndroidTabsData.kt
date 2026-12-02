package com.onelifestack.android.ui

import android.content.Context
import com.onelifestack.android.BuildConfig
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.contract.JsonValue
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomLocalStore
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.ScreenTimeService
import java.time.ZoneId
import java.util.UUID

/** [TabsData] over the encrypted database and the Keystore-wrapped secrets. Every call runs off the main thread. */
class AndroidTabsData(
    context: Context,
    private val secrets: Secrets,
    private val service: ScreenTimeService,
    private val reminders: SyncedReminders,
    /** App lock was just turned on or off here (the window's FLAG_SECURE follows at once). */
    private val onAppLock: (Boolean) -> Unit = {},
) : TabsData {
    private val app = context.applicationContext

    private fun store() = RoomLocalStore(LocalDb.get(app, secrets))

    override fun now() = System.currentTimeMillis()
    override fun phoneZone(): String = ZoneId.systemDefault().id
    override fun selfId() = secrets.getString(Secrets.DEVICE_ID)

    override fun usage(from: Long, to: Long): UsageRows {
        val db = store()
        return db.tx { UsageRows(db.hoursBetween(from, to), db.sessionsBetween(from, to), db.allApps(), db.allDevices()) }
    }

    override fun snapshot() = service.reminders.snapshot()
    override fun upcoming() = service.reminders.upcoming()
    override fun saveReminder(before: Reminder?, after: Reminder) = reminders.save(before, after)
    override fun deleteReminder(id: String) = reminders.delete(id)

    override fun saveSettings(patch: Map<String, JsonValue>) {
        val me = selfId() ?: throw IllegalStateException("no device id")
        val db = store()
        db.tx { Own.settings(db, me, patch, now()) }
        ScreenTimeService.syncSoon(app) // sent soon; the job's check after it re-arms reminders under new quiet hours
    }

    override fun syncOn() = service.syncOn()
    override fun setSyncOn(on: Boolean) = secrets.putAll(mapOf(Onboarding.SYNC_ON to byteArrayOf(if (on) 1 else 0)))
    override fun appLock() = secrets.get(AppLock.KEY)?.let { it.isNotEmpty() && it[0] == 1.toByte() } ?: false
    override fun setAppLock(on: Boolean) {
        secrets.putAll(mapOf(AppLock.KEY to byteArrayOf(if (on) 1 else 0)))
        onAppLock(on)
    }
    override fun deviceName() = secrets.getString(Onboarding.DEVICE_NAME)
    override fun setDeviceName(name: String) = secrets.putAll(mapOf(Onboarding.DEVICE_NAME to name.encodeToByteArray()))
    override fun newId() = UUID.randomUUID().toString()
    override fun allEvents() = store().let { db -> db.tx { db.allEvents() } }
    override val version: String = BuildConfig.VERSION_NAME
}
