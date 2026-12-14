package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.Hlc
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonArray
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.net.ApiError
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.RecordMerge
import com.onelifestack.wellbeing.usage.LocalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId

/**
 * One round's outcome. [pulled]: log items fetched; [pushed]: changes the server accepted; [skipped]: changes it
 * skipped (already in the log, or stamped below the wipe point) plus those dropped here as unsendable; [changed]:
 * something pulled changed a row; [paused]: sync is off (here or on the server); [unlinked]: the server no longer
 * knows this device (register again: [Everyday.ensureDevice]).
 */
data class RoundResult(
    val paused: Boolean = false,
    val pulled: Int = 0,
    val pushed: Int = 0,
    val skipped: Int = 0,
    val changed: Boolean = false,
    val unlinked: Boolean = false,
)

/**
 * This phone's plain presence ping (`PUT /api/everyday/presence`, the web's `toPlainPresence`): in use, [usageUntil]
 * is its last input (now) and [inUseSince] when the app in front opened; idle, both null.
 */
data class Ping(val usageUntil: Long?, val inUseSince: Long?) {
    companion object {
        /** 2000-01-01, the earliest time the server takes. */
        const val MIN_MS = 946_684_800_000L

        /** The latest time the server takes: a year (366 days) past its clock. */
        const val AHEAD_MS = 366 * 24 * 60 * 60 * 1000L

        /**
         * The ping from the screen state ([inUse]) and the tracker's open session ([openStart]) at [now]; a time the
         * server would refuse (before 2000, more than [AHEAD_MS] ahead) is sent as null rather than failing the ping.
         */
        fun of(inUse: Boolean, openStart: Long?, now: Long): Ping {
            if (!inUse) return Ping(null, null)
            fun ok(t: Long?) = t?.takeIf { it in MIN_MS..(now + AHEAD_MS) }
            val until = ok(now)
            return Ping(until, ok(openStart ?: now)?.takeIf { until != null })
        }
    }
}

/**
 * Everyday sync of My Digital Well Being (plan p2a; the web's `wellbeing/sync.ts`, rule for rule). One round:
 *   choice   the person's sync choice (kv `everyday.sync`) off: nothing at all, not even a call
 *   list     the account's devices: this one missing = unlinked; its sync off = paused (no pull, no push)
 *   pull     the account's plain change log after the cursor (kv `everyday.cursor`), page by page, each merged
 *            ([RecordMerge]) with the cursor, the clock and the wipe point in one transaction ([take])
 *   prune    rows past the server's 13-month line ([Retention])
 *   push     the outbox in batches the server takes ([batches]); each batch leaves the outbox only once the server
 *            answered it, so a round killed half-way sends the rest next time and never a batch twice
 *   presence this phone's ping ([ping]: in use or idle), so the account's other devices route reminders (#13); a
 *            failed ping never fails the round (it is only fresh for 10 minutes anyway)
 * A 404 on a push = unlinked, once the device list confirms this device is gone (a bare 404 may be a missing route);
 * a 409 `sync_paused` anywhere = paused, the outbox kept. Anything else is thrown, 401 `device_unlinked` included
 * ([EverydayRunner] erases on it).
 *   clock    moves up to the stamps received (at most a day ahead: one bad clock can't drag ours for good) and to the
 *            account's wipe point however far ahead it is: the server skips any change stamped below it
 *   wipe     a wipe point newer than the last one seen (kv `everyday.wipedAt`) deletes every local everyday row and
 *            unsent change stamped at or before it ([forgetBefore]), once per wipe point
 * One round at a time, and never while the device is being set up or everything deleted ([Everyday.lock]). A round
 * ends after [timeoutMs] whatever the server does ([Everyday.TIMEOUT]), so a hung call never holds the lock for good.
 */
