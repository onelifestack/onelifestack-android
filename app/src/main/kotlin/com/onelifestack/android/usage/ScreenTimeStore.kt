package com.onelifestack.android.usage

import com.onelifestack.android.sync.AppRec
import com.onelifestack.android.sync.SessionRec
import com.onelifestack.android.sync.UsageHourRec

/**
 * The rows screen time keeps, as a dumb store: Room + SQLCipher on the phone, maps in the tests. Every rule about
 * what a read writes lives in [ScreenTimeStore], so both run the same code.
 */
interface LocalStore {
    fun <T> tx(block: () -> T): T

    fun tracker(): TrackerState?
    fun putTracker(s: TrackerState)
    fun session(id: String): SessionRec?
    fun putSession(r: SessionRec)
    fun hour(deviceId: String, appId: String, hourStart: Long): UsageHourRec?
    fun putHour(r: UsageHourRec)
    fun app(appId: String): AppRec?
    fun putApp(r: AppRec)
    fun pickups(day: String): Int?
    fun putPickups(day: String, count: Int)

    /** Sessions (every device's) that ended before [before]. */
    fun dropSessions(before: Long)

    /** Sessions (every device's) overlapping [from]..[to], by start. */
    fun sessionsBetween(from: Long, to: Long): List<SessionRec>
    fun allApps(): List<AppRec>
}

/** [UsageStore] over a [LocalStore]: one read's results in one transaction, applied only over the version it read. */
class ScreenTimeStore(private val db: LocalStore) : UsageStore {
    override fun state(): TrackerState? = db.tracker()

    override fun apply(expectedVersion: Long?, batch: Batch): Boolean = db.tx {
        if (db.tracker()?.version != expectedVersion) return@tx false
        for (s in batch.sessions) {
            // a session already stored (a read that ran again over the same events) adds nothing, its hours included
            if (db.session(s.id) != null) continue
            db.putSession(SessionRec(s.id, s.deviceId, s.appId, s.start, s.end, null))
            for ((h, sec) in Hours.split(s.start, s.end)) {
                val cur = db.hour(s.deviceId, s.appId, h)
                db.putHour(UsageHourRec(s.deviceId, s.appId, h, minOf(3600, (cur?.seconds ?: 0) + sec), cur?.hlc))
            }
        }
        for ((day, n) in batch.pickups) db.putPickups(day, (db.pickups(day) ?: 0) + n)
        for (a in batch.apps) {
            val cur = db.app(a.appId)
            when {
                cur == null -> db.putApp(AppRec(a.appId, a.name, a.category, null))
                // stored under its package name for lack of a label: the label now, nothing else changes
                cur.name == a.appId && a.name != a.appId -> db.putApp(cur.copy(name = a.name))
            }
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
