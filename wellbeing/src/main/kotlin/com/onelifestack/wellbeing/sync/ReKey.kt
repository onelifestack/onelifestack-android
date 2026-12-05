package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.wellbeing.usage.LocalStore

/**
 * The phone gets its server device id (the first registration, or a registration again after an unlink): every own
 * row moves from [old] (the local UUID, or the previous server id) to [new]. Call it inside one transaction, so a kill
 * half-way leaves everything under the old id. What moves:
 *   ids        sessions `<deviceId>|<appId>|<start>`, usage hours (the device is part of the key), this device's
 *              device_meta, reminder events `<reminderId>|<slot>|<deviceId>|<action>|<at>`: rebuilt from the row's own
 *              fields, and only when the stored id is exactly the one built with the old device
 *   stamps     every row hlc and reminder/settings field `h` whose node is the old id (the made-up
 *              `0000000000000-NNNN-<old>` app_meta and settings stamps included) keeps its time and counter, new node;
 *              stamps of other devices are left as they are
 *   clock      kv `st.hlc`, the same way
 *   outbox     every unsent change: its id, body (`deviceId`, a session's `id`, field `h`s) and hlc
 *   device     kv `everyday.device` = [new]; kv `everyday.localDevice` stays as it was
 * The reader's version moves on, so a read that took the old id before this is refused and reads again.
 */
object ReKey {
    fun reKey(db: LocalStore, old: String, new: String) {
        if (old == new) {
            db.setKv(Everyday.DEVICE, new)
            return
        }
        for (s in db.sessionsOf(old)) {
            db.deleteSession(s.id)
            db.putSession(s.copy(id = sessionId(s.id, old, new, s.appId, s.start), deviceId = new, hlc = s.hlc?.let { swapNode(it, old, new) }))
        }
        for (h in db.hoursOf(old)) {
            db.deleteHour(h.deviceId, h.appId, h.hourStart)
            db.putHour(h.copy(deviceId = new, hlc = h.hlc?.let { swapNode(it, old, new) }))
        }
        // onto a device id that already has a device_meta row (a borrowed device: the main app's), this phone's row
        // replaces it on purpose: for this phone it is the newest truth
        db.device(old)?.let { d ->
            db.deleteDevice(old)
            db.putDevice(d.copy(deviceId = new, hlc = swapNode(d.hlc, old, new)))
        }
        for (e in db.eventsOf(old)) {
            db.deleteEvent(e.id)
            db.addEvent(e.copy(id = eventId(e.id, old, new, e.reminderId, e.slot, e.action, e.at), deviceId = new))
        }
        for (a in db.allApps()) {
            val h = a.hlc ?: continue
            val moved = swapNode(h, old, new)
            if (moved != h) db.putApp(a.copy(hlc = moved))
        }
        for (table in FieldTable.entries) {
            for ((id, fields) in db.allFields(table)) {
                val moved = fields.mapValues { (_, f) -> f.copy(h = swapNode(f.h, old, new)) }
                if (moved != fields) db.putFields(table, id, moved)
            }
        }
        db.kv(Own.HLC_KEY)?.let { db.setKv(Own.HLC_KEY, swapNode(it, old, new)) }
        for ((seq, c) in db.outbox(Int.MAX_VALUE)) {
            val moved = change(c, old, new)
            if (moved != c) db.replaceOutbox(seq, moved)
        }
        db.tracker()?.let { db.putTracker(it.copy(version = it.version + 1)) }
        db.setKv(Everyday.DEVICE, new)
    }

    /** [h] with node [new] when its node is [old] (time and counter kept); any other stamp as it is. */
    fun swapNode(h: String, old: String, new: String): String =
        if (h.length > 19 && h[13] == '-' && h[18] == '-' && h.substring(19) == old) h.substring(0, 19) + new else h

    private fun sessionId(id: String, old: String, new: String, appId: String, start: Long) =
        if (id == "$old|$appId|$start") "$new|$appId|$start" else id

    private fun eventId(id: String, old: String, new: String, reminderId: String, slot: String, action: String, at: Long) =
        if (id == "$reminderId|$slot|$old|$action|$at") "$reminderId|$slot|$new|$action|$at" else id

    /** An unsent change of [old] as [new] would have made it. */
    fun change(c: Change, old: String, new: String): Change {
        val b = c.body as? JsonObject
        val str = { k: String -> (b?.get(k) as? JsonString)?.value }
        val num = { k: String -> (b?.get(k) as? JsonNumber)?.value }
        val id = when (c.t) {
            "session" -> {
                val app = str("appId")
                val start = num("start")
                if (app != null && start != null) sessionId(c.id, old, new, app, start) else c.id
            }
            "usage_hour" -> {
                val app = str("appId")
                val h = num("hourStart")
                if (app != null && h != null && c.id == "$old|$app|$h") "$new|$app|$h" else c.id
            }
            "device_meta" -> if (c.id == old) new else c.id
            "reminder_event" -> {
                val r = str("reminderId")
                val slot = str("slot")
                val action = str("action")
                val at = num("at")
                if (r != null && slot != null && action != null && at != null) eventId(c.id, old, new, r, slot, action, at) else c.id
            }
            else -> c.id
        }
        val body = b?.let { o ->
            val f = LinkedHashMap(o.fields)
            if (str("deviceId") == old) f["deviceId"] = JsonString(new)
            if (c.t == "session" && str("id") == c.id) f["id"] = JsonString(id)
            if (c.t == "reminder" || c.t == "settings") {
                for ((k, v) in o.fields) {
                    val x = v as? JsonObject ?: continue
                    val h = (x["h"] as? JsonString)?.value ?: continue
                    val moved = swapNode(h, old, new)
                    if (moved != h) f[k] = JsonObject(LinkedHashMap(x.fields).apply { put("h", JsonString(moved)) })
                }
            }
            JsonObject(f)
        } ?: c.body
        return Change(c.t, id, swapNode(c.hlc, old, new), body)
    }
}