class EverydaySync(
    private val db: LocalStore,
    private val api: EverydayApi,
    private val deviceId: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val phoneZone: () -> ZoneId = ZoneId::systemDefault,
    /** This phone's presence for the round's ping; null: no ping. */
    private val ping: (suspend () -> Ping?)? = null,
    private val timeoutMs: Long = Everyday.TIMEOUT_MS,
) {
    suspend fun round(): RoundResult = Everyday.lock.withLock { Everyday.bounded(timeoutMs) { run() } }

    private suspend fun run(): RoundResult {
        var res = RoundResult()
        if (!db.tx { Everyday.syncChoice(db) }) return res.copy(paused = true)
        val mine = api.devices().find { it.id == deviceId } ?: return res.copy(unlinked = true)
        Everyday.keepName(db, mine) // renamed in the account since: this phone's device_meta follows
        if (!mine.sync) return res.copy(paused = true)
        try {
            // ---- pull ----
            var cursor = db.tx { db.kv(Everyday.CURSOR)?.toLongOrNull() } ?: 0L
            while (true) {
                val page = api.pull(cursor)
                val (changed, next) = take(page, cursor)
                res = res.copy(changed = res.changed || changed, pulled = res.pulled + page.items.size)
                if (page.items.isEmpty() || !page.more || next == cursor) break
                cursor = next
            }

            // copies of a starter reminder (one per device that onboarded before the fixed ids) fold into one, every
            // round: a read when there are none ([MergeStarters])
            if (db.tx { MergeStarters.run(db, deviceId, now()) }) res = res.copy(changed = true)

            db.tx { Retention.prune(db, now(), Retention.zone(db, phoneZone())) }

            // ---- push ----
            while (true) {
                val rows = db.tx { db.outbox(Outgoing.MAX_CHANGES) }
                if (rows.isEmpty()) break
                val (dropped, groups) = Outgoing.batches(rows)
                res = res.copy(skipped = res.skipped + dropped)
                for (g in groups) {
                    if (g.changes.isNotEmpty()) {
                        val r = try {
                            api.push(deviceId, g.changes)
                        } catch (e: ApiError) {
                            // only a push names this device, but a bare 404 `not_found` may also be a route this
                            // server doesn't have: the device list says whether this device is really gone
                            if (e.status == 404 && api.devices().none { it.id == deviceId }) return res.copy(unlinked = true)
                            throw e
                        }
                        res = res.copy(pushed = res.pushed + r.accepted, skipped = res.skipped + r.skipped)
                        // the server took this phone's changes: from now on an unlinked answer erases ([Everyday.everSynced])
                        db.tx { if (db.kv(Everyday.PUSHED) == null) db.setKv(Everyday.PUSHED, "1") }
                    }
                    db.tx { db.dropOutbox(g.upTo) }
                }
            }

            // ---- presence ----
            val here = try {
                ping?.invoke()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // this phone's state unreadable: no ping this round, the data is sent anyway
                null
            }
            here?.let { p ->
                try {
                    api.putPresence(deviceId, p.usageUntil, p.inUseSince)
                } catch (e: ApiError) {
                    if (Everyday.isSyncPaused(e) || Everyday.isUnlinked(e)) throw e // paused below; unlinked: erased
                    // anything else: the next round pings again; the data above is already sent
                }
            }
        } catch (e: ApiError) {
            if (Everyday.isSyncPaused(e)) return res.copy(paused = true) // switched off since the list: outbox kept
            throw e
        }
        return res
    }

    /** Merges one page and moves the cursor, the clock and the wipe point, in one transaction. */
    private fun take(page: EverydayPage, cursor: Long): Pair<Boolean, Long> {
        val last = maxOf(cursor, page.items.maxOfOrNull { it.seq } ?: cursor)
        val stamp = maxStamp(page.items.map { it.change }, now())
        val wipedAt = page.wipedAt?.takeIf { Everyday.SERVER_HLC.matches(it) }
        val changed = db.tx {
            var ch = false
            // this phone's own records under a former id: already here under the current one, not stored twice
            val former = Everyday.formerIds(db).toSet()
            for (it in page.items) {
                if (former.isNotEmpty() && Everyday.owners(it.change).any { o -> o in former }) continue
                ch = RecordMerge.apply(db, listOf(it.change)) || ch
            }
            if (stamp != null) Everyday.raiseClock(db, stamp)
            if (wipedAt != null) {
                val known = db.kv(Everyday.WIPED)
                if (known == null || Hlc.compare(wipedAt, known) > 0) {
                    db.setKv(Everyday.WIPED, wipedAt)
                    // followed however far ahead it is: the server skips every change stamped below it
                    Everyday.raiseClock(db, wipedAt)
                    forgetBefore(db, wipedAt)
                }
            }
            if (last != cursor) db.setKv(Everyday.CURSOR, last.toString())
            ch
        }
        return changed to last
    }

    companion object {
        private const val DAY = 24 * 60 * 60 * 1000L
        private val STAMP = Regex("^[0-9]{13}-[0-9]{4}-.*")

        /**
         * The largest stamp in received changes (change hlc and reminder/settings field `h`s) at most a day ahead of
         * [now] (the web's `maxStamp`), or null.
         */
        fun maxStamp(changes: List<Change>, now: Long): String? {
            var best: String? = null
            fun take(h: String?) {
                if (h == null || !STAMP.matches(h) || h.substring(0, 13).toLong() > now + DAY) return
                if (best == null || Hlc.compare(h, best!!) > 0) best = h
            }
            for (c in changes) {
                take(c.hlc)
                val b = c.body as? JsonObject ?: continue
                if (c.t == "reminder" || c.t == "settings") for (f in b.fields.values) take(((f as? JsonObject)?.get("h") as? JsonString)?.value)
            }
            return best
        }

        /**
         * Deletes this phone's everyday data stamped at or before [wipedAt] (a "delete everything" seen in the log):
         * usage hours, sessions, app_meta and device_meta by their hlc (a row with none is older than any stamp); a
         * reminder or settings row when no field was stamped after it; reminder events, which keep no stamp, by
         * their time against the wipe's; this phone's pickups, which keep no stamp either (as "delete everything" here
         * does), so the next device_meta doesn't publish them again; and unsent changes so stamped (the server would
         * skip them anyway).
         */
        fun forgetBefore(db: LocalStore, wipedAt: String) {
            db.dropStampedUpTo(wipedAt)
            db.clearPickups()
            for (table in FieldTable.entries) {
                for ((id, fields) in db.allFields(table)) {
                    if (fields.values.none { Hlc.compare(it.h, wipedAt) > 0 }) db.deleteFields(table, id)
                }
            }
            db.dropEventsUpTo(wipedAt.substring(0, 13).toLong())
            for ((seq, c) in db.outbox(Int.MAX_VALUE)) if (Hlc.compare(c.hlc, wipedAt) <= 0) db.deleteOutbox(seq)
        }
    }
}

