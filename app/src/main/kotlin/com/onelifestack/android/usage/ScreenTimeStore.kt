package com.onelifestack.android.usage

import com.onelifestack.android.sync.Own
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.SyncDb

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

    // ---- the handover's pages (p2b Task 4): keyset reads, each after the last key read, in key order, at most [limit].
    // The phone's database answers them with an index range (WHERE key > last ORDER BY key LIMIT n); these defaults
    // are the same rule over the whole table, for the memory store of the tests.

    /** [device]'s usage hours after ([appId], [hourStart]), by app then hour (the primary key's order). */
    fun hoursAfter(device: String, appId: String, hourStart: Long, limit: Int): List<com.onelifestack.core.sync.UsageHourRec> =
        allHours().filter { it.deviceId == device && (it.appId > appId || (it.appId == appId && it.hourStart > hourStart)) }
            .sortedWith(compareBy({ it.appId }, { it.hourStart })).take(limit)

    /** [device]'s sessions after the id [after], by id. */
    fun sessionsAfter(device: String, after: String, limit: Int): List<SessionRec> =
        allSessions().filter { it.deviceId == device && it.id > after }.sortedBy { it.id }.take(limit)

    /** [device]'s reminder events after the id [after], by id. */
    fun eventsAfter(device: String, after: String, limit: Int): List<com.onelifestack.core.sync.EventRec> =
        allEvents().filter { it.deviceId == device && it.id > after }.sortedBy { it.id }.take(limit)

    /** App names after [after], by app id. */
    fun appsAfter(after: String, limit: Int): List<com.onelifestack.core.sync.AppRec> =
        allApps().filter { it.appId > after }.sortedBy { it.appId }.take(limit)

    /** Pickups by day after the day [after]. */
    fun pickupsAfter(after: String, limit: Int): List<Pair<String, Int>> =
        pickupsFrom("").filterKeys { it > after }.toSortedMap().entries.take(limit).map { it.key to it.value }

    /** Any usage hour of [device] (one row looked at, not the table). */
    fun hasHourOf(device: String): Boolean = allHours().any { it.deviceId == device }

    /** Any reminder stored. */
    fun hasReminder(): Boolean = allFields(com.onelifestack.core.sync.FieldTable.REMINDER).isNotEmpty()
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
