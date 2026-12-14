package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters

/**
 * One copy of each starter reminder across the account (owner, 14 Dec 2026: three "Take a break" at once on the Pixel).
 * The web's `platform/reminders/mergeStarters.ts` is the same rule: keep the two in step.
 *
 * Every device's onboarding saved the starters before its sync was on: this phone under the fixed ids ("starter-break"),
 * the web and desktop app (until onelifestack-app #837) under random ones, so the account held one copy per device and
 * each fired. After every pull this folds them, the same rule on every device, so they all end in the same place:
 * a copy is untouched when everything but `on` still matches the starter; with two or more untouched copies the
 * starter's own id keeps it (on when any copy was on, written if missing, a delete of it undone) and the other untouched
 * copies are deleted. A reminder the person changed is never touched; a single copy is left alone.
 */
object MergeStarters {
    data class Plan(val remove: List<String>, val write: List<Reminder>)

    /** Does [r] still read as starter [s] (everything but its id and `on`; the title trimmed)? */
    fun untouched(r: Reminder, s: Reminder): Boolean = r.copy(id = s.id, on = s.on, title = r.title.trim()) == s

    /** What to do with [list]: ids to delete, starters to write under their fixed id. Pure, for the tests. */
    fun plan(list: List<Reminder>): Plan {
        val remove = mutableListOf<String>()
        val write = mutableListOf<Reminder>()
        for (s in Starters.ALL) {
            val plain = list.filter { untouched(it, s) }
            if (plain.size < 2) continue
            val on = plain.any { it.on }
            val own = plain.find { it.id == s.id }
            if (own == null || own.on != on) write += s.copy(on = on)
            remove += plain.filter { it.id != s.id }.map { it.id }
        }
        return Plan(remove, write)
    }

    /**
     * Folds the copies in [db], inside the caller's transaction, stamped as this phone's edits ([self]) and queued for
     * the other devices. True when anything changed.
     */
    fun run(db: SyncDb, self: String?, now: Long): Boolean {
        val list = db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f) }
        val p = plan(list)
        for (r in p.write) Own.reminder(db, self, r.id, SyncedReminders.fieldsOf(r) + ("deleted" to JsonBool(false)), now)
        for (id in p.remove) Own.reminder(db, self, id, mapOf("deleted" to JsonBool(true)), now)
        return p.remove.isNotEmpty() || p.write.isNotEmpty()
    }
}
