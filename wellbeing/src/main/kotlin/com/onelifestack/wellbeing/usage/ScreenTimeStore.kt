package com.onelifestack.wellbeing.usage

import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.core.contract.Change
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.core.sync.UsageHourRec

/**
 * The rows screen time keeps, as a dumb store: Room + SQLCipher on the phone, maps in the tests. Every rule about
 * what a read writes lives in [ScreenTimeStore] and [Own], so both run the same code.
 */
interface LocalStore : SyncDb {
    fun tracker(): TrackerState?
    fun putTracker(s: TrackerState)
    fun pickups(day: String): Int?
    fun putPickups(day: String, count: Int)

    /** This device's pickups by day, from [fromDay] (`YYYY-MM-DD`) on. */
    fun pickupsFrom(fromDay: String): Map<String, Int>

    /** Sessions (every device's) that ended before [before]. */
    fun dropSessions(before: Long)

    /** Sessions (every device's) overlapping [from]..[to], by start. */
    fun sessionsBetween(from: Long, to: Long): List<SessionRec>

    /** Usage hours (every device's) starting in [from]..[to) (the screens read weeks, not everything). */
    fun hoursBetween(from: Long, to: Long): List<com.onelifestack.core.sync.UsageHourRec> =
        allHours().filter { it.hourStart in from until to }

    /** Reminder events at or after [from] (the reminder checks read two days, not every event ever). */
    fun eventsFrom(from: Long): List<com.onelifestack.core.sync.EventRec> = allEvents().filter { it.at >= from }

    // ---- everyday sync (sync/EverydaySync.kt, sync/ReKey.kt, sync/Retention.kt): plain row operations, the rules
    // about which rows are Kotlin's

    /** One device's usage hours, sessions and reminder events (re-key, history backfill). */
    fun hoursOf(deviceId: String): List<UsageHourRec> = allHours().filter { it.deviceId == deviceId }
    fun sessionsOf(deviceId: String): List<SessionRec> = allSessions().filter { it.deviceId == deviceId }
    fun eventsOf(deviceId: String): List<EventRec> = allEvents().filter { it.deviceId == deviceId }

    fun deleteHour(deviceId: String, appId: String, hourStart: Long)
    fun deleteSession(id: String)
    fun deleteDevice(deviceId: String)
    fun deleteEvent(id: String)
    fun deleteFields(table: FieldTable, id: String)
    fun deleteKv(key: String)

    /** Puts [c] in place of the outbox change at [seq], keeping its place in the order. */
    fun replaceOutbox(seq: Long, c: Change)
    fun deleteOutbox(seq: Long)

    /** Up to [limit] outbox changes after [afterSeq], in order (one page; a long outbox is never read whole). */
    fun outboxAfter(afterSeq: Long, limit: Int): List<Pair<Long, Change>>

    /** Usage hours, sessions, app_meta and device_meta (every device's) with no stamp or one ≤ [hlc]. */
    fun dropStampedUpTo(hlc: String)

    /** Reminder events (every device's) at or before [at]. */
    fun dropEventsUpTo(at: Long)

    /** Usage hours with hourStart, sessions with start, reminder events with at before [before] (every device's). */
    fun dropOlderThan(before: Long)

    /** This phone's pickups (they carry no stamp: a wipe takes them all). */
    fun clearPickups()

    /** Empties every everyday table (the synced ones, this phone's pickups) and the outbox. */
    fun clearEveryday()
}

/**
 * [UsageStore] over a [LocalStore]: one read's results in one transaction, applied only over the version it read.
 * Every row a read writes is this phone's own record, stamped and queued for sync ([Own]) in that transaction.
 */
class ScreenTimeStore(private val db: LocalStore) : UsageStore {
    override fun state(): TrackerState? = db.tracker()

    override fun apply(expectedVersion: Long?, batch: Batch): Boolean = db.tx {
        if (db.tracker()?.version != expectedVersion) return@tx false
        val added = LinkedHashMap<Pair<String, Long>, Int>() // (appId, hourStart) -> seconds this read adds
        for (s in batch.sessions) {
            // a session already stored (a read that ran again over the same events) adds nothing, its hours included
            if (db.session(s.id) != null) continue
            Own.session(db, SessionRec(s.id, s.deviceId, s.appId, s.start, s.end, null), batch.now)
            for ((h, sec) in Hours.split(s.start, s.end)) added.merge(s.appId to h, sec, Int::plus)
        }
        // one usage_hour record (and one outbox change) per hour a read touched, however many sessions fell in it
        for ((k, sec) in added) {
            val (app, h) = k
            val cur = db.hour(batch.deviceId, app, h)?.seconds ?: 0
            Own.hour(db, batch.deviceId, app, h, minOf(3600, cur + sec), batch.now)
        }
        for ((day, n) in batch.pickups) db.putPickups(day, (db.pickups(day) ?: 0) + n)
        for (a in batch.apps) {
            if (db.app(a.appId) == null) Own.madeUpApp(db, batch.deviceId, a.appId, a.name) else Own.appLabel(db, batch.deviceId, a.appId, a.name)
        }
        db.dropSessions(batch.dropSessionsBefore)
        db.putTracker(batch.state)
        true
    }

    override fun setTracking(t: Tracking, initial: TrackerState) = db.tx {
        val cur = db.tracker() ?: initial
        db.putTracker(cur.copy(version = cur.version + 1, tracking = t))
    }

    override fun sessions(from: Long, to: Long) =
        db.sessionsBetween(from, to).map { SessionRow(it.id, it.deviceId, it.appId, it.start, it.end) }

    override fun pickups(day: String) = db.pickups(day)

    override fun apps() = db.allApps().associate { it.appId to AppMeta(it.appId, it.name, it.category) }
}