/** The server's batch rules (`POST /api/everyday/changes`), so a change it would refuse never jams the outbox. */
object Outgoing {
    const val MAX_CHANGES = 500

    /** 900 KiB of JSON a batch, a little room left for the encoding. */
    const val MAX_BYTES = 900 * 1024 - 1024
    const val MAX_ID = 512
    private val HLC = Regex("^[0-9]{13}-[0-9]{4}-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** Why the server would refuse the whole batch over [c], or null. */
    fun problem(c: Change): String? = when {
        c.t !in Change.TYPES -> "unknown type"
        c.id.isEmpty() || c.id.length > MAX_ID -> "bad id"
        !HLC.matches(c.hlc) -> "bad hlc"
        c.body !is JsonObject -> "body not an object"
        '\u0000' in c.id || holdsNul(c.body) -> "holds a NUL character"
        else -> null
    }

    private fun holdsNul(v: JsonValue?): Boolean = when (v) {
        is JsonString -> '\u0000' in v.value
        is JsonArray -> v.items.any(::holdsNul)
        is JsonObject -> v.fields.any { (k, x) -> '\u0000' in k || holdsNul(x) }
        else -> false
    }

    class Group(val upTo: Long, val changes: List<Change>)

    /**
     * Outbox rows as batches within the server's limits, each with the last outbox seq it covers. A change the server
     * would refuse for good is dropped (counted), never sent; the last group may be empty (its rows all dropped) and
     * still lets go of them.
     */
    fun batches(rows: List<Pair<Long, Change>>): Pair<Int, List<Group>> {
        val groups = ArrayList<Group>()
        var cur = ArrayList<Change>()
        var bytes = 2
        var dropped = 0
        var upTo = 0L
        for ((seq, c) in rows) {
            val size = Json.stringify(c.toJson()).encodeToByteArray().size + 1
            val bad = problem(c) ?: if (size + 2 > MAX_BYTES) "too big" else null
            if (bad != null) {
                dropped++
            } else {
                if (cur.isNotEmpty() && (cur.size >= MAX_CHANGES || bytes + size > MAX_BYTES)) {
                    groups += Group(upTo, cur)
                    cur = ArrayList()
                    bytes = 2
                }
                cur += c
                bytes += size
            }
            upTo = seq
        }
        groups += Group(upTo, cur)
        return dropped to groups
    }
}

/**
 * This phone's everyday device on the account and the person's sync choice (the web's `wellbeing/session.ts`).
 *   device   kv `everyday.device`: the id every push is from, adopted once its sync matches the person's choice
 *   choice   kv `everyday.sync` ("on"/"off"), off until the person switches it on; a device unlinked from another
 *            device sets it back to off (a lost phone stays paused)
 */
object Everyday {
    const val DEVICE = "everyday.device"
    const val SYNC = "everyday.sync"
    const val CURSOR = "everyday.cursor"
    const val WIPED = "everyday.wipedAt"

