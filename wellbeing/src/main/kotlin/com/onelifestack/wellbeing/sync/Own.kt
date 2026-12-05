package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.core.sync.RecordMerge
import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.Hlc
import com.onelifestack.core.contract.JsonNull
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.insights.Insights
import com.onelifestack.core.contract.Categories

/**
 * What this phone writes itself: each write stamps a fresh HLC (kv `st.hlc`, never backwards) and queues its change
 * in the outbox, in the caller's transaction, so a row and its change are stored together or not at all. The web's
 * `platform/store.ts` and `screentime/desktopIntake.ts`, rule for rule.
 */
object Own {
    const val HLC_KEY = "st.hlc"

    /** The next stamp of this device (`<ms 13>-<counter 4>-<deviceId>`), after every stamp seen so far. */
    fun nextHlc(db: SyncDb, self: String, now: Long): String =
        Hlc.now(db.kv(HLC_KEY), self, now).also { db.setKv(HLC_KEY, it) }

    /** The lowest stamp the merge accepts: wall time 0, counter [counter]. Any real stamp beats it. */
    fun madeUpHlc(self: String, counter: Int = 0) = "0000000000000-${counter.toString().padStart(4, '0')}-$self"

    private fun counterOfMadeUp(hlc: String?): Int? =
        hlc?.takeIf { it.length > 19 && it.startsWith("0000000000000-") && it[18] == '-' }?.substring(14, 18)?.toIntOrNull()

    fun hourChange(r: UsageHourRec, hlc: String) = Change(
        "usage_hour", r.id, hlc,
        JsonObject.of(
            "deviceId" to JsonString(r.deviceId), "appId" to JsonString(r.appId),
            "hourStart" to JsonNumber(r.hourStart), "seconds" to JsonNumber(r.seconds.toLong()),
        ),
    )

    fun sessionChange(r: SessionRec, hlc: String) = Change(
        "session", r.id, hlc,
        JsonObject.of(
            "id" to JsonString(r.id), "deviceId" to JsonString(r.deviceId), "appId" to JsonString(r.appId),
            "start" to JsonNumber(r.start), "end" to JsonNumber(r.end),
        ),
    )

    fun appChange(r: AppRec, hlc: String) = Change(
        "app_meta", r.appId, hlc,
        JsonObject.of("appId" to JsonString(r.appId), "name" to JsonString(r.name), "category" to JsonString(r.category)),
    )

    fun deviceChange(r: DeviceRec) = Change(
        "device_meta", r.deviceId, r.hlc,
        JsonObject.of(
            "deviceId" to JsonString(r.deviceId), "name" to JsonString(r.name), "kind" to JsonString(r.kind),
            "usageUntil" to (r.usageUntil?.let { JsonNumber(it) } ?: JsonNull), "tracking" to JsonString(r.tracking),
        ).also { o -> r.pickups?.let { p -> o.fields["pickups"] = JsonObject(LinkedHashMap(p.mapValues { JsonNumber(it.value) })) } },
    )

    fun eventChange(r: EventRec, hlc: String) = Change(
        "reminder_event", r.id, hlc,
        JsonObject.of(
            "reminderId" to JsonString(r.reminderId), "deviceId" to JsonString(r.deviceId), "slot" to JsonString(r.slot),
            "action" to JsonString(r.action), "at" to JsonNumber(r.at),
        ),
    )

    /** This phone's usage in [hourStart] is now [seconds]: the whole record, freshly stamped. */
    fun hour(db: SyncDb, self: String, appId: String, hourStart: Long, seconds: Int, now: Long) {
        val r = UsageHourRec(self, appId, hourStart, seconds, nextHlc(db, self, now))
        db.putHour(r)
        db.queue(hourChange(r, r.hlc!!))
    }

    fun session(db: SyncDb, s: SessionRec, now: Long) {
        val r = s.copy(hlc = nextHlc(db, s.deviceId, now))
        db.putSession(r)
        db.queue(sessionChange(r, r.hlc!!))
    }

    /**
     * An app this phone has no record of: a made-up `app_meta` (name from the phone, category from the built-in map or
     * Other) with the lowest stamp, so any real record from any device wins, and a device with none still takes it.
     * Stored only if there is still no row (a real one may have arrived meanwhile).
     */
    fun madeUpApp(db: SyncDb, self: String, appId: String, name: String) {
        if (db.app(appId) != null) return
        val r = AppRec(appId, name, Categories.of(appId), madeUpHlc(self))
        db.putApp(r)
        db.queue(appChange(r, r.hlc!!))
    }

    /**
     * A label for an app stored under its package name. Only a made-up record of this phone changes, and it keeps the
     * lowest stamp `0000000000000-0000-<deviceId>` exactly as the web writes every made-up record (#16 review minor 3):
     * still made up, so it never beats a real record. A device that already took the unlabelled one keeps it (an equal
     * stamp is ignored) until a real record arrives; a real record is left as it is.
     */
    fun appLabel(db: SyncDb, self: String, appId: String, name: String) {
        val cur = db.app(appId) ?: return
        if (cur.name != appId || name == appId) return
        if (counterOfMadeUp(cur.hlc) == null || !cur.hlc!!.endsWith("-$self")) return
        val r = cur.copy(name = name, hlc = madeUpHlc(self))
        db.putApp(r)
        db.queue(appChange(r, r.hlc!!))
    }

