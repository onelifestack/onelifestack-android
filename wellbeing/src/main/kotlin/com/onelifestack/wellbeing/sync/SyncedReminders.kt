package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.ReminderJson
import com.onelifestack.wellbeing.onboarding.ReminderStore

/**
 * Reminders kept as the web keeps them (`st_reminder`, `{field: {v, h}}`): a save stamps and queues only the fields
 * that changed ([Own.reminder]); [all] shows the merged values, leaving out deleted ones and any a peer sent that this
 * build can't read. [db] is looked up on every call (after an account leaves, the database is a new one).
 */
class SyncedReminders(
    private val db: () -> SyncDb,
    private val self: () -> String?,
    private val now: () -> Long,
    /** After a save: plan a sync round (a local change). */
    private val changed: () -> Unit = {},
    /**
     * Signed in to an account with sync on (`ScreenTimeService.syncedToAccount`): then this phone never guesses the
     * zone, the account's zone wins (with none, Settings offers "Use this phone's time zone"; issue #20 ruling).
     * Asked only when a guess would be written (no zone stored), off the main thread.
     */
    private val synced: () -> Boolean = { false },
) : ReminderStore {
    override fun put(reminders: List<Reminder>) {
        val d = db()
        val me = self()
        val at = now()
        d.tx { reminders.forEach { r -> Own.reminder(d, me, r.id, fieldsOf(r), at) } }
        changed()
    }

    /**
     * Needs this phone's device id (a settings change is stamped at once); without one, Settings offers it later.
     * The guess may run before the first sync round brings in a zone another device set: it carries the lowest stamp
     * (as the web's `zoneIfUnset`, #776), so that real zone wins whenever it arrives. Settings' "Use this phone's time
     * zone" is the person's choice and keeps a real stamp.
     *
     * In this app [self] is never null (`ScreenTimeService.deviceId` makes the local id on first use), so the early
     * return below can't drop the guess; a store without an id writes none and plans nothing (ExistingInstallZoneTest).
     * A write calls [changed], which re-arms the reminders already armed in the new zone. Nothing while [synced].
     */
    override fun zoneIfUnset(zone: String) {
        val me = self() ?: return
        val d = db()
        if (!mayGuess(d)) return
        if (d.tx { guessZone(d, me, zone) }) changed()
    }

    /** No zone stored and not [synced] (asked second: it may ask the account). */
    private fun mayGuess(d: SyncDb): Boolean = d.tx { !hasZone(d) } && !synced()

    private fun hasZone(d: SyncDb) = d.fields(FieldTable.SETTINGS, Own.SETTINGS_ID)?.containsKey("timezone") == true

    /** Inside a transaction: writes [zone] as a guess only when no zone is stored at all (even one this phone can't read). */
    private fun guessZone(d: SyncDb, me: String, zone: String): Boolean {
        if (hasZone(d)) return false
        Own.settings(d, me, mapOf("timezone" to JsonString(zone)), now(), madeUp = true)
        return true
    }

    /**
     * Saves one reminder from the list or the editor: only the fields the person changed, diffed against [before]
     * (what the screen started from), as the web does. A field another device edited since the screen was read keeps
     * that edit. [before] null (a new reminder, or a starter added again) writes every field and `deleted: false`, so a
     * starter added again after a delete comes back (a newer `deleted` wins, RECORDS.md). A delete is
     * `deleted: true`, as the web's `deleteReminder`.
     *
     * False, with nothing written, when an edit ([before] set) reaches a reminder another device deleted since the
     * screen was read: the editor then says so, as the web does, instead of "Saved.".
     *
     * [phoneZone]: this phone's zone, written (as [zoneIfUnset]'s guess) when no reminder zone is stored yet, so a
     * phone that finished onboarding without one (issue #16, before the fix) gets it on its first save, if app start
     * ([Onboarding.zoneIfDone], issue #20) hasn't already. Skipped without a device id, and while [synced], as
     * [zoneIfUnset].
     */
    fun save(before: Reminder?, after: Reminder, phoneZone: String? = null): Boolean {
        val next = changedFields(before, after)
        val d = db()
        val me = self()
        val at = now()
        val guess = if (phoneZone != null && me != null && mayGuess(d)) phoneZone else null
        var zoned = false
        val saved = d.tx {
            if (before != null && (d.fields(FieldTable.REMINDER, after.id)?.get("deleted")?.v as? JsonBool)?.value == true) {
                return@tx false
            }
            if (next.isNotEmpty()) Own.reminder(d, me, after.id, next, at)
            if (guess != null && me != null) zoned = guessZone(d, me, guess)
            true
        }
        if (saved && (next.isNotEmpty() || zoned)) changed()
        return saved
    }

    fun delete(id: String) {
        val d = db()
        d.tx { Own.reminder(d, self(), id, mapOf("deleted" to JsonBool(true)), now()) }
        changed()
    }

    override fun all(): List<Reminder> = db().let { d -> d.tx { d.allFields(FieldTable.REMINDER) } }.mapNotNull { (id, f) -> read(id, f) }

    companion object {
        /** The reminder's fields with the web's names (`id` is the record id, not a field). */
        fun fieldsOf(r: Reminder): Map<String, JsonValue> =
            (Json.parse(ReminderJson.write(r)) as JsonObject).fields.filterKeys { it != "id" }

        /** The fields of [after] that differ from [before]; every field plus `deleted: false` when [before] is null. */
        fun changedFields(before: Reminder?, after: Reminder): Map<String, JsonValue> {
            val next = fieldsOf(after)
            if (before == null) return next + ("deleted" to JsonBool(false))
            val was = fieldsOf(before)
            return next.filter { (k, v) -> was[k] != v }
        }

        /** Null when deleted, or when a field this build needs is missing or unreadable. */
        fun read(id: String, f: Map<String, Field>): Reminder? {
            if ((f["deleted"]?.v as? JsonBool)?.value == true) return null
            val o = JsonObject(LinkedHashMap<String, JsonValue>().apply {
                put("id", JsonString(id))
                f.forEach { (k, x) -> put(k, x.v) }
            })
            return runCatching { ReminderJson.read(Json.stringify(o)) }.getOrNull()
        }
    }
}
