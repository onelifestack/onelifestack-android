package com.onelifestack.wellbeing.usage

import com.onelifestack.core.contract.Change
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.wellbeing.sync.MemorySyncDb
import com.onelifestack.core.sync.SessionRec

/** [LocalStore] in memory (the synced rows of [MemorySyncDb] plus the reader's own). */
class MemoryLocalStore : MemorySyncDb(), LocalStore {
    val tracker = LinkedHashMap<Int, TrackerState>()
    val pickupRows = LinkedHashMap<String, Int>()

    override fun all() = super.all() + listOf(tracker, pickupRows)

    override fun tracker() = tracker[1]
    override fun putTracker(s: TrackerState) { tracker[1] = s }
    override fun pickups(day: String) = pickupRows[day]
    override fun pickupsFrom(fromDay: String) = pickupRows.filterKeys { it >= fromDay }.toSortedMap()
    override fun putPickups(day: String, count: Int) { pickupRows[day] = count }
    override fun dropSessions(before: Long) { sessions.values.removeAll { it.end < before } }
    override fun sessionsBetween(from: Long, to: Long): List<SessionRec> =
        sessions.values.filter { it.end > from && it.start < to }.sortedBy { it.start }
    override fun allApps(): List<AppRec> = apps.values.sortedBy { it.appId }

    // everyday sync (the interface methods added with it)
    override fun deleteHour(deviceId: String, appId: String, hourStart: Long) { hours.remove("$deviceId|$appId|$hourStart") }
    override fun deleteSession(id: String) { sessions.remove(id) }
    override fun deleteDevice(deviceId: String) { devices.remove(deviceId) }
    override fun deleteEvent(id: String) { events.remove(id) }
    override fun deleteFields(table: FieldTable, id: String) { (if (table == FieldTable.REMINDER) reminders else settings).remove(id) }
    override fun deleteKv(key: String) { kvs.remove(key) }
    override fun replaceOutbox(seq: Long, c: Change) { if (seq in outboxRows) outboxRows[seq] = c }
    override fun deleteOutbox(seq: Long) { outboxRows.remove(seq) }
    override fun outboxAfter(afterSeq: Long, limit: Int) =
        outboxRows.tailMap(afterSeq + 1).entries.take(limit).map { it.key to it.value }
    private fun upTo(h: String?, max: String) = h == null || h <= max
    override fun dropStampedUpTo(hlc: String) {
        hours.values.removeAll { upTo(it.hlc, hlc) }
        sessions.values.removeAll { upTo(it.hlc, hlc) }
        apps.values.removeAll { upTo(it.hlc, hlc) }
        devices.values.removeAll { upTo(it.hlc, hlc) }
    }
    override fun dropEventsUpTo(at: Long) { events.values.removeAll { it.at <= at } }
    override fun dropOlderThan(before: Long) {
        hours.values.removeAll { it.hourStart < before }
        sessions.values.removeAll { it.start < before }
        events.values.removeAll { it.at < before }
    }
    override fun clearPickups() { pickupRows.clear() }
    override fun clearEveryday() {
        listOf(hours, sessions, apps, devices, pickupRows, reminders, settings, events, outboxRows).forEach { it.clear() }
    }
}

/** The app's [ScreenTimeStore] over [MemoryLocalStore], with views and hooks for the tests. */
class MemoryUsageStore(val db: MemoryLocalStore = MemoryLocalStore()) : UsageStore {
    private val inner = ScreenTimeStore(db)
    var applies = 0

    /** Runs once at the start of the next [apply] (a second reader storing first). */
    var beforeApply: (() -> Unit)? = null

    var st: TrackerState?
        get() = db.tracker()
        set(v) { if (v == null) db.tracker.clear() else db.putTracker(v) }

    val sessionRows get() = db.sessions.mapValuesTo(LinkedHashMap()) { (_, s) -> SessionRow(s.id, s.deviceId, s.appId, s.start, s.end) }
    val hours get() = db.hours.values.associateTo(LinkedHashMap()) { Triple(it.deviceId, it.appId, it.hourStart) to it.seconds }
    val pickupRows get() = db.pickupRows
    val appRows get() = db.apps.mapValuesTo(LinkedHashMap()) { (_, a) -> AppMeta(a.appId, a.name, a.category) }

    override fun state() = inner.state()

    override fun apply(expectedVersion: Long?, batch: Batch): Boolean {
        beforeApply?.let { beforeApply = null; it() }
        return inner.apply(expectedVersion, batch).also { if (it) applies++ }
    }

    override fun setTracking(t: Tracking, initial: TrackerState) = inner.setTracking(t, initial)
    override fun sessions(from: Long, to: Long) = inner.sessions(from, to)
    override fun pickups(day: String) = inner.pickups(day)
    override fun apps() = inner.apps()

    fun secondsOf(app: String) = hours.filterKeys { it.second == app }.values.sum()
}
