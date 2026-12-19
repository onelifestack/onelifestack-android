package com.onelifestack.wellbeing.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.PrimaryKey
import com.onelifestack.account.Secrets
import com.onelifestack.core.contract.Change
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.RowJson
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.wellbeing.usage.LocalStore
import com.onelifestack.wellbeing.usage.TrackerState
import com.onelifestack.wellbeing.usage.Tracking
import com.onelifestack.wellbeing.usage.ZoneLog
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.SecureRandom

// The main app's local store for these tables (Task 2: copied, schema unchanged). Tables and columns follow the web's
// store (st_*) and RECORDS.md field names; usage is integer seconds. `hlc` is the stamp of the change that wrote the
// row (sync/Records.kt); null only for a row no change wrote yet. `st_outbox`: nothing is queued while there is no
// account device ([com.onelifestack.wellbeing.sync.NoOutbox]); the history is queued when there is one.

@Entity(tableName = "st_session", primaryKeys = ["id"])
data class SessionEntity(
    val id: String,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "app_id") val appId: String,
    val start: Long,
    val end: Long,
    val hlc: String? = null,
)

@Entity(tableName = "st_usage_hour", primaryKeys = ["device_id", "app_id", "hour_start"])
data class UsageHourEntity(
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "app_id") val appId: String,
    @ColumnInfo(name = "hour_start") val hourStart: Long,
    val seconds: Int,
    val hlc: String? = null,
)

@Entity(tableName = "st_app", primaryKeys = ["app_id"])
data class AppEntity(@ColumnInfo(name = "app_id") val appId: String, val name: String, val category: String, val hlc: String? = null)

/** `device_meta` of every device of the account, this one included; `pickups` is its JSON object or null. */
@Entity(tableName = "st_device", primaryKeys = ["device_id"])
data class DeviceEntity(
    @ColumnInfo(name = "device_id") val deviceId: String,
    val name: String,
    val kind: String,
    @ColumnInfo(name = "usage_until") val usageUntil: Long?,
    val tracking: String,
    val pickups: String?,
    val hlc: String,
)

/** This phone's pickups by local day (`device_meta.pickups`). */
@Entity(tableName = "st_pickups", primaryKeys = ["day"])
data class PickupEntity(val day: String, val count: Int)

/** The reader's state: one row. */
@Entity(tableName = "st_tracker", primaryKeys = ["one"])
data class TrackerEntity(
    val one: Int = 1,
    val version: Long,
    @ColumnInfo(name = "events_from") val eventsFrom: Long,
    @ColumnInfo(name = "usage_until") val readUntil: Long?,
    val front: String?,
    @ColumnInfo(name = "open_start") val openStart: Long?,
    @ColumnInfo(name = "paused_at") val pausedAt: Long?,
    @ColumnInfo(name = "screen_on") val screenOn: Boolean,
    val tracking: String,
    /** `ms|zone` entries joined by `;`. */
    val zones: String,
    @ColumnInfo(name = "front_class") val frontClass: String?,
    @ColumnInfo(name = "resumed_at") val resumedAt: Long?,
)

/** A reminder as the web keeps it: `{field: {v, h}}` (RECORDS.md field merge), `deleted` included. */
@Entity(tableName = "st_reminder", primaryKeys = ["id"])
data class ReminderEntity(val id: String, val fields: String)

/** The one `settings` record, as a field map like [ReminderEntity]. */
@Entity(tableName = "st_settings", primaryKeys = ["id"])
data class SettingsEntity(val id: String, val fields: String)

@Entity(tableName = "st_reminder_event", primaryKeys = ["id"])
data class EventEntity(
    val id: String,
    @ColumnInfo(name = "reminder_id") val reminderId: String,
    @ColumnInfo(name = "device_id") val deviceId: String,
    val slot: String,
    val action: String,
    val at: Long,
)

/** Small values of the sync engine: `st.hlc`, `st.cursor`, `st.seq`, `st.peers`. */
@Entity(tableName = "st_kv", primaryKeys = ["key"])
data class KvEntity(val key: String, val value: String)