    /** The account's name for this phone's device (the server's device list), for its `device_meta` ([LocalDevice.name]). */
    const val NAME = "everyday.name"

    /** Server ids this phone had before (newline-separated): their rows are already here under the current id. */
    const val FORMER_IDS = "everyday.formerIds"

    /** Set once a push was accepted by the server: this phone's own changes reached the account ([everSynced]). */
    const val PUSHED = "everyday.pushed"
    val SERVER_HLC = Regex("^[0-9]{13}-[0-9]{4}-server$")

    /**
     * What Settings says once, until sync is turned on again (kv; the job finds it while the app is closed). Holds a
     * kind ([NOTICE_UNLINKED], [NOTICE_REMOVED]), never the copy, so the wording can change without stranding a stored
     * notice; [noticeKind] reads one stored as copy by an earlier build.
     */
    const val NOTICE = "everyday.notice"
    const val NOTICE_UNLINKED = "unlinked"
    const val NOTICE_REMOVED = "removed"

    /**
     * The copy earlier builds stored in [NOTICE] (frozen: never edit these, they only recognise what is already on a
     * phone).
     */
    private const val LEGACY_UNLINKED = "This phone was unlinked from your account on another device, so its screen time and reminders were erased here and sync is off. Sign in again to turn sync back on."
    private const val LEGACY_REMOVED = "This phone was removed from your account. Sync is off; turn it on again."

    /** One round, device set-up or delete at a time: a re-key while a push runs would send old ids. */
    val lock = Mutex()

    /**
     * How long a round or a device set-up may hold [lock]: OkHttp ends each call after 30 s, this ends the whole of
     * it, so "delete everything" or the next round never waits on a hung server.
     */
    const val TIMEOUT_MS = 120_000L

    /** The [ApiError] code (status 0: no answer) of a round or set-up cut at [TIMEOUT_MS]. */
    const val TIMEOUT = "timeout"

    /**
     * [block], ended after [ms] as an [ApiError] (not a cancellation, which every caller passes on as "stopped", so
     * Settings would stay busy and the job would count it as cancelled).
     */
    internal suspend fun <T : Any> bounded(ms: Long, block: suspend () -> T): T =
        withTimeoutOrNull(ms) { block() } ?: throw ApiError(0, TIMEOUT, "OneLifeStack didn't answer in time. Try again.")

    fun syncChoice(db: LocalStore): Boolean = db.kv(SYNC) == "on"

