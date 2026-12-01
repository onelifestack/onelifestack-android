package com.onelifestack.android.sync

import com.onelifestack.android.contract.Change
import com.onelifestack.android.contract.JsonValue

/*
 * The synced screen-time records (contract/RECORDS.md) as this phone stores them, and the narrow store the merge and
 * the sync engine work over. The rules live here in pure Kotlin; Room (on the phone) and a map (in the tests) only
 * keep the rows. `hlc` is the stamp of the change that wrote the row: a received one is stored as it came, never
 * re-stamped. Null only for a row no change has written yet; it is older than any stamp and never sent.
 */

data class UsageHourRec(val deviceId: String, val appId: String, val hourStart: Long, val seconds: Int, val hlc: String?) {
    val id get() = "$deviceId|$appId|$hourStart"
}

data class SessionRec(val id: String, val deviceId: String, val appId: String, val start: Long, val end: Long, val hlc: String?)

data class AppRec(val appId: String, val name: String, val category: String, val hlc: String?)

/** `device_meta`; [pickups] only on Android (`{"YYYY-MM-DD": count}`). */
data class DeviceRec(
    val deviceId: String,
    val name: String,
    val kind: String,
    val usageUntil: Long?,
    val tracking: String,
    val pickups: Map<String, Long>?,
    val hlc: String,
)

data class EventRec(val id: String, val reminderId: String, val deviceId: String, val slot: String, val action: String, val at: Long)

/** One field of a field-merged record (`reminder`, `settings`): its value and the stamp of its last change. */
data class Field(val v: JsonValue, val h: String)

enum class FieldTable(val t: String) { REMINDER("reminder"), SETTINGS("settings") }

/** Where the synced rows live. Every call of a sync step runs inside one [tx]. */
interface SyncDb {
    fun <T> tx(block: () -> T): T

    fun hour(deviceId: String, appId: String, hourStart: Long): UsageHourRec?
    fun putHour(r: UsageHourRec)
    fun session(id: String): SessionRec?
    fun putSession(r: SessionRec)
    fun app(appId: String): AppRec?
    fun putApp(r: AppRec)
    fun device(deviceId: String): DeviceRec?
    fun putDevice(r: DeviceRec)
    fun hasEvent(id: String): Boolean
    fun addEvent(r: EventRec)
    fun fields(table: FieldTable, id: String): Map<String, Field>?
    fun putFields(table: FieldTable, id: String, fields: Map<String, Field>)

    fun kv(key: String): String?
    fun setKv(key: String, value: String)

    /** Appends to the outbox (sent by the next round, in order). */
    fun queue(c: Change)
    fun outbox(limit: Int): List<Pair<Long, Change>>
    fun dropOutbox(upToSeq: Long)

    // every row, for the full copy to a new device (each list in a stable order)
    fun allDevices(): List<DeviceRec>
    fun allApps(): List<AppRec>
    fun allFields(table: FieldTable): List<Pair<String, Map<String, Field>>>
    fun allEvents(): List<EventRec>
    fun allHours(): List<UsageHourRec>
    fun allSessions(): List<SessionRec>
}
