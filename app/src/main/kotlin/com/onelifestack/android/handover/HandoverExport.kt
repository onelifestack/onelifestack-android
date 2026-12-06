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

    /** One page of [kind] after [after], as the provider answers it. */
    fun page(db: LocalStore, self: String, kind: Handover.Kind, after: String?, limit: Int = Handover.PAGE_ROWS): String {
        val (rows, next) = Handover.page(rows(db, self, kind), after, limit)
        return Handover.pageJson(rows, next)
    }

    /** The reminders this app shows on this phone: switched on and not deleted. */
    fun shownReminderIds(db: LocalStore): Set<String> = db.tx {
        db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f)?.takeIf { it.on }?.id }.toSet()
    }

    /** Anything to hand over: usage of this phone or a reminder. */
    fun hasData(db: LocalStore, self: String): Boolean = db.tx {
        db.allHours().any { it.deviceId == self } || db.allFields(FieldTable.REMINDER).isNotEmpty()
    }

    private const val MADE_UP = "0000000000000-"
}
