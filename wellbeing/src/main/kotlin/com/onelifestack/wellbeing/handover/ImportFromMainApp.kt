package com.onelifestack.wellbeing.handover

import com.onelifestack.core.contract.Hlc
import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.handover.Handover
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.RecordMerge
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.Retention
import com.onelifestack.wellbeing.usage.LocalStore
import java.time.ZoneId

/** The main app (com.onelifestack.app) as this app reaches it: its handover provider ([Handover]). */
interface MainApp {
    sealed interface Lookup {
        /** Not on this phone (or not signed with the OneLifeStack key: not ours). */
        data object Absent : Lookup

        /** On this phone but nothing could be asked: a build from before the handover, or it didn't answer. */
        data object Unknown : Lookup

        data class Answered(val state: Handover.State) : Lookup
    }

    fun lookup(): Lookup
    fun page(kind: Handover.Kind, after: String?): Handover.Page

    /** Tells the main app the import is stored: it stops its reminders and hides screen time. */
    fun imported()

    /** Tells the main app this app's sync was just turned [on] or off ([Handover.SYNC], [MainAppSync]). */
    fun syncChanged(on: Boolean)
}

/**
 * p2b Task 4: the main app's screen-time history and reminders come over once (on this app's start), filed under this
 * phone's own device id, then the main app is told ([MainApp.imported]). Two marks in this app's store: [DONE] (written
 * in the same transaction as the rows, so a kill leaves all or nothing) and [TOLD] (the main app knows); an import
 * done but not told is told on the next start without reading anything again.
 *
 * Every write goes through [Own], so it is stamped by this phone and queued when the phone is on an account (the
 * store's NoOutbox keeps it otherwise, and the first join queues the history). Nothing is written twice, so a run again
 * changes nothing and queues nothing:
 *   hours      kept when this app already counted at least as much of that hour (both apps read the same system log)
 *   sessions   by id `<thisDevice>|<appId>|<start>`, kept when one already ends as late or later
 *   app names  only for apps not known here, or known only by a guess while the main app's was picked by the person
 *   pickups    the larger count of the day
 *   reminders  the main app's values win (field by field, as an edit: only changed fields are stamped); deleted ones stay
 *              out. Its custom reminders keep their ids, so they are the same reminders
 *   settings   the same, for the time zone, quiet hours and display name
 *   events     this phone's own `reminder_event`s, so a slot the main app already showed stays closed here
 * A main app that forgot the handover (reinstalled) is imported from again ([MainAppReminders.check]), usage and events
 * only ([FIRST]). Rows older than the 13-month line ([Retention]) stay behind. Other devices' rows stay too: they come through sync.
 */