    /**
     * The kind of notice kept for Settings ([NOTICE]), or null. A notice an earlier build stored as its copy is
     * rewritten as its kind here (once); anything else unknown is no notice.
     */
    fun noticeKind(db: LocalStore): String? = db.tx {
        when (val v = db.kv(NOTICE)) {
            null -> null
            NOTICE_UNLINKED, NOTICE_REMOVED -> v
            LEGACY_UNLINKED -> NOTICE_UNLINKED.also { db.setKv(NOTICE, it) }
            LEGACY_REMOVED -> NOTICE_REMOVED.also { db.setKv(NOTICE, it) }
            else -> null
        }
    }

    /** The notice for Settings, as the person reads it ([EverydayRunner.UNLINKED], [EverydayRunner.REMOVED]), or null. */
    fun notice(db: LocalStore): String? = when (noticeKind(db)) {
        NOTICE_UNLINKED -> EverydayRunner.UNLINKED
        NOTICE_REMOVED -> EverydayRunner.REMOVED
        else -> null
    }

    internal fun isSyncPaused(e: ApiError) = e.status == 409 && e.code == "sync_paused"

    /** 401 `device_unlinked`: this phone was unlinked from the account elsewhere ([eraseUnlinked]); any other 401 isn't. */
    fun isUnlinked(e: Throwable) = e is ApiError && e.status == 401 && e.code == ApiError.DEVICE_UNLINKED

    /**
     * This phone was unlinked from the account on another device or browser (401 `device_unlinked`): its everyday
     * data is erased here, as "delete everything" empties it (every everyday table and the outbox), with the device
     * id, former ids, cursor and last wipe point, and sync is off; [notice] says so once (until sync is turned on
     * again). One transaction. Only when this phone had an account device or the sync choice on, so a second answer
     * (the holder keeps saying it until someone signs in) erases nothing more and tells nothing twice. The local id
     * ([LocalDevice.KEY]) and the screen-time reader's state stay: what was read before isn't read again. Answers
     * whether it erased.
     */
    suspend fun eraseUnlinked(db: LocalStore, phoneZone: String? = null): Boolean = lock.withLock {
        db.tx {
            if (db.kv(DEVICE) == null && !syncChoice(db)) return@tx false
            val zone = keptZone(db)
            db.clearEveryday()
            for (k in listOf(DEVICE, FORMER_IDS, CURSOR, WIPED, PUSHED, NAME)) db.deleteKv(k)
            putZoneBack(db, zone, phoneZone)
            db.setKv(SYNC, "off")
            db.setKv(NOTICE, NOTICE_UNLINKED)
            // a read under way with the server's id is refused and reads again under the local one
            db.tracker()?.let { db.putTracker(it.copy(version = it.version + 1)) }
            true
        }
    }

    /**
     * Whether anything was ever exchanged with the account: a push the server accepted ([PUSHED]) or account data
     * pulled down here (a pull cursor). A phone that never synced has only local history, which an unlinked sign-in
     * must not erase. A device id, a former id, a wipe point or a queued change alone don't count: a first push that
     * failed leaves all of them while nothing reached the server (review of the #33 fixes).
     */
    fun everSynced(db: LocalStore): Boolean = db.kv(PUSHED) != null || db.kv(CURSOR) != null

    /** Raises this phone's clock (kv `st.hlc`) to [stamp] when that is later; never lowers it. */
    fun raiseClock(db: LocalStore, stamp: String) {
        val cur = db.kv(Own.HLC_KEY)
        if (cur == null || Hlc.compare(stamp, cur) > 0) db.setKv(Own.HLC_KEY, stamp)
    }

    /**
     * Makes sure this phone has a device on the account and answers its id. Order: the listed device marked `current`
     * (with a borrowed main-app token that is the main app's); else `register`; a 409 `already_registered` there
     * means one appeared meanwhile, so the list is read again. If the stored id is missing from the list (unlinked
     * elsewhere), the choice is set to off before anything else. A device id not yet stored gets the switch set to the
     * choice, then, in one transaction: [ReKey] from the old id (local UUID or previous server id) and [backfill].
     * Network failures are thrown; the whole of it ends after [timeoutMs] ([TIMEOUT]).
     */
    suspend fun ensureDevice(
        db: LocalStore,
        api: EverydayApi,
        name: String,
        now: () -> Long = System::currentTimeMillis,
        phoneZone: ZoneId = ZoneId.systemDefault(),
        timeoutMs: Long = TIMEOUT_MS,
    ): String = lock.withLock { bounded(timeoutMs) { setUp(db, api, name, now, phoneZone) } }