/** Own changes waiting to be sent, in order. */
@Entity(tableName = "st_outbox")
data class OutboxEntity(@PrimaryKey(autoGenerate = true) val seq: Long = 0, val change: String)

@Dao
interface UsageDao {
    @Query("select * from st_tracker where one = 1") fun tracker(): TrackerEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putTracker(t: TrackerEntity)
    @Query("select * from st_session where id = :id") fun session(id: String): SessionEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putSession(s: SessionEntity)
    @Query("delete from st_session where `end` < :before") fun dropSessions(before: Long)
    @Query("select * from st_session where `end` > :from and start < :to order by start") fun sessions(from: Long, to: Long): List<SessionEntity>
    @Query("select * from st_usage_hour where device_id = :d and app_id = :a and hour_start = :h") fun hour(d: String, a: String, h: Long): UsageHourEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putHour(h: UsageHourEntity)
    @Query("select count from st_pickups where day = :day") fun pickups(day: String): Int?
    @Query("select * from st_pickups where day >= :from order by day") fun pickupsFrom(from: String): List<PickupEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putPickups(p: PickupEntity)
    @Query("select * from st_app where app_id = :id") fun app(id: String): AppEntity?
    @Query("select * from st_app order by app_id") fun apps(): List<AppEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putApp(a: AppEntity)
    @Query("select * from st_device where device_id = :id") fun device(id: String): DeviceEntity?
    @Query("select * from st_device order by device_id") fun devices(): List<DeviceEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putDevice(d: DeviceEntity)
    @Query("select count(*) from st_reminder_event where id = :id") fun eventCount(id: String): Int
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun addEvent(e: EventEntity)
    @Query("select * from st_reminder_event order by at, id") fun events(): List<EventEntity>
    @Query("select * from st_reminder where id = :id") fun reminder(id: String): ReminderEntity?
    @Query("select * from st_reminder order by id") fun reminders(): List<ReminderEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putReminder(r: ReminderEntity)
    @Query("select * from st_settings where id = :id") fun settings(id: String): SettingsEntity?
    @Query("select * from st_settings order by id") fun allSettings(): List<SettingsEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putSettings(s: SettingsEntity)
    @Query("select value from st_kv where `key` = :key") fun kv(key: String): String?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putKv(kv: KvEntity)
    @Insert fun queue(o: OutboxEntity)
    @Query("select * from st_outbox order by seq limit :limit") fun outbox(limit: Int): List<OutboxEntity>
    @Query("delete from st_outbox where seq <= :upTo") fun dropOutbox(upTo: Long)
    @Query("select * from st_usage_hour order by hour_start, device_id, app_id") fun allHours(): List<UsageHourEntity>
    @Query("select * from st_usage_hour where hour_start >= :from and hour_start < :to order by hour_start, device_id, app_id")
    fun hoursBetween(from: Long, to: Long): List<UsageHourEntity>
    @Query("select * from st_reminder_event where at >= :from order by at, id") fun eventsFrom(from: Long): List<EventEntity>
    @Query("select * from st_session order by start, id") fun allSessions(): List<SessionEntity>

