package com.onelifestack.android.handover

import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.LocalStore
import com.onelifestack.core.handover.Handover
import com.onelifestack.core.sync.FieldTable

/**
 * What this app hands over to My Digital Well Being (p2b Task 4), read-only: this phone's own usage hours, sessions,
 * pickups and reminder events (other devices' rows stay: the wellbeing app gets those through its own sync), the app
 * names and categories, and the account's reminders and settings as they are stored here. Pure over [LocalStore].
 */
object HandoverExport {
    fun rows(db: LocalStore, self: String, kind: Handover.Kind): List<Handover.Row> = db.tx {
        when (kind) {
            Handover.Kind.HOURS -> db.allHours().filter { it.deviceId == self }.map { Handover.Hour(it.appId, it.hourStart, it.seconds) }
            Handover.Kind.SESSIONS -> db.allSessions().filter { it.deviceId == self }.map { Handover.Session(it.appId, it.start, it.end) }
            Handover.Kind.APPS -> db.allApps().map { Handover.App(it.appId, it.name, it.category, madeUp = it.hlc?.startsWith(MADE_UP) != false) }
            Handover.Kind.PICKUPS -> db.pickupsFrom("").map { (day, n) -> Handover.Pickups(day, n) }
            Handover.Kind.REMINDERS -> db.allFields(FieldTable.REMINDER).map { (id, f) -> Handover.Fields(id, f) }
            Handover.Kind.SETTINGS -> db.allFields(FieldTable.SETTINGS).map { (id, f) -> Handover.Fields(id, f) }
            Handover.Kind.EVENTS -> db.allEvents().filter { it.deviceId == self }.map { Handover.Event(it.reminderId, it.slot, it.action, it.at) }
        }
    }

    /**
     * One page of [kind] after the cursor [after], as the provider answers it (review #6): a keyset read of at most
     * [limit] + 1 rows (the one more says whether a next page exists), never the whole table per page. The cursor is
     * this app's own (the wellbeing app only sends back the `next` it was given): the table's key, as text. Reminders
     * and settings are a few rows each and are paged over in memory.
     */
    fun page(db: LocalStore, self: String, kind: Handover.Kind, after: String?, limit: Int = Handover.PAGE_ROWS): String = db.tx {
        val n = limit + 1
        val a = after ?: ""
        val got: List<Pair<String, Handover.Row>> = when (kind) {
            Handover.Kind.HOURS -> {
                // cursor "appId|hourStart" (the hour last: an app id is never split by it)
                val h = if (after == null) Long.MIN_VALUE else after.substringAfterLast('|').toLong()
                db.hoursAfter(self, if (after == null) "" else after.substringBeforeLast('|'), h, n)
                    .map { "${it.appId}|${it.hourStart}" to Handover.Hour(it.appId, it.hourStart, it.seconds) }
            }
            Handover.Kind.SESSIONS -> db.sessionsAfter(self, a, n).map { it.id to Handover.Session(it.appId, it.start, it.end) }
            Handover.Kind.EVENTS -> db.eventsAfter(self, a, n).map { it.id to Handover.Event(it.reminderId, it.slot, it.action, it.at) }
            Handover.Kind.APPS -> db.appsAfter(a, n).map { it.appId to Handover.App(it.appId, it.name, it.category, madeUp = it.hlc?.startsWith(MADE_UP) != false) }
            Handover.Kind.PICKUPS -> db.pickupsAfter(a, n).map { (day, c) -> day to Handover.Pickups(day, c) }
            Handover.Kind.REMINDERS, Handover.Kind.SETTINGS -> {
                val (rows, next) = Handover.page(rows(db, self, kind), after, limit)
                return@tx Handover.pageJson(rows, next)
            }
        }
        val page = got.take(limit)
        Handover.pageJson(page.map { it.second }, if (got.size > limit) page.last().first else null)
    }

    /** The reminders this app shows on this phone: switched on and not deleted. */
    fun shownReminderIds(db: LocalStore): Set<String> = db.tx {
        db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f)?.takeIf { it.on }?.id }.toSet()
    }

    /** Anything to hand over: usage of this phone or a reminder (one row looked at each, not the tables). */
    fun hasData(db: LocalStore, self: String): Boolean = db.tx { db.hasHourOf(self) || db.hasReminder() }

    private const val MADE_UP = "0000000000000-"
}
