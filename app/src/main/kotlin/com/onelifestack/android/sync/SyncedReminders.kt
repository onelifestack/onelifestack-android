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
