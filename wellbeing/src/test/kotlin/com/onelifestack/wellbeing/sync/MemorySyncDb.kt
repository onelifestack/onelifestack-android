package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.core.contract.Change

/** [SyncDb] in memory: a transaction that throws leaves every map as it was, like Room's. */
open class MemorySyncDb : SyncDb {
    val hours = LinkedHashMap<String, UsageHourRec>()
    val sessions = LinkedHashMap<String, SessionRec>()
    val apps = LinkedHashMap<String, AppRec>()
    val devices = LinkedHashMap<String, DeviceRec>()
    val events = LinkedHashMap<String, EventRec>()
    val reminders = LinkedHashMap<String, Map<String, Field>>()
    val settings = LinkedHashMap<String, Map<String, Field>>()
    val kvs = LinkedHashMap<String, String>()
    val outboxRows = sortedMapOf<Long, Change>()
    private var nextSeq = 1L
    private var depth = 0

    /** Every map a failed transaction puts back. */
    protected open fun all(): List<MutableMap<*, *>> = listOf(hours, sessions, apps, devices, events, reminders, settings, kvs, outboxRows)

    @Suppress("UNCHECKED_CAST")
    @Synchronized
    override fun <T> tx(block: () -> T): T {
        if (depth > 0) return block()
        val saved = all().map { LinkedHashMap(it) }
        val seq = nextSeq
        depth++
        try {
            return block()
        } catch (e: Throwable) {
            all().zip(saved).forEach { (m, s) -> (m as MutableMap<Any?, Any?>).apply { clear(); putAll(s) } }
            nextSeq = seq
            throw e
        } finally {
            depth--
        }
    }

    override fun hour(deviceId: String, appId: String, hourStart: Long) = hours["$deviceId|$appId|$hourStart"]
    override fun putHour(r: UsageHourRec) { hours[r.id] = r }
    override fun session(id: String) = sessions[id]
    override fun putSession(r: SessionRec) { sessions[r.id] = r }
    override fun app(appId: String) = apps[appId]
    override fun putApp(r: AppRec) { apps[r.appId] = r }
    override fun device(deviceId: String) = devices[deviceId]
    override fun putDevice(r: DeviceRec) { devices[r.deviceId] = r }
    override fun hasEvent(id: String) = id in events
    override fun addEvent(r: EventRec) { events.putIfAbsent(r.id, r) }
    private fun table(t: FieldTable) = if (t == FieldTable.REMINDER) reminders else settings
    override fun fields(table: FieldTable, id: String) = table(table)[id]
    override fun putFields(table: FieldTable, id: String, fields: Map<String, Field>) { table(table)[id] = LinkedHashMap(fields) }
    override fun kv(key: String) = kvs[key]
    override fun setKv(key: String, value: String) { kvs[key] = value }
    override fun queue(c: Change) { outboxRows[nextSeq++] = c }
    override fun outbox(limit: Int) = outboxRows.entries.take(limit).map { it.key to it.value }
    override fun dropOutbox(upToSeq: Long) { outboxRows.keys.removeAll { it <= upToSeq } }

    override fun allDevices() = devices.values.sortedBy { it.deviceId }
    override fun allApps() = apps.values.sortedBy { it.appId }
    override fun allFields(table: FieldTable) = table(table).entries.sortedBy { it.key }.map { it.key to it.value }
    override fun allEvents() = events.values.sortedWith(compareBy({ it.at }, { it.id }))
    override fun allHours() = hours.values.sortedWith(compareBy({ it.hourStart }, { it.deviceId }, { it.appId }))
    override fun allSessions() = sessions.values.sortedWith(compareBy({ it.start }, { it.id }))
}
