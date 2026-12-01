package com.onelifestack.android.data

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
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.ReminderJson
import com.onelifestack.android.onboarding.ReminderStore
import com.onelifestack.android.usage.AppMeta
import com.onelifestack.android.usage.Batch
import com.onelifestack.android.usage.SessionRow
import com.onelifestack.android.usage.TrackerState
import com.onelifestack.android.usage.Tracking
import com.onelifestack.android.usage.UsageStore
import com.onelifestack.android.usage.ZoneLog
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.security.SecureRandom

// Tables and columns follow the web's store (st_*) and RECORDS.md field names; usage is integer seconds. `hlc` is the
// stamp of the change that wrote the row (sync/Records.kt); null only for a row no change wrote yet. Schema 1 is not
// released yet, so these columns need no migration.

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

/** A reminder's body as the web's field names (JSON); synced from phase 4. */
@Entity(tableName = "st_reminder", primaryKeys = ["id"])
data class ReminderEntity(val id: String, val body: String)

@Dao
interface UsageDao {
    @Query("select * from st_tracker where one = 1") fun tracker(): TrackerEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putTracker(t: TrackerEntity)
    @Insert(onConflict = OnConflictStrategy.IGNORE) fun addSessions(s: List<SessionEntity>)
    @Query("delete from st_session where `end` < :before") fun dropSessions(before: Long)
    @Query("select * from st_session where `end` > :from and start < :to order by start") fun sessions(from: Long, to: Long): List<SessionEntity>
    @Query("select seconds from st_usage_hour where device_id = :d and app_id = :a and hour_start = :h") fun hour(d: String, a: String, h: Long): Int?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putHour(h: UsageHourEntity)
    @Query("select count from st_pickups where day = :day") fun pickups(day: String): Int?
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putPickups(p: PickupEntity)
    @Query("select * from st_app") fun apps(): List<AppEntity>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putApps(a: List<AppEntity>)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun putReminders(r: List<ReminderEntity>)
    @Query("select * from st_reminder order by id") fun reminders(): List<ReminderEntity>
}

@Database(
    entities = [
        SessionEntity::class, UsageHourEntity::class, AppEntity::class, DeviceEntity::class, PickupEntity::class,
        TrackerEntity::class, ReminderEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class LocalDb : RoomDatabase() {
    abstract fun usage(): UsageDao

    companion object {
        const val FILE = "ols-local.db"
        const val KEY = "db_key"

        @Volatile private var instance: LocalDb? = null

        /**
         * The database, encrypted by SQLCipher with a random 32-byte key that only [Secrets] (Keystore-wrapped)
         * holds. No key (a new install, or the account left this phone and the secrets were cleared): any old file
         * can't be read any more, so it is deleted and a new one starts.
         */
        fun get(context: Context, secrets: Secrets): LocalDb = instance ?: synchronized(this) {
            instance ?: open(context.applicationContext, secrets).also { instance = it }
        }

        private fun open(context: Context, secrets: Secrets): LocalDb {
            System.loadLibrary("sqlcipher")
            val key = secrets.get(KEY) ?: ByteArray(32).also {
                SecureRandom().nextBytes(it)
                context.deleteDatabase(FILE)
                secrets.putAll(mapOf(KEY to it))
            }
            return Room.databaseBuilder(context, LocalDb::class.java, FILE)
                .openHelperFactory(SupportOpenHelperFactory(key))
                .build()
        }

        /** The account left this phone: close and delete the file (its key goes with the cleared secrets). */
        fun wipe(context: Context) = synchronized(this) {
            instance?.close()
            instance = null
            context.applicationContext.deleteDatabase(FILE)
        }
    }
}

/** [UsageStore] over [LocalDb]: each read is one transaction, applied only over the version it started from. */
class RoomUsageStore(private val db: LocalDb) : UsageStore {
    private val dao = db.usage()

    override fun state(): TrackerState? = dao.tracker()?.toState()

    override fun apply(expectedVersion: Long?, batch: Batch): Boolean = db.runInTransaction<Boolean> {
        if (dao.tracker()?.version != expectedVersion) return@runInTransaction false
        dao.addSessions(batch.sessions.map { SessionEntity(it.id, it.deviceId, it.appId, it.start, it.end) })
        for ((k, s) in batch.hours) {
            val (d, a, h) = k
            dao.putHour(UsageHourEntity(d, a, h, minOf(3600, (dao.hour(d, a, h) ?: 0) + s)))
        }
        for ((day, n) in batch.pickups) dao.putPickups(PickupEntity(day, (dao.pickups(day) ?: 0) + n))
        dao.putApps(batch.apps.map { AppEntity(it.appId, it.name, it.category) })
        dao.dropSessions(batch.dropSessionsBefore)
        dao.putTracker(batch.state.toEntity())
        true
    }

    override fun setTracking(t: Tracking, initial: TrackerState) = db.runInTransaction {
        val cur = state() ?: initial
        dao.putTracker(cur.copy(version = cur.version + 1, tracking = t).toEntity())
    }

    override fun sessions(from: Long, to: Long) = dao.sessions(from, to).map { SessionRow(it.id, it.deviceId, it.appId, it.start, it.end) }

    override fun pickups(day: String) = dao.pickups(day)

    override fun apps() = dao.apps().associate { it.appId to AppMeta(it.appId, it.name, it.category) }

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

class RoomReminderStore(db: LocalDb) : ReminderStore {
    private val dao = db.usage()
    override fun put(reminders: List<Reminder>) = dao.putReminders(reminders.map { ReminderEntity(it.id, ReminderJson.write(it)) })
    override fun all() = dao.reminders().map { ReminderJson.read(it.body) }
}