class ImportFromMainApp(
    private val store: () -> LocalStore,
    private val main: MainApp,
    private val self: () -> String,
    private val now: () -> Long,
    private val zone: () -> ZoneId,
    private val ready: () -> Boolean = { true },
    /**
     * The person said yes on Home's handover card ([HandoverOffer.Ask], kv [AGREED]). Not asked again when the main
     * app was handed over before (this app's data cleared, review #5): that import runs by itself.
     */
    private val agreed: () -> Boolean = { true },
    /** A monotonic clock (ms) for [deadlineMs]; not [now], which stamps rows. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The whole read may take this long; past it nothing is written and the next run starts over. */
    private val deadlineMs: Long = DEADLINE_MS,
) {
    sealed interface Result {
        /** No main app here: nothing read, nothing written. */
        data object NoMainApp : Result

        /** The main app can't be asked (too old, or no answer): nothing written; tried again on the next start. */
        data object NotYet : Result

        data object AlreadyDone : Result

        /** The main app's pages took longer than the deadline: nothing written, nothing told; the next run tries again. */
        data object TooSlow : Result

        /** Imported earlier; the main app was told only now. */
        data object Told : Result

        data class Imported(val rows: Int, val told: Boolean) : Result
    }

    fun run(): Result {
        val db = store()
        val (done, told) = db.tx { (db.kv(DONE) != null) to (db.kv(TOLD) != null) }
        if (done && told) return Result.AlreadyDone
        val state = when (val l = main.lookup()) {
            MainApp.Lookup.Absent -> return Result.NoMainApp
            MainApp.Lookup.Unknown -> return Result.NotYet
            is MainApp.Lookup.Answered -> l.state
        }
        // the main app stops counting and reminding once told: not before this app can do both
        if (!ready()) return Result.NotYet
        if (done) return if (tell(db)) Result.Told else Result.NotYet
        // the first handover waits for the person's yes on Home; one already handed over there doesn't ask again
        if (!state.handedOver && !agreed()) return Result.NotYet
        // nothing there (signed out, never used): told now, it would stay handed over once it signs in
        if (!state.hasData) return Result.NotYet
        // read everything first (cross-process, may take a moment), then write it in one transaction
        // imported before (a main app that forgot the handover): its reminders and settings are this app's now
        val again = db.tx { db.kv(FIRST) != null }
        val kinds = if (again) Handover.Kind.entries - setOf(Handover.Kind.REMINDERS, Handover.Kind.SETTINGS) else Handover.Kind.entries
        val until = clock() + deadlineMs
        val read = try {
            kinds.associateWith { readAll(it, until) }
        } catch (e: TooSlowException) {
            return Result.TooSlow
        }
        val me = self()
        val t = now()
        val n = db.tx {
            val written = write(db, me, t, read, keepStamps = state.handedOver)
            if (!again) db.setKv(FIRST, t.toString())
            // the main app sent this phone's screen time to the account: with sync off here, Home says it no longer goes
            if (state.syncOn) db.setKv(MAIN_SYNC, "true")
            db.setKv(DONE, t.toString())
            written
        }
        return Result.Imported(n, tell(db))
    }

    private fun tell(db: LocalStore): Boolean = try {
        main.imported()
        db.tx { db.setKv(TOLD, now().toString()) }
        true
    } catch (e: Exception) { // told on the next start
        false
    }

    private class TooSlowException : Exception()

    /** Every page of [kind]; past [until] ([clock]) it stops (a binder call can't be cut short: checked between pages). */
    private fun readAll(kind: Handover.Kind, until: Long): List<Handover.Row> {
        val out = ArrayList<Handover.Row>()
        var after: String? = null
        do {
            if (clock() > until) throw TooSlowException()
            val p = main.page(kind, after)
            if (clock() > until) throw TooSlowException()
            out += p.rows
            check(p.next == null || p.next != after) { "the main app's pages don't move on" }
            after = p.next
        } while (after != null)
        return out
    }

    /**
     * Keeps [theirs]' fields (with the main app's own stamps) where this store has none or an older one; nothing is
     * restamped or queued. For a re-import after the handover: the main app's copy may be months old, and stamped now
     * it would beat newer edits on the account (review of the PR #30 fixes, finding 1).
     */
    private fun keepOlder(db: LocalStore, me: String, table: com.onelifestack.core.sync.FieldTable, id: String, theirs: Map<String, com.onelifestack.core.sync.Field>, names: Collection<String>): Boolean {
        val merged = LinkedHashMap(db.fields(table, id).orEmpty())
        var any = false
        for ((k, f) in theirs) {
            if (k !in names) continue
            val here = merged[k]
            if (here != null && here.v == f.v) continue // the same value: left as it is (a run again changes nothing)
            // this phone's own value here (a starter its onboarding wrote after a reinstall) or a guess loses, as on the
            // first import; one from another device stays when it is newer
            val ownOrGuess = here != null && (here.h.isEmpty() || here.h.startsWith(MADE_UP) || here.h.split('-', limit = 3).getOrNull(2) == me)
            if (here == null || ownOrGuess || (f.h.isNotEmpty() && Hlc.compare(f.h, here.h) > 0)) {
                merged[k] = f
                any = true
            }
        }
        if (any) db.putFields(table, id, merged)
        return any
    }

    private fun write(db: LocalStore, me: String, t: Long, read: Map<Handover.Kind, List<Handover.Row>>, keepStamps: Boolean = false): Int {
        val before = Retention.cutoff(t, zone())
        var n = 0
        fun rows(k: Handover.Kind) = read[k].orEmpty()
        for (h in rows(Handover.Kind.HOURS).filterIsInstance<Handover.Hour>()) {
            if (h.hourStart < before) continue
            val cur = db.hour(me, h.appId, h.hourStart)
            if (cur != null && cur.seconds >= h.seconds) continue
            Own.hour(db, me, h.appId, h.hourStart, h.seconds, t)
            n++
        }
        for (s in rows(Handover.Kind.SESSIONS).filterIsInstance<Handover.Session>()) {
            if (s.start < before) continue
            val id = "$me|${s.appId}|${s.start}"
            val cur = db.session(id)
            if (cur != null && cur.end >= s.end) continue
            Own.session(db, SessionRec(id, me, s.appId, s.start, s.end, null), t)
            n++
        }
        for (a in rows(Handover.Kind.APPS).filterIsInstance<Handover.App>()) {
            val cur = db.app(a.appId)
            val curMadeUp = cur?.hlc?.startsWith(MADE_UP) != false
            if (cur != null && (a.madeUp || !curMadeUp)) continue
            val r = AppRec(a.appId, a.name, a.category, if (a.madeUp) Own.madeUpHlc(me) else Own.nextHlc(db, me, t))
            db.putApp(r)
            db.queue(Own.appChange(r, r.hlc!!))
            n++
        }
        // today's (and any later) pickups are this app's own read's: it counts from midnight on its first read
        val today = java.time.Instant.ofEpochMilli(t).atZone(zone()).toLocalDate().toString()
        for (p in rows(Handover.Kind.PICKUPS).filterIsInstance<Handover.Pickups>()) {
            if (p.day >= today) continue
            if ((db.pickups(p.day) ?: -1) >= p.count) continue
            db.putPickups(p.day, p.count)
            n++
        }
        for (r in rows(Handover.Kind.REMINDERS).filterIsInstance<Handover.Fields>()) {
            val cur = db.fields(com.onelifestack.core.sync.FieldTable.REMINDER, r.id)
            // deleted there: brought over only to delete the copy here (a starter this app's onboarding wrote too)
            if ((r.fields["deleted"]?.v as? JsonBool)?.value == true && cur == null) continue
            if (keepStamps) {
                if (keepOlder(db, me, com.onelifestack.core.sync.FieldTable.REMINDER, r.id, r.fields, RecordMerge.REMINDER_FIELDS)) n++
                continue
            }
            // the main app's value wins over this phone's own and over older ones; a newer one synced in from another
            // device stays (the main app may not have pulled it yet)
            val values = r.fields.filter { (k, f) -> k in RecordMerge.REMINDER_FIELDS && !newerFromElsewhere(cur?.get(k), f.h, me) }
                .mapValues { it.value.v }
            if (values.all { (k, v) -> cur?.get(k)?.v == v }) continue
            Own.reminder(db, me, r.id, values, t)
            n++
        }
        for (s in rows(Handover.Kind.SETTINGS).filterIsInstance<Handover.Fields>()) {
            if (s.id != Own.SETTINGS_ID) continue
            if (keepStamps) {
                if (keepOlder(db, me, com.onelifestack.core.sync.FieldTable.SETTINGS, Own.SETTINGS_ID, s.fields, RecordMerge.SETTINGS_FIELDS)) n++
                continue
            }
            // a stamp the main app made up (its zone guess) stays a guess here: it never beats a real value
            val (guesses, real) = s.fields.filterKeys { it in RecordMerge.SETTINGS_FIELDS }.entries.partition { it.value.h.startsWith(MADE_UP) || it.value.h.isEmpty() }
            val cur = db.fields(com.onelifestack.core.sync.FieldTable.SETTINGS, Own.SETTINGS_ID).orEmpty()
            val changed = real.filter { (k, f) -> cur[k]?.v != f.v && (cur[k] == null || cur[k]!!.h.startsWith(MADE_UP) || cur[k]!!.h.isEmpty() || Hlc.compare(f.h, cur[k]!!.h) > 0) }
            if (changed.isNotEmpty()) {
                Own.settings(db, me, changed.associate { it.key to it.value.v }, t)
                n++
            }
            val guessed = guesses.filter { (k, _) -> k !in cur }
            if (guessed.isNotEmpty()) {
                Own.settings(db, me, guessed.associate { it.key to it.value.v }, t, madeUp = true)
                n++
            }
        }
        for (e in rows(Handover.Kind.EVENTS).filterIsInstance<Handover.Event>()) {
            if (e.at < before || e.action !in RecordMerge.ACTIONS) continue
            if (db.hasEvent("${e.reminderId}|${e.slot}|$me|${e.action}|${e.at}")) continue
            Own.event(db, me, e.reminderId, e.slot, e.action, e.at, t)
            n++
        }
        return n
    }

    /** [here] was stamped by another device (not this phone, not made up, not pending) later than [theirs]. */
    private fun newerFromElsewhere(here: com.onelifestack.core.sync.Field?, theirs: String, me: String): Boolean {
        val h = here?.h ?: return false
        if (h.isEmpty() || h.startsWith(MADE_UP)) return false
        if (h.split('-', limit = 3).getOrNull(2) == me) return false
        return Hlc.compare(h, theirs) > 0
    }

    companion object {
        /** kv: when the import was stored (epoch ms). */
        const val DONE = "handover.imported"

        /** kv: when the main app was told (epoch ms). */
        const val TOLD = "handover.told"

        /**
         * kv: when the first import was stored; never dropped. A later import (the main app forgot the handover:
         * [MainAppReminders.check]) brings usage and events only, so the reminders and settings edited here since stay.
         */
        const val FIRST = "handover.first"

        /** kv: when the person said yes on Home's handover card (epoch ms). */
        const val AGREED = "handover.agreed"

        /** kv: "true" when the main app synced this phone's screen time at the yes or the import ([HandoverOffer]). */
        const val MAIN_SYNC = "handover.main_sync"

        /** How long one import may spend reading the main app's pages. */
        const val DEADLINE_MS = 120_000L

        private const val MADE_UP = "0000000000000-"
    }
}