    /**
     * The person picked a category: a real change, freshly stamped (it beats every made-up one). It goes to every id
     * of the same app ([Insights.sameApp], web fix/st-small-three), each keeping its own name.
     */
    fun setCategory(db: SyncDb, self: String, appId: String, category: String, now: Long) {
        require(category in Categories.ALL) { "unknown category" }
        val apps = db.allApps().associateBy { it.appId }
        for (id in Insights.sameApp(appId, apps)) {
            val r = AppRec(id, apps[id]?.name ?: id, category, nextHlc(db, self, now))
            db.putApp(r)
            db.queue(appChange(r, r.hlc!!))
        }
    }

    /**
     * This device's own `device_meta`, written only when something in it changed (a rename, tracking, usageUntil or
     * pickups). [usageUntil] is the watermark of the last fully processed UsageStats read.
     */
    fun deviceMeta(db: SyncDb, self: String, name: String, tracking: String, usageUntil: Long?, pickups: Map<String, Long>?, now: Long) {
        val cur = db.device(self)
        if (cur != null && cur.name == name && cur.kind == KIND && cur.tracking == tracking && cur.usageUntil == usageUntil && cur.pickups == pickups) return
        val r = DeviceRec(self, name, KIND, usageUntil, tracking, pickups, nextHlc(db, self, now))
        db.putDevice(r)
        db.queue(deviceChange(r))
    }

    const val KIND = "android"

    /** A reminder_event of this device (phase 5 records them); a replay with the same id changes nothing. */
    fun event(db: SyncDb, self: String, reminderId: String, slot: String, action: String, at: Long, now: Long): EventRec {
        require(action in RecordMerge.ACTIONS) { "unknown action" }
        val e = EventRec("$reminderId|$slot|$self|$action|$at", reminderId, self, slot, action, at)
        if (db.hasEvent(e.id)) return e
        db.addEvent(e)
        db.queue(eventChange(e, nextHlc(db, self, now)))
        return e
    }

    /**
     * Saves a reminder's fields (`id` excluded): only fields whose value differs are stamped and queued, as one
     * change whose `hlc` is every field's `h` (RECORDS.md). With no device id yet ([self] null) the changed fields are
     * kept with an empty stamp (older than any) and sent by [stampPending] once there is one.
     */
    fun reminder(db: SyncDb, self: String?, id: String, next: Map<String, JsonValue>, now: Long) {
        val cur = LinkedHashMap(db.fields(FieldTable.REMINDER, id).orEmpty())
        val changed = next.filter { (k, v) -> k in RecordMerge.REMINDER_FIELDS && cur[k]?.v != v }
        if (changed.isEmpty()) return
        val h = self?.let { nextHlc(db, it, now) } ?: ""
        for ((k, v) in changed) cur[k] = Field(v, h)
        db.putFields(FieldTable.REMINDER, id, cur)
        if (h.isNotEmpty()) db.queue(Change("reminder", id, h, JsonObject(LinkedHashMap(changed.mapValues { (_, v) -> fieldJson(v, h) }))))
    }

    /**
     * Saves fields of the account's one `settings` record (quietHours, timezone, displayName), as [reminder] does:
     * only changed fields are stamped and queued. Needs this phone's device id (Settings is reached after joining).
     * [madeUp]: a guess, not the person's choice (the phone's zone when the account has none): stamped with the lowest
     * stamp [madeUpHlc], as the web's `zoneIfUnset` (#776), so a real value from any device wins whenever it arrives.
     * A guess only fills a field with no stored value: one already there (even one this phone can't read) is kept.
     */
    fun settings(db: SyncDb, self: String, next: Map<String, JsonValue>, now: Long, madeUp: Boolean = false) {
        val cur = LinkedHashMap(db.fields(FieldTable.SETTINGS, SETTINGS_ID).orEmpty())
        val changed = next.filter { (k, v) -> k in RecordMerge.SETTINGS_FIELDS && cur[k]?.v != v && !(madeUp && k in cur) }
        if (changed.isEmpty()) return
        val h = if (madeUp) madeUpHlc(self) else nextHlc(db, self, now)
        for ((k, v) in changed) cur[k] = Field(v, h)
        db.putFields(FieldTable.SETTINGS, SETTINGS_ID, cur)
        db.queue(Change("settings", SETTINGS_ID, h, JsonObject(LinkedHashMap(changed.mapValues { (_, v) -> fieldJson(v, h) }))))
    }

    const val SETTINGS_ID = "settings"

    /** Fields kept before this phone had a device id: stamped now and queued. */
    fun stampPending(db: SyncDb, self: String, now: Long) {
        for ((id, fields) in db.allFields(FieldTable.REMINDER)) {
            val pending = fields.filterValues { it.h.isEmpty() }
            if (pending.isEmpty()) continue
            val h = nextHlc(db, self, now)
            db.putFields(FieldTable.REMINDER, id, fields + pending.mapValues { (_, f) -> f.copy(h = h) })
            db.queue(Change("reminder", id, h, JsonObject(LinkedHashMap(pending.mapValues { (_, f) -> fieldJson(f.v, h) }))))
        }
    }

    fun fieldJson(v: JsonValue, h: String) = JsonObject.of("v" to v, "h" to JsonString(h))
}