    // everyday sync: re-key, wipe, retention, delete everything
    @Query("select * from st_usage_hour where device_id = :d order by hour_start, app_id") fun hoursOf(d: String): List<UsageHourEntity>
    @Query("select * from st_session where device_id = :d order by start, id") fun sessionsOf(d: String): List<SessionEntity>
    @Query("select * from st_reminder_event where device_id = :d order by at, id") fun eventsOf(d: String): List<EventEntity>
    @Query("delete from st_usage_hour where device_id = :d and app_id = :a and hour_start = :h") fun deleteHour(d: String, a: String, h: Long)
    @Query("delete from st_session where id = :id") fun deleteSession(id: String)
    @Query("delete from st_device where device_id = :id") fun deleteDevice(id: String)
    @Query("delete from st_reminder_event where id = :id") fun deleteEvent(id: String)
    @Query("delete from st_reminder where id = :id") fun deleteReminder(id: String)
    @Query("delete from st_settings where id = :id") fun deleteSettings(id: String)
    @Query("delete from st_kv where `key` = :key") fun deleteKv(key: String)
    @Query("update st_outbox set change = :change where seq = :seq") fun replaceOutbox(seq: Long, change: String)
    @Query("delete from st_outbox where seq = :seq") fun deleteOutbox(seq: Long)
    @Query("select * from st_outbox where seq > :after order by seq limit :limit") fun outboxAfter(after: Long, limit: Int): List<OutboxEntity>
    @Query("delete from st_usage_hour where hlc is null or hlc <= :h") fun dropHoursStampedUpTo(h: String)
    @Query("delete from st_session where hlc is null or hlc <= :h") fun dropSessionsStampedUpTo(h: String)
    @Query("delete from st_app where hlc is null or hlc <= :h") fun dropAppsStampedUpTo(h: String)
    @Query("delete from st_device where hlc <= :h") fun dropDevicesStampedUpTo(h: String)
    @Query("delete from st_reminder_event where at <= :at") fun dropEventsUpTo(at: Long)
    @Query("delete from st_usage_hour where hour_start < :before") fun dropHoursBefore(before: Long)
    @Query("delete from st_session where start < :before") fun dropSessionsStartedBefore(before: Long)
    @Query("delete from st_reminder_event where at < :before") fun dropEventsBefore(before: Long)
    @Query("delete from st_usage_hour") fun clearHours()
    @Query("delete from st_session") fun clearSessions()
    @Query("delete from st_app") fun clearApps()
    @Query("delete from st_device") fun clearDevices()
    @Query("delete from st_pickups") fun clearPickups()
    @Query("delete from st_reminder") fun clearReminders()
    @Query("delete from st_settings") fun clearSettings()
    @Query("delete from st_reminder_event") fun clearEvents()
    @Query("delete from st_outbox") fun clearOutbox()
}