    private suspend fun setUp(db: LocalStore, api: EverydayApi, name: String, now: () -> Long, phoneZone: ZoneId): String {
        val (stored, chosen) = db.tx { db.kv(DEVICE) to syncChoice(db) }
        var want = chosen
        val listed = api.devices()
        var device = listed.find { it.current }
        if (stored != null && listed.none { it.id == stored }) {
            want = false
            if (chosen) db.tx { db.setKv(SYNC, "off") }
        }
        if (device == null) {
            device = try {
                api.register(name)
            } catch (e: ApiError) {
                if (e.status != 409 || e.code != "already_registered") throw e
                api.devices().find { it.current } ?: throw e // registered meanwhile (the main app, another start)
            }
        }
        keepName(db, device)
        if (device.id != stored) {
            // only ever switched on here (it is called once the person chose sync); never off on its own
            if (want && !device.sync) api.setSync(device.id, true)
            val id = device.id
            if (stored == null) {
                // first join: an account wiped earlier must not take the local-only history with it
                val wipedAt = api.pull(0).wipedAt?.takeIf { SERVER_HLC.matches(it) }
                db.tx {
                    ReKey.reKey(db, LocalDevice.id(db), id)
                    if (wipedAt != null) {
                        val known = db.kv(WIPED)
                        if (known == null || Hlc.compare(wipedAt, known) > 0) db.setKv(WIPED, wipedAt)
                        raiseClock(db, wipedAt)
                    }
                    renameOwnMeta(db, id, now())
                    backfill(db, id, now(), Retention.zone(db, phoneZone), wipedAt)
                }
            } else {
                // registered again: the server holds the history under the former id; only the outbox goes on
                db.tx {
                    ReKey.reKey(db, stored, id)
                    renameOwnMeta(db, id, now())
                    val former = formerIds(db)
                    if (stored !in former) db.setKv(FORMER_IDS, (former + stored).joinToString("\n"))
                }
            }
        }
        return device.id
    }

    /**
     * This phone's `device_meta`, written by a read before the join under its model's name, takes the account's name
     * ([NAME]) at once, so the first push and Home already show it (#40 item 3). In the join's transaction.
     */
    private fun renameOwnMeta(db: LocalStore, id: String, now: Long) {
        val n = db.kv(NAME) ?: return
        val d = db.device(id) ?: return
        if (d.name != n) Own.deviceMeta(db, id, n, d.tracking, d.usageUntil, d.pickups, now)
    }

    /** Keeps the account's name for this phone's device ([NAME]), if it has one. */
    fun keepName(db: LocalStore, device: DeviceView) {
        val n = device.name.trim().take(80)
        if (n.isNotEmpty()) db.tx { if (db.kv(NAME) != n) db.setKv(NAME, n) }
    }

    /** The server ids this phone had before ([FORMER_IDS]). */
    fun formerIds(db: LocalStore): List<String> = db.kv(FORMER_IDS)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    /**
     * The device a pulled change's record belongs to (`deviceId` in the body, or the device part of its id), for the
     * record types that have one; null for the rest.
     */
    internal fun owners(c: Change): List<String> {
        val d = ((c.body as? JsonObject)?.get("deviceId") as? JsonString)?.value
        val fromId = when (c.t) {
            "usage_hour", "session" -> c.id.substringBefore('|')
            "reminder_event" -> c.id.split('|').getOrNull(2)
            "device_meta" -> c.id
            else -> return emptyList()
        }
        return listOfNotNull(d, fromId)
    }

    /** Switches sync on or off for this device (the server's switch), and keeps the choice for a device added later. */
    suspend fun setSync(db: LocalStore, api: EverydayApi, deviceId: String, on: Boolean) {
        api.setSync(deviceId, on)
        db.tx { db.setKv(SYNC, if (on) "on" else "off") }
    }

