package com.onelifestack.wellbeing.usage

import com.onelifestack.core.contract.Categories
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/** `session` (RECORDS.md): `{id, deviceId, appId, start, end}`. */
data class SessionRow(val id: String, val deviceId: String, val appId: String, val start: Long, val end: Long)

/** `app_meta` (RECORDS.md): `{appId, name, category}`. */
data class AppMeta(val appId: String, val name: String, val category: String)

/** One read's results, stored all together or not at all. */
class Batch(
    /** This phone's device id: every record of the read is its own. */
    val deviceId: String,
    /** Each new session adds its seconds to its UTC hours ([Hours.split]); one already stored adds nothing. */
    val sessions: List<SessionRow>,
    /** Pickups to add, by local day `YYYY-MM-DD`. */
    val pickups: Map<String, Int>,
    /** Apps seen for the first time (a made-up `app_meta`), or a label for one stored under its package name. */
    val apps: List<AppMeta>,
    val state: TrackerState,
    /** Sessions that ended before this are dropped (their hours stay): 30 days (spec 5.3). */
    val dropSessionsBefore: Long,
    /** When the read ran: the wall time of the records' stamps. */
    val now: Long,
)

/** Where screen time is kept (Room + SQLCipher on the phone, memory in the tests). */
interface UsageStore {
    fun state(): TrackerState?

    /** Stores [batch] only if the stored state's version is still [expectedVersion] (null: no state yet). */
    fun apply(expectedVersion: Long?, batch: Batch): Boolean

    /** Usage Access was off at a read: only the tracking flag changes, nothing is counted. */
    fun setTracking(t: Tracking, initial: TrackerState)

    fun sessions(from: Long, to: Long): List<SessionRow>

    fun pickups(day: String): Int?

    fun apps(): Map<String, AppMeta>
}

/** Today on this phone, for Home. */
data class Today(
    val day: LocalDate,
    val apps: List<AppToday>,
    val totalSeconds: Long,
    /** Null where the phone doesn't report screen on/off (below Android 9). */
    val pickups: Int?,
    val longestStretchMs: Long,
    val tracking: Tracking,
    /** Counted up to here (`device_meta.usageUntil`); null before the first read. */
    val usageUntil: Long?,
)

data class AppToday(val appId: String, val name: String, val category: String, val seconds: Long)

/**
 * Reads the events since the last read and stores what they add. Run on app open and by the 15-minute job; a late
 * job (Doze) just has more to read, from the system's own history. Never counts while Usage Access is off: no rows,
 * and the next read with access starts where the last good one stopped.
 *
 * One instance per process (single flight); the store's version check covers two processes.
 */