/**
 * One reminder, one notification per slot on this phone (#15 fix 2, plan Review Focus 4): while the main app still
 * shows reminders, the ones it shows are left to it. A main app that answers is left exactly the ids it shows, until
 * it is told the import is done (then it shows none and this app shows them all). One that can't be asked (an older
 * build, no answer in time) is left none: this app fails open and shows its own, so a slot may show twice, never
 * not at all (review #3).
 */
object MainAppReminders {
    /** Was the main app told the import is done ([ImportFromMainApp.TOLD])? */
    fun told(db: LocalStore): Boolean = db.tx { db.kv(ImportFromMainApp.TOLD) != null }

    /**
     * One reminder check's rule, from this app's marks in [db] and the main app's answer [lookup]. Once told, a main
     * app that doesn't answer (or isn't here) shows nothing, so this app shows them all. A told main app that answers
     * it wasn't handed over was reinstalled or had its data cleared: its reminders are on again. The marks are dropped
     * so the next start imports again (no duplicates: [ImportFromMainApp] is idempotent) and tells it again; until then
     * the reminders it shows are left to it. [forgot] is called when the marks are dropped. [toldWhenAsked]: [told] read
     * before [lookup] was asked.
     */
    fun check(db: LocalStore, lookup: MainApp.Lookup, toldWhenAsked: Boolean = told(db), forgot: () -> Unit = {}): (String) -> Boolean {
        if (told(db)) {
            // told while it was being asked: its answer is from before, not a sign it forgot
            if (!toldWhenAsked) return { _ -> false }
            val a = lookup as? MainApp.Lookup.Answered ?: return { _ -> false }
            if (a.state.handedOver) return { _ -> false }
            db.tx {
                db.deleteKv(ImportFromMainApp.TOLD)
                db.deleteKv(ImportFromMainApp.DONE)
            }
            forgot()
        }
        return leftTo(lookup)
    }

    /**
     * The ids left to the main app. One that can't be asked (too old, no answer in time, not started) is left none:
     * this app shows its own (review #3: a rare duplicate is acceptable, silence is not).
     */
    fun leftTo(lookup: MainApp.Lookup): (String) -> Boolean = when (lookup) {
        MainApp.Lookup.Absent -> { _ -> false }
        MainApp.Lookup.Unknown -> { _ -> false }
        is MainApp.Lookup.Answered -> if (lookup.state.remindersOn) lookup.state.reminderIds::contains else { _ -> false }
    }
}