    /**
     * "Delete everything": `DELETE /api/everyday` first; then, locally, the everyday tables and the outbox are emptied,
     * the cursor removed (the next pull starts at seq 0), and the answered wipe point raises the clock, so the next
     * own stamp is above it whatever this phone's wall time, and is kept as the last-seen wipe point. Device id and sync choice are
     * kept, and so is the reminder zone ([keptZone]; this phone's zone [phoneZone] when none was stored), stamped
     * again. Answers the wipe point.
     */
    suspend fun deleteEverything(
        db: LocalStore,
        api: EverydayApi,
        now: Long = System.currentTimeMillis(),
        phoneZone: String? = null,
    ): String = lock.withLock {
        val wipedAt = api.deleteAll()
        db.tx {
            val zone = keptZone(db)
            db.clearEveryday()
            db.deleteKv(CURSOR)
            db.deleteKv(WIPED)
            if (SERVER_HLC.matches(wipedAt)) {
                raiseClock(db, wipedAt)
                // folded here already: the next pull, seeing the same point, doesn't forget again what this phone
                // writes from now on (the zone guess below, which has the lowest stamp; pickups counted since)
                db.setKv(WIPED, wipedAt)
            }
            if (zone != null) {
                // the kept zone, stamped now: above the wipe point, and it goes up again
                Own.settings(db, self(db), mapOf(TIMEZONE to zone.v), now)
            } else if (phoneZone != null) {
                // a guess (review of #36, 3): the lowest stamp, so a zone the account gets from any device wins
                Own.settings(db, self(db), mapOf(TIMEZONE to JsonString(phoneZone)), now, madeUp = true)
            }
        }
        wipedAt
    }

    /**
     * The reminder zone is this phone's setting (device pass finding 2, owner ruling): every erase keeps it. Read
     * before the erase, inside its transaction.
     */
    private fun keptZone(db: LocalStore): Field? = db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.get(TIMEZONE)

    /**
     * After an erase with no wipe point (unlinked, on-phone delete): the zone goes back as it was (value and stamp).
     * None was stored: this phone's zone is guessed, as the #16/#20 rule, even signed in with sync on (an erase leaves
     * the account's zone out of reach here).
     *
     * The zone put back is not queued: after an unlinked erase there is no account device to send it from (a later
     * turn-on queues every stamped settings field, [backfill]); after the on-phone delete the server still holds it, as
     * the zone was never deleted there. The guess goes through [Own.settings], which queues only with an account
     * device ([NoOutbox]), with the lowest stamp, so the account's zone wins either way.
     */
    private fun putZoneBack(db: LocalStore, zone: Field?, phoneZone: String?) {
        if (zone != null) {
            db.putFields(FieldTable.SETTINGS, Own.SETTINGS_ID, mapOf(TIMEZONE to zone))
        } else if (phoneZone != null) {
            Own.settings(db, self(db), mapOf(TIMEZONE to JsonString(phoneZone)), 0, madeUp = true)
        }
    }

    /** The id this phone stamps with: the account device's, else the local one ([LocalDevice]). */
    private fun self(db: LocalStore): String =
        db.kv(DEVICE) ?: db.kv(LocalDevice.KEY) ?: java.util.UUID.randomUUID().toString().also { db.setKv(LocalDevice.KEY, it) }

    private const val TIMEZONE = "timezone"

    /**
     * Signed out, "Delete all screen-time data on this phone": the everyday tables and the outbox are emptied here only;
     * nothing is asked of the server. The device id, sync choice, cursor and wipe point stay, so a later sign-in goes on
     * from where it was (the server's copy is not pulled back down). A read under way is refused (its version
     * bumped) and reads again over the emptied tables.
     *
     * Known limit (PR #31 review, for the owner): with a device kept, the hour in progress at the delete is counted
     * again from zero, and once signed in that partial hour replaces the server's (newer stamp).
     */
    suspend fun deleteLocal(db: LocalStore, phoneZone: String? = null) = lock.withLock {
        db.tx {
            val zone = keptZone(db)
            db.clearEveryday()
            putZoneBack(db, zone, phoneZone)
            db.tracker()?.let { db.putTracker(it.copy(version = it.version + 1)) }
        }
    }

