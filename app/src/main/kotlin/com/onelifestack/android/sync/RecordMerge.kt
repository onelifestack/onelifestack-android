package com.onelifestack.android.sync

import com.onelifestack.android.contract.Change
import com.onelifestack.android.contract.Hlc
import com.onelifestack.android.contract.JsonNull
import com.onelifestack.android.contract.JsonNumber
import com.onelifestack.android.contract.JsonObject
import com.onelifestack.android.contract.JsonString
import com.onelifestack.android.contract.JsonValue
import com.onelifestack.android.usage.Categories

/**
 * Applies changes received from other devices (contract/RECORDS.md "Merge rules"; the web's `sync/merge.ts`, rule for
 * rule). Whole-record last-writer-wins for `usage_hour`, `session`, `app_meta`, `device_meta`: the change's `hlc`,
 * compared as a plain string, must be strictly greater than the stored one (no row: it wins); equal or older is
 * ignored. The row keeps the change's own `hlc`: a received record is never re-stamped, and nothing here goes to the
 * outbox (a received change is never sent on). `reminder_event` is never edited: the first one seen is kept.
 * `reminder` and `settings` merge field by field. A malformed change is ignored, never thrown, so one bad record in
 * a signed batch can't stall sync for good. Any linked device may carry any device's records (a full copy relays an
 * offline device's history); the batch signature authenticated the sender before this runs.
 *
 * The lowest stamp `0000000000000-0000-<deviceId>` (a made-up `app_meta`, [Own.madeUpApp]) needs no rule of its own:
 * any real stamp is greater, so a real record replaces it and it never replaces one.
 */
object RecordMerge {
    val REMINDER_FIELDS = listOf("title", "message", "icon", "trigger", "days", "from", "until", "devices", "markDone", "on", "deleted")
    val SETTINGS_FIELDS = listOf("quietHours", "timezone", "displayName")
    val KINDS = setOf("web", "android", "desktop")
    val TRACKING = setOf("ok", "no_access", "none")
    val ACTIONS = setOf("fired", "done", "snoozed", "skipped")

    /** True when [hlc] beats what the row holds ([stored] null: no row, or a row no change wrote yet). */
    fun newer(hlc: String, stored: String?): Boolean = stored == null || Hlc.compare(hlc, stored) > 0

    /** Applies [changes] (one batch, already opened and verified); call inside one [SyncDb.tx]. True if anything changed. */
    fun apply(db: SyncDb, changes: List<Change>): Boolean {
        var changed = false
        for (c in changes) {
            val b = c.body as? JsonObject ?: continue
            val did = when (c.t) {
                "usage_hour" -> usageHour(db, c, b)
                "session" -> session(db, c, b)
                "device_meta" -> deviceMeta(db, c, b)
                "app_meta" -> appMeta(db, c, b)
                "reminder_event" -> event(db, c, b)
                "reminder" -> fields(db, FieldTable.REMINDER, REMINDER_FIELDS, c, b)
                "settings" -> c.id == "settings" && fields(db, FieldTable.SETTINGS, SETTINGS_FIELDS, c, b)
                else -> false
            }
            changed = did || changed
        }
        return changed
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonString)?.value
    private fun JsonObject.int(k: String) = (this[k] as? JsonNumber)?.value?.takeIf { it in -MAX_SAFE..MAX_SAFE }
    private const val MAX_SAFE = 9007199254740991L

    private fun usageHour(db: SyncDb, c: Change, b: JsonObject): Boolean {
        val d = b.str("deviceId") ?: return false
        val a = b.str("appId") ?: return false
        val h = b.int("hourStart") ?: return false
        val s = b.int("seconds")?.takeIf { it in 0..3600 } ?: return false
        if (c.id != "$d|$a|$h") return false
        if (!newer(c.hlc, db.hour(d, a, h)?.hlc)) return false
        db.putHour(UsageHourRec(d, a, h, s.toInt(), c.hlc))
        return true
    }

    private fun session(db: SyncDb, c: Change, b: JsonObject): Boolean {
        val d = b.str("deviceId") ?: return false
        if (b.str("id") != c.id) return false
        val a = b.str("appId") ?: return false
        val start = b.int("start") ?: return false
        val end = b.int("end")?.takeIf { it > start } ?: return false
        if (!newer(c.hlc, db.session(c.id)?.hlc)) return false
        db.putSession(SessionRec(c.id, d, a, start, end, c.hlc))
        return true
    }

    private fun deviceMeta(db: SyncDb, c: Change, b: JsonObject): Boolean {
        val d = b.str("deviceId")?.takeIf { it == c.id } ?: return false
        val name = b.str("name") ?: return false
        val kind = b.str("kind")?.takeIf { it in KINDS } ?: return false
        val tracking = b.str("tracking")?.takeIf { it in TRACKING } ?: return false
        val until = when (b["usageUntil"]) {
            JsonNull -> null
            is JsonNumber -> b.int("usageUntil") ?: return false
            else -> return false // absent or not a number
        }
        val pickups = when (val p = b["pickups"]) {
            null -> null
            is JsonObject -> p.fields.mapValues { (k, _) -> p.int(k) ?: return false }
            else -> return false
        }
        if (!newer(c.hlc, db.device(d)?.hlc)) return false
        db.putDevice(DeviceRec(d, name, kind, until, tracking, pickups, c.hlc))
        return true
    }

    private fun appMeta(db: SyncDb, c: Change, b: JsonObject): Boolean {
        if (b.str("appId") != c.id) return false
        val name = b.str("name") ?: return false
        val category = b.str("category")?.takeIf { it in Categories.ALL } ?: return false
        if (!newer(c.hlc, db.app(c.id)?.hlc)) return false
        db.putApp(AppRec(c.id, name, category, c.hlc))
        return true
    }

    private fun event(db: SyncDb, c: Change, b: JsonObject): Boolean {
        val r = b.str("reminderId") ?: return false
        val d = b.str("deviceId") ?: return false
        val slot = b.str("slot") ?: return false
        val action = b.str("action")?.takeIf { it in ACTIONS } ?: return false
        val at = b.int("at") ?: return false
        if (db.hasEvent(c.id)) return false
        db.addEvent(EventRec(c.id, r, d, slot, action, at))
        return true
    }

    /** Each incoming `{v, h}` replaces the stored field when its `h` is greater; a tie keeps the stored one. */
    private fun fields(db: SyncDb, table: FieldTable, allowed: List<String>, c: Change, b: JsonObject): Boolean {
        val cur = LinkedHashMap(db.fields(table, c.id).orEmpty())
        var changed = false
        for (k in allowed) {
            val x = b[k] as? JsonObject ?: continue
            val v: JsonValue = x["v"] ?: continue
            val h = (x["h"] as? JsonString)?.value ?: continue
            val old = cur[k]
            if (old != null && Hlc.compare(h, old.h) <= 0) continue
            cur[k] = Field(v, h)
            changed = true
        }
        if (changed) db.putFields(table, c.id, cur)
        return changed
    }
}
