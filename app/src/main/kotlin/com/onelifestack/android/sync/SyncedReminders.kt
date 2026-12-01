package com.onelifestack.android.sync

import com.onelifestack.android.contract.Json
import com.onelifestack.android.contract.JsonBool
import com.onelifestack.android.contract.JsonObject
import com.onelifestack.android.contract.JsonString
import com.onelifestack.android.contract.JsonValue
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.onboarding.ReminderJson
import com.onelifestack.android.onboarding.ReminderStore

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
) : ReminderStore {
    override fun put(reminders: List<Reminder>) {
        val d = db()
        val me = self()
        val at = now()
        d.tx { reminders.forEach { r -> Own.reminder(d, me, r.id, fieldsOf(r), at) } }
        changed()
    }

    /** Needs this phone's device id (a settings change is stamped at once); without one, Settings offers it later. */
    override fun zoneIfUnset(zone: String) {
        val me = self() ?: return
        val d = db()
        val wrote = d.tx {
            if (AccountSettings.read(d).timezoneSet) return@tx false
            Own.settings(d, me, mapOf("timezone" to JsonString(zone)), now())
            true
        }
        if (wrote) changed()
    }

    /**
     * Saves one reminder from the editor, `deleted: false` included, so a starter added again after a delete comes
     * back (a newer `deleted` wins, RECORDS.md). A delete is `deleted: true`, as the web's `deleteReminder`.
     */
    fun save(r: Reminder) {
        val d = db()
        val me = self()
        val at = now()
        d.tx { Own.reminder(d, me, r.id, fieldsOf(r) + ("deleted" to JsonBool(false)), at) }
        changed()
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