    /**
     * Queues this phone's own history, which was never queued while it had no account device ([NoOutbox]): its usage
     * hours, sessions and reminder events dated within the server's 13 months ([Retention]), its device_meta, the
     * app_meta it stamped (made up or a category it picked), and every stamped reminder and settings field (one change
     * per distinct stamp); then the fields kept unstamped ([Own.stampPending]). Each change carries the row's stored
     * stamp; reminder events keep none, so they share one fresh stamp (the web's `snapshot`). A change already queued
     * is not queued twice. Only for the first join from the local id: after a registration again the server already
     * holds the history under the former id.
     *
     * [wipedAt]: the account's wipe point when it was wiped before this phone joined (the clock already raised to it).
     * The server would skip anything stamped at or below it, and the first pull would delete it here, so every such
     * row (and one with no stamp) gets a fresh stamp, written to the row and its change; reminder and settings fields
     * so stamped (or unstamped) share one fresh stamp. Rows above it keep theirs.
     */
    fun backfill(db: LocalStore, self: String, now: Long, zone: ZoneId, wipedAt: String? = null) {
        val before = Retention.cutoff(now, zone)
        val queued = db.outbox(Int.MAX_VALUE).map { (_, c) -> Triple(c.t, c.id, c.hlc) }.toHashSet()
        fun q(c: Change) {
            if (queued.add(Triple(c.t, c.id, c.hlc))) db.queue(c)
        }
        fun stale(h: String?) = wipedAt != null && (h == null || Hlc.compare(h, wipedAt) <= 0)
        db.device(self)?.let { d ->
            val r = if (stale(d.hlc)) d.copy(hlc = Own.nextHlc(db, self, now)).also(db::putDevice) else d
            q(Own.deviceChange(r))
        }
        for (a in db.allApps()) {
            val h = a.hlc ?: continue
            if (h.length <= 19 || h.substring(19) != self) continue
            val r = if (stale(h)) a.copy(hlc = Own.nextHlc(db, self, now)).also(db::putApp) else a
            q(Own.appChange(r, r.hlc!!))
        }
        var fieldStamp: String? = null
        for (table in listOf(FieldTable.SETTINGS, FieldTable.REMINDER)) {
            for ((id, fields) in db.allFields(table)) {
                var f = fields
                if (wipedAt != null && fields.values.any { it.h.isEmpty() || stale(it.h) }) {
                    val h = fieldStamp ?: Own.nextHlc(db, self, now).also { fieldStamp = it }
                    f = fields.mapValues { (_, x) -> if (x.h.isEmpty() || stale(x.h)) x.copy(h = h) else x }
                    db.putFields(table, id, f)
                }
                for (c in fieldChanges(table.t, id, f)) q(c)
            }
        }
        val events = db.eventsOf(self).filter { it.at >= before }
        if (events.isNotEmpty()) {
            val h = Own.nextHlc(db, self, now)
            for (e in events) q(Own.eventChange(e, h))
        }
        for (r in db.hoursOf(self)) {
            if (r.hourStart < before) continue
            val x = if (stale(r.hlc)) r.copy(hlc = Own.nextHlc(db, self, now)).also(db::putHour) else r
            x.hlc?.let { q(Own.hourChange(x, it)) }
        }
        for (s in db.sessionsOf(self)) {
            if (s.start < before) continue
            val x = if (stale(s.hlc)) s.copy(hlc = Own.nextHlc(db, self, now)).also(db::putSession) else s
            x.hlc?.let { q(Own.sessionChange(x, it)) }
        }
        Own.stampPending(db, self, now)
    }

    /** A field-stamped row as changes whose `hlc` is every field's `h` (one change per distinct stamp; none unstamped). */
    private fun fieldChanges(t: String, id: String, fields: Map<String, Field>): List<Change> =
        fields.filterValues { it.h.isNotEmpty() }.entries.groupBy { it.value.h }.toSortedMap().map { (h, fs) ->
            Change(t, id, h, JsonObject(LinkedHashMap(fs.associate { (k, f) -> k to Own.fieldJson(f.v, h) })))
        }
}