@Database(
    entities = [
        SessionEntity::class, UsageHourEntity::class, AppEntity::class, DeviceEntity::class, PickupEntity::class,
        TrackerEntity::class, ReminderEntity::class, SettingsEntity::class, EventEntity::class, KvEntity::class,
        OutboxEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class LocalDb : RoomDatabase() {
    abstract fun usage(): UsageDao

    companion object {
        const val FILE = "wellbeing.db"
        const val KEY = "db_key"

        private var opener: KeyedOpener<LocalDb>? = null

        private fun opener(context: Context): KeyedOpener<LocalDb> = opener ?: context.applicationContext.let { app ->
            KeyedOpener<LocalDb>(
                name = KEY,
                open = { key ->
                    System.loadLibrary("sqlcipher")
                    Room.databaseBuilder(app, LocalDb::class.java, FILE).openHelperFactory(SupportOpenHelperFactory(key)).build()
                },
                close = { it.close() },
                deleteFile = { app.deleteDatabase(FILE) },
                newKey = { ByteArray(32).also { SecureRandom().nextBytes(it) } },
                fileExists = { app.getDatabasePath(FILE).exists() },
                reset = { HistoryReset(app).mark() },
            ).also { opener = it }
        }

        /**
         * The database, encrypted by SQLCipher with a random 32-byte key that only [Secrets] (Keystore-wrapped, this
         * app's own store, [com.onelifestack.wellbeing.usage.ScreenTimeService.secrets]) holds. That store has no
         * account tokens, so signing out never clears it: the screen time and reminders stay. It never outlives that
         * key ([KeyedOpener]): no key (a new install, or a lost Keystore key) deletes any old file and starts anew.
         */
        fun get(context: Context, secrets: Secrets): LocalDb {
            // opening reads the Keystore and the file: never on the main thread (#16 review minor 5). Debug builds
            // fail loudly so a device run catches a caller that slips; release builds just carry on.
            if (com.onelifestack.wellbeing.BuildConfig.DEBUG) {
                check(!android.os.Looper.getMainLooper().isCurrentThread) { "LocalDb.get on the main thread" }
            }
            return synchronized(this) { opener(context).get(secrets) }
        }
    }
}

/** [LocalStore] over [LocalDb]: rows only; the rules are [com.onelifestack.wellbeing.usage.ScreenTimeStore]'s. */
class RoomLocalStore(private val db: LocalDb) : LocalStore {
    private val dao = db.usage()

    override fun <T> tx(block: () -> T): T = db.runInTransaction<T>(block)

    override fun tracker(): TrackerState? = dao.tracker()?.toState()
    override fun putTracker(s: TrackerState) = dao.putTracker(s.toEntity())
    override fun session(id: String) = dao.session(id)?.let { SessionRec(it.id, it.deviceId, it.appId, it.start, it.end, it.hlc) }
    override fun putSession(r: SessionRec) = dao.putSession(SessionEntity(r.id, r.deviceId, r.appId, r.start, r.end, r.hlc))
    override fun hour(deviceId: String, appId: String, hourStart: Long) =
        dao.hour(deviceId, appId, hourStart)?.let { UsageHourRec(it.deviceId, it.appId, it.hourStart, it.seconds, it.hlc) }
    override fun putHour(r: UsageHourRec) = dao.putHour(UsageHourEntity(r.deviceId, r.appId, r.hourStart, r.seconds, r.hlc))
    override fun app(appId: String) = dao.app(appId)?.toRec()
    override fun putApp(r: AppRec) = dao.putApp(AppEntity(r.appId, r.name, r.category, r.hlc))
    override fun pickups(day: String) = dao.pickups(day)
    override fun pickupsFrom(fromDay: String) = dao.pickupsFrom(fromDay).associate { it.day to it.count }
    override fun putPickups(day: String, count: Int) = dao.putPickups(PickupEntity(day, count))
    override fun dropSessions(before: Long) = dao.dropSessions(before)
    override fun sessionsBetween(from: Long, to: Long) = dao.sessions(from, to).map { it.toRec() }
    override fun allApps() = dao.apps().map { it.toRec() }

    override fun device(deviceId: String) = dao.device(deviceId)?.toRec()
    override fun putDevice(r: DeviceRec) =
        dao.putDevice(DeviceEntity(r.deviceId, r.name, r.kind, r.usageUntil, r.tracking, RowJson.pickups(r.pickups), r.hlc))
    override fun hasEvent(id: String) = dao.eventCount(id) > 0
    override fun addEvent(r: EventRec) = dao.addEvent(EventEntity(r.id, r.reminderId, r.deviceId, r.slot, r.action, r.at))
    override fun fields(table: FieldTable, id: String): Map<String, Field>? = when (table) {
        FieldTable.REMINDER -> dao.reminder(id)?.fields
        FieldTable.SETTINGS -> dao.settings(id)?.fields
    }?.let(RowJson::fields)
    override fun putFields(table: FieldTable, id: String, fields: Map<String, Field>) = when (table) {
        FieldTable.REMINDER -> dao.putReminder(ReminderEntity(id, RowJson.fields(fields)))
        FieldTable.SETTINGS -> dao.putSettings(SettingsEntity(id, RowJson.fields(fields)))
    }
    override fun kv(key: String) = dao.kv(key)
    override fun setKv(key: String, value: String) = dao.putKv(KvEntity(key, value))
    override fun queue(c: Change) = dao.queue(OutboxEntity(change = RowJson.change(c)))
    override fun outbox(limit: Int) = dao.outbox(limit).map { it.seq to RowJson.change(it.change) }
    override fun dropOutbox(upToSeq: Long) = dao.dropOutbox(upToSeq)
    override fun allDevices() = dao.devices().map { it.toRec() }
    override fun allFields(table: FieldTable) = when (table) {
        FieldTable.REMINDER -> dao.reminders().map { it.id to RowJson.fields(it.fields) }
        FieldTable.SETTINGS -> dao.allSettings().map { it.id to RowJson.fields(it.fields) }
    }
    override fun allEvents() = dao.events().map { EventRec(it.id, it.reminderId, it.deviceId, it.slot, it.action, it.at) }
    override fun allHours() = dao.allHours().map { UsageHourRec(it.deviceId, it.appId, it.hourStart, it.seconds, it.hlc) }
    override fun hoursBetween(from: Long, to: Long) =
        dao.hoursBetween(from, to).map { UsageHourRec(it.deviceId, it.appId, it.hourStart, it.seconds, it.hlc) }
    override fun eventsFrom(from: Long) = dao.eventsFrom(from).map { EventRec(it.id, it.reminderId, it.deviceId, it.slot, it.action, it.at) }
    override fun allSessions() = dao.allSessions().map { it.toRec() }

    override fun hoursOf(deviceId: String) = dao.hoursOf(deviceId).map { UsageHourRec(it.deviceId, it.appId, it.hourStart, it.seconds, it.hlc) }
    override fun sessionsOf(deviceId: String) = dao.sessionsOf(deviceId).map { it.toRec() }
    override fun eventsOf(deviceId: String) = dao.eventsOf(deviceId).map { EventRec(it.id, it.reminderId, it.deviceId, it.slot, it.action, it.at) }
    override fun deleteHour(deviceId: String, appId: String, hourStart: Long) = dao.deleteHour(deviceId, appId, hourStart)
    override fun deleteSession(id: String) = dao.deleteSession(id)
    override fun deleteDevice(deviceId: String) = dao.deleteDevice(deviceId)
    override fun deleteEvent(id: String) = dao.deleteEvent(id)
    override fun deleteFields(table: FieldTable, id: String) = when (table) {
        FieldTable.REMINDER -> dao.deleteReminder(id)
        FieldTable.SETTINGS -> dao.deleteSettings(id)
    }
    override fun deleteKv(key: String) = dao.deleteKv(key)
    override fun replaceOutbox(seq: Long, c: Change) = dao.replaceOutbox(seq, RowJson.change(c))
    override fun deleteOutbox(seq: Long) = dao.deleteOutbox(seq)
    override fun outboxAfter(afterSeq: Long, limit: Int) = dao.outboxAfter(afterSeq, limit).map { it.seq to RowJson.change(it.change) }
    override fun dropStampedUpTo(hlc: String) {
        dao.dropHoursStampedUpTo(hlc)
        dao.dropSessionsStampedUpTo(hlc)
        dao.dropAppsStampedUpTo(hlc)
        dao.dropDevicesStampedUpTo(hlc)
    }
    override fun dropEventsUpTo(at: Long) = dao.dropEventsUpTo(at)
    override fun dropOlderThan(before: Long) {
        dao.dropHoursBefore(before)
        dao.dropSessionsStartedBefore(before)
        dao.dropEventsBefore(before)
    }
    override fun clearPickups() = dao.clearPickups()
    override fun clearEveryday() {
        dao.clearHours(); dao.clearSessions(); dao.clearApps(); dao.clearDevices(); dao.clearPickups()
        dao.clearReminders(); dao.clearSettings(); dao.clearEvents(); dao.clearOutbox()
    }

    private fun AppEntity.toRec() = AppRec(appId, AppNames.current(name), category, hlc)
    private fun SessionEntity.toRec() = SessionRec(id, deviceId, appId, start, end, hlc)
    private fun DeviceEntity.toRec() = DeviceRec(deviceId, name, kind, usageUntil, tracking, RowJson.pickups(pickups), hlc)

    private fun TrackerEntity.toState() = TrackerState(
        version, eventsFrom, readUntil, front, openStart, pausedAt, screenOn,
        Tracking.entries.firstOrNull { it.wire == tracking } ?: Tracking.OK,
        ZoneLog(zones.split(';').map { it.substringBefore('|').toLong() to it.substringAfter('|') }),
        frontClass, resumedAt,
    )

    private fun TrackerState.toEntity() = TrackerEntity(
        version = version, eventsFrom = eventsFrom, readUntil = readUntil, front = front, openStart = openStart,
        pausedAt = pausedAt, screenOn = screenOn, tracking = tracking.wire,
        zones = zones.entries.joinToString(";") { "${it.first}|${it.second}" },
        frontClass = frontClass, resumedAt = resumedAt,
    )
}
