package com.onelifestack.core.handover

import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonArray
import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonNull
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.sync.Field

/**
 * The handover from the main app (com.onelifestack.app) to My Digital Well Being (p2b Task 4): the main app's provider
 * answers [STATE], [PAGE] and [IMPORTED] through `ContentResolver.call`, only to apps signed with the same key. Rows are
 * this phone's own (device ids left out: the wellbeing app files them under its own id), as JSON pages of at most
 * [PAGE_ROWS] rows (a Bundle crosses a binder, which takes about 1 MB), each page following the last one's key.
 */
object Handover {
    const val AUTHORITY = "com.onelifestack.app.handover"
    const val MAIN_PACKAGE = "com.onelifestack.app"
    const val WELLBEING_PACKAGE = "com.onelifestack.wellbeing"
    const val VERSION = 1L

    /** Answers [State] in [JSON]. */
    const val STATE = "state"

    /** `arg` = a [Kind]'s wire name, extra [AFTER] = the last key read (none: from the start). Answers a page in [JSON]. */
    const val PAGE = "page"

    /** The wellbeing app has imported: the main app stops its reminders and hides screen time. Answers [OK]. */
    const val IMPORTED = "imported"

    /**
     * The wellbeing app's sync was just turned on or off (extra [WELLBEING_SYNC]), said at once rather than with the next
     * [STATE] (a reminder check, up to ~15 min later), so the main app's "no longer reaches your account" block follows
     * the switch. Answers [OK]; without the extra it changes nothing and answers nothing.
     */
    const val SYNC = "sync"

    const val JSON = "json"
    const val AFTER = "after"

    /**
     * Extra on [STATE] and [IMPORTED]: the wellbeing app's own sync is on (Boolean). The main app keeps the last one, so
     * its "moved" block can say plainly when this phone's screen time no longer reaches the account (review #2).
     */
    const val WELLBEING_SYNC = "wellbeingSync"
    const val OK = "ok"
    const val PAGE_ROWS = 1000

    enum class Kind(val wire: String) {
        HOURS("hours"), SESSIONS("sessions"), APPS("apps"), PICKUPS("pickups"),
        REMINDERS("reminders"), SETTINGS("settings"), EVENTS("events");

        companion object {
            fun of(wire: String?): Kind? = entries.firstOrNull { it.wire == wire }
        }
    }

    /**
     * What the main app does now. [remindersOn]: it shows reminders on this phone (signed in, onboarded, not handed
     * over); [reminderIds]: the ones it shows (switched on, not deleted). [hasData]: it has rows to hand over (still
     * true once handed over, so a wellbeing app that lost its own can import again). [syncOn]: it is signed in with
     * sync on, so this phone's screen time reaches the account through it until the handover (review #2).
     */
    data class State(
        val remindersOn: Boolean,
        val reminderIds: Set<String>,
        val hasData: Boolean,
        val handedOver: Boolean,
        val syncOn: Boolean = false,
    )

    sealed interface Row {
        /** The page order: a page follows the last key read. */
        val key: String
    }

    data class Hour(val appId: String, val hourStart: Long, val seconds: Int) : Row {
        override val key get() = "${pad(hourStart)}|$appId"
    }

    data class Session(val appId: String, val start: Long, val end: Long) : Row {
        override val key get() = "${pad(start)}|$appId"
    }

    /** [madeUp]: the phone's own guess (lowest stamp), not a category the person picked. */
    data class App(val appId: String, val name: String, val category: String, val madeUp: Boolean) : Row {
        override val key get() = appId
    }

    data class Pickups(val day: String, val count: Int) : Row {
        override val key get() = day
    }

    /** A reminder or the settings record, field by field with the main app's stamps. */
    data class Fields(val id: String, val fields: Map<String, Field>) : Row {
        override val key get() = id
    }

    data class Event(val reminderId: String, val slot: String, val action: String, val at: Long) : Row {
        override val key get() = "${pad(at)}|$reminderId|$slot|$action"
    }

    data class Page(val rows: List<Row>, val next: String?)

    /** Epoch ms as 15 digits, so keys sort by time as text. */
    private fun pad(ms: Long) = ms.toString().padStart(15, '0')