class UsageReader(
    private val source: UsageSource,
    private val store: UsageStore,
    private val deviceId: () -> String?,
    private val nowMs: () -> Long,
    /** When the phone last started (epoch ms): `currentTimeMillis - elapsedRealtime`. */
    private val bootMs: () -> Long,
    private val zone: () -> String,
    private val appName: (String) -> String?,
    private val ignored: () -> Set<String> = { emptySet() },
) {
    sealed interface Outcome {
        data class Read(val sessions: Int) : Outcome
        data object NoAccess : Outcome

        /** This phone has no device id yet (registration finishes later): nothing read, nothing lost. */
        data object NotRegistered : Outcome

        /** Another reader kept storing first; the next read picks it all up. */
        data object Busy : Outcome
    }

    private val mutex = Mutex()

    /** The state before any read: count from the start of today, in the zone the phone is in now. */
    private fun initial(now: Long): TrackerState {
        val z = zone()
        val log = ZoneLog.of(z)
        return TrackerState(eventsFrom = log.bounds(log.dayOf(now), now).first, zones = log)
    }

    suspend fun read(): Outcome = mutex.withLock {
        repeat(3) {
            val stored = store.state()
            val now = nowMs()
            val st = stored ?: initial(now)
            if (!source.hasAccess()) {
                store.setTracking(Tracking.NO_ACCESS, st)
                return Outcome.NoAccess
            }
            val id = deviceId() ?: return Outcome.NotRegistered
            val events = source.events(st.eventsFrom, now)
            // revoked while reading: the answer may be empty for that reason alone, so it counts for nothing
            if (!source.hasAccess()) {
                store.setTracking(Tracking.NO_ACCESS, st)
                return Outcome.NoAccess
            }
            // a zone change since the last read counts from that read on (the events don't say when it happened)
            val zones = st.zones.seen(st.readUntil ?: st.eventsFrom, zone())
            val out = Sessionizer.run(st.copy(zones = zones), events, now, bootMs(), ignored())
            val known = store.apps()
            val sessions = out.closed.map { s -> SessionRow("$id|${s.appId}|${s.start}", id, s.appId, s.start, s.end) }
            val pickups = if (source.screenEvents) out.screenOns.groupingBy { zones.dayOf(it).toString() }.eachCount() else emptyMap()
            // new apps, and apps stored under their package name for lack of a label that the phone now shows
            val newApps = (out.closed.map { it.appId } + listOfNotNull(out.state.front)).distinct()
                .mapNotNull { id ->
                    val k = known[id]
                    when {
                        k == null -> AppMeta(id, appName(id) ?: id, Categories.of(id))
                        k.name == id -> appName(id)?.let { k.copy(name = it) }
                        else -> null
                    }
                }
            val keepFrom = now - KEEP_SESSIONS_MS
            val next = out.state.copy(
                version = (stored?.version ?: 0) + 1,
                tracking = Tracking.OK,
                zones = zones.prunedBefore(keepFrom),
            )
            val batch = Batch(id, sessions, pickups, newApps, next, keepFrom, now)
            if (store.apply(stored?.version, batch)) return Outcome.Read(sessions.size)
        }
        Outcome.Busy
    }

    /**
     * Today so far: stored sessions plus the one still running, cut at the local midnight. The running one counts
     * only up to the last read with access ([TrackerState.readUntil]), never up to now: with access off, or the job
     * late, the time since is unknown, not use.
     */
    fun today(): Today {
        val now = nowMs()
        val st = store.state() ?: initial(now)
        val zones = st.zones.seen(now, zone())
        val day = zones.dayOf(now)
        val (from, to) = zones.bounds(day, now)
        val running = st.readUntil?.let { st.open(it) }
        // only this phone's: other devices' sessions arrive by sync into the same table
        val self = deviceId()
        val spans = store.sessions(from, to).filter { it.deviceId == self }.map { Span(it.appId, it.start, it.end) } +
            listOfNotNull(running)
        val perApp = LinkedHashMap<String, Long>()
        val inDay = mutableListOf<Pair<Long, Long>>()
        for (s in spans) {
            val ms = zones.splitDays(s.start, s.end)[day] ?: continue
            perApp[s.appId] = (perApp[s.appId] ?: 0L) + ms
            inDay += maxOf(s.start, from) to minOf(s.end, to)
        }
        val meta = store.apps()
        val apps = perApp.map { (app, ms) ->
            val m = meta[app]
            AppToday(app, m?.name ?: appName(app) ?: app, m?.category ?: Categories.of(app), ms / 1000)
        }.filter { it.seconds > 0 }.sortedByDescending { it.seconds }
        val total = apps.sumOf { it.seconds }
        return Today(
            day = day,
            apps = apps,
            totalSeconds = total,
            pickups = if (source.screenEvents) store.pickups(day.toString()) ?: 0 else null,
            // a stretch spans pauses under five minutes: never shown longer than the day's total (#40 item 16)
            longestStretchMs = minOf(Stretch.longest(inDay), total * 1000),
            tracking = st.tracking,
            usageUntil = st.readUntil,
        )
    }

    companion object {
        const val KEEP_SESSIONS_MS = 30L * 24 * 3_600_000L
    }
}