    /** The rows after [after] in key order, at most [limit]; the next key, or null on the last page. */
    fun page(all: List<Row>, after: String?, limit: Int = PAGE_ROWS): Pair<List<Row>, String?> {
        val sorted = all.sortedBy { it.key }.filter { after == null || it.key > after }
        val rows = sorted.take(limit)
        return rows to if (sorted.size > limit) rows.last().key else null
    }

    fun pageJson(rows: List<Row>, next: String?): String = Json.stringify(
        JsonObject.of("v" to JsonNumber(VERSION), "rows" to JsonArray(rows.map(::encode)), "next" to (next?.let(::JsonString) ?: JsonNull)),
    )

    fun parsePage(kind: Kind, text: String): Page {
        val o = Json.parse(text) as JsonObject
        val rows = (o["rows"] as JsonArray).items.map { decode(kind, it as JsonObject) }
        return Page(rows, (o["next"] as? JsonString)?.value)
    }

    fun stateJson(s: State): String = Json.stringify(
        JsonObject.of(
            "v" to JsonNumber(VERSION), "remindersOn" to JsonBool(s.remindersOn),
            "reminderIds" to JsonArray(s.reminderIds.sorted().map(::JsonString)),
            "hasData" to JsonBool(s.hasData), "handedOver" to JsonBool(s.handedOver), "syncOn" to JsonBool(s.syncOn),
        ),
    )

    /** A field added after version 1's first build ([State.syncOn]) reads as false when missing: never a failure. */
    fun parseState(text: String): State {
        val o = Json.parse(text) as JsonObject
        fun b(k: String) = (o[k] as JsonBool).value
        return State(
            b("remindersOn"), (o["reminderIds"] as JsonArray).items.map { (it as JsonString).value }.toSet(), b("hasData"), b("handedOver"),
            syncOn = (o["syncOn"] as? JsonBool)?.value ?: false,
        )
    }

    private fun encode(r: Row): JsonObject = when (r) {
        is Hour -> JsonObject.of("appId" to JsonString(r.appId), "hourStart" to JsonNumber(r.hourStart), "seconds" to JsonNumber(r.seconds.toLong()))
        is Session -> JsonObject.of("appId" to JsonString(r.appId), "start" to JsonNumber(r.start), "end" to JsonNumber(r.end))
        is App -> JsonObject.of("appId" to JsonString(r.appId), "name" to JsonString(r.name), "category" to JsonString(r.category), "madeUp" to JsonBool(r.madeUp))
        is Pickups -> JsonObject.of("day" to JsonString(r.day), "count" to JsonNumber(r.count.toLong()))
        is Fields -> JsonObject.of(
            "id" to JsonString(r.id),
            "fields" to JsonObject(LinkedHashMap(r.fields.mapValues { (_, f) -> JsonObject.of("v" to f.v, "h" to JsonString(f.h)) })),
        )
        is Event -> JsonObject.of("reminderId" to JsonString(r.reminderId), "slot" to JsonString(r.slot), "action" to JsonString(r.action), "at" to JsonNumber(r.at))
    }

    private fun decode(kind: Kind, o: JsonObject): Row {
        fun s(k: String) = (o[k] as JsonString).value
        fun n(k: String) = (o[k] as JsonNumber).value
        return when (kind) {
            Kind.HOURS -> Hour(s("appId"), n("hourStart"), n("seconds").toInt())
            Kind.SESSIONS -> Session(s("appId"), n("start"), n("end"))
            Kind.APPS -> App(s("appId"), s("name"), s("category"), (o["madeUp"] as JsonBool).value)
            Kind.PICKUPS -> Pickups(s("day"), n("count").toInt())
            Kind.REMINDERS, Kind.SETTINGS -> Fields(
                s("id"),
                (o["fields"] as JsonObject).fields.mapValues { (_, x) ->
                    val f = x as JsonObject
                    Field(f["v"] as JsonValue, (f["h"] as JsonString).value)
                },
            )
            Kind.EVENTS -> Event(s("reminderId"), s("slot"), s("action"), n("at"))
        }
    }
}
