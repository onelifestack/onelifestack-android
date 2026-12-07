package com.onelifestack.android.onboarding

import com.onelifestack.android.account.Secrets
import com.onelifestack.core.contract.Json
import com.onelifestack.core.contract.JsonArray
import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonNull
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString

/** A reminder (web `model.ts` `Reminder`, RECORDS.md field names), as onboarding stores it locally. */
data class Reminder(
    val id: String,
    val title: String,
    val message: String,
    val icon: String,
    /** `{"kind":"clock","every":<minutes|null>,"at":["HH:MM"]}` or `{"kind":"screen","after":m,"pause":m}`. */
    val trigger: Trigger,
    /** Monday first. */
    val days: List<Boolean>,
    val from: String,
    val until: String,
    /** Null: every device. */
    val devices: List<String>?,
    val markDone: Boolean,
    val on: Boolean,
) {
    sealed interface Trigger {
        data class Clock(val every: Int?, val at: List<String>) : Trigger
        data class Screen(val after: Int, val pause: Int) : Trigger
    }
}

/** The starter set, copied from the web's `reminders/starters.ts` (spec 5.5); a test pins it to that file. */
object Starters {
    private val EVERY_DAY = List(7) { true }
    private val WEEKDAYS = List(7) { it < 5 }

    val ALL = listOf(
        Reminder("starter-water", "Drink water", "Time for a glass of water.", "💧", Reminder.Trigger.Clock(60, emptyList()), EVERY_DAY, "09:00", "19:00", null, true, true),
        Reminder("starter-break", "Take a break", "Stand up, stretch, look out a window.", "🧘", Reminder.Trigger.Screen(50, 5), EVERY_DAY, "00:00", "00:00", null, true, true),
        Reminder("starter-walk", "Go for a walk", "A short walk outside clears the head.", "🚶", Reminder.Trigger.Clock(null, listOf("15:00")), WEEKDAYS, "00:00", "00:00", null, true, true),
        Reminder("starter-eyes", "Rest your eyes (20-20-20)", "Look at something about 20 feet away for 20 seconds.", "👀", Reminder.Trigger.Screen(20, 5), EVERY_DAY, "00:00", "00:00", null, false, false),
    )
}

/** Reminders kept on this phone (synced in phase 4). */
interface ReminderStore {
    fun put(reminders: List<Reminder>)
    fun all(): List<Reminder>

    /** The account's reminder time zone becomes [zone] if it has none yet (the web's default is "UTC"). */
    fun zoneIfUnset(zone: String) = Unit

    /** A pull has read the account here (a joined phone's guess waits for it, so the account's own zone comes first). */
    fun accountRead(): Boolean = false
}

/**
 * Onboarding after an account arrives on this phone (spec 5.7): name this device → Usage Access (a plain reason
 * first, then system settings) → notifications (Android 13+) → starter reminders → sync on/off and "Add devices".
 * Every step but the name can be skipped. A device added by QR skips the starters and sync (it gets the account's
 * reminders and settings by sync). Kept in [Secrets] after every step, so it resumes after the process dies (for
 * example while the person is in system settings).
 */
class Onboarding(
    private val secrets: Secrets,
    private val sdk: Int,
    private val reminders: ReminderStore,
    /** This phone's time zone: reminders follow it once onboarding ends (else they'd fire on "UTC" hours). */
    private val zone: () -> String? = { null },
) {
    enum class Step { NAME, USAGE, NOTIFICATIONS, STARTERS, SYNC, DONE }

    /** ACCOUNT: a new account made here. PAIRED: joined an existing account (by QR, or by its recovery code). */
    enum class Path { ACCOUNT, PAIRED }

    /** The step to show; null when this phone never started onboarding (no account arrived through this app). */
    fun step(): Step? = secrets.getString(STEP)?.let { s -> Step.entries.firstOrNull { it.name == s } ?: Step.DONE }

    fun path(): Path = if (secrets.getString(PATH) == Path.PAIRED.name) Path.PAIRED else Path.ACCOUNT

    /**
     * Back from [from]: the step before it that applies to this phone, stored (so a restart resumes there too).
     * Nothing entered is undone: the name, the chosen starters and the sync choice stay as they were. Null from the
     * name step (nothing before it here) and from DONE (onboarding is over).
     */
    fun back(from: Step): Step? {
        if (from == Step.NAME || from == Step.DONE) return null
        var p = Step.entries[from.ordinal - 1]
        while (p != Step.NAME && !applies(p)) p = Step.entries[p.ordinal - 1]
        secrets.putAll(mapOf(STEP to p.name.encodeToByteArray()))
        return p
    }

    /**
     * The starters kept on, if the starters step was answered (any starter stored); null otherwise. Reads the
     * reminder store, so never on the main thread.
     */
    fun chosenStarters(): Set<String>? {
        val ids = Starters.ALL.map { it.id }.toSet()
        val stored = reminders.all().filter { it.id in ids }
        return if (stored.isEmpty()) null else stored.filter { it.on }.map { it.id }.toSet()
    }

    /** The record [begin] would write, for a caller that stores it together with the account itself. */
    fun record(path: Path): Map<String, ByteArray> =
        mapOf(STEP to Step.NAME.name.encodeToByteArray(), PATH to path.name.encodeToByteArray())

    /** An account arrived on this phone: start onboarding unless it already ran here. */
    fun begin(path: Path): Step {
        step()?.let { return it }
        secrets.putAll(mapOf(STEP to Step.NAME.name.encodeToByteArray(), PATH to path.name.encodeToByteArray()))
        return Step.NAME
    }

    /** The account left this phone: the next one starts again. */
    fun forget() = secrets.remove(STEP, PATH, DEVICE_NAME, SYNC_ON, SYNC_PENDING, NAME_PENDING)

    /** The step after [s] for this phone. */
    fun after(s: Step): Step {
        var n = Step.entries[s.ordinal + 1]
        while (n != Step.DONE && !applies(n)) n = Step.entries[n.ordinal + 1]
        return n
    }

    private fun applies(s: Step) = when (s) {
        Step.NOTIFICATIONS -> sdk >= 33 // asked at runtime from Android 13 only
        Step.STARTERS, Step.SYNC -> path() == Path.ACCOUNT
        else -> true
    }

    private fun go(from: Step, extra: Map<String, ByteArray> = emptyMap()): Step {
        val next = after(from)
        // a new account's onboarding ends however it ends (starters saved or skipped): reminders follow this phone's
        // zone unless one is set (issue #20: skipped, it stayed "UTC" and reminders fired on UTC hours). Only a guess:
        // a failure never keeps onboarding from ending, since every start and reminder check retry it ([zoneIfDone]).
        if (next == Step.DONE) runCatching { guessZone() }
        secrets.putAll(extra + (STEP to next.name.encodeToByteArray()))
        return next
    }

    fun deviceName(): String? = secrets.getString(DEVICE_NAME)

    /** The name is kept here at once, and marked for the server until [nameSent]. */
    fun named(name: String): Step {
        val n = name.trim()
        require(n.isNotEmpty() && n.length <= MAX_NAME) { "bad name" }
        return go(Step.NAME, mapOf(DEVICE_NAME to n.encodeToByteArray(), NAME_PENDING to byteArrayOf(1)))
    }

    fun namePending(): Boolean = secrets.get(NAME_PENDING) != null

    fun nameSent() = secrets.remove(NAME_PENDING)

    /**
     * Once a new account's onboarding is over, reminders follow this phone's zone unless one is stored (a guess with
     * the lowest stamp, so a real zone the account has wins when sync brings it). Called at every start and before
     * every reminder check: a phone that ended onboarding before issue #20's fix never runs [go] again, and the device
     * id the guess is stamped with may only arrive after onboarding ends (registration finishes later). Idempotent.
     */
    fun zoneIfDone() {
        if (step() == Step.DONE) guessZone()
    }

    /**
     * A new account made here at once; a joined phone only once a pull has read the account and found no zone (as
     * wellbeing #20/#36: the device run found a joiner left on "UTC (not chosen yet)"). Every guess carries the made-up
     * stamp `0000000000000-0000-<deviceId>`, so a zone chosen on any device wins. Between two guesses the higher device
     * id wins: a joiner's guess can still replace a zone another phone only guessed if that guess reaches it later.
     */
    private fun guessZone() {
        if (path() == Path.ACCOUNT || reminders.accountRead()) zone()?.let(reminders::zoneIfUnset)
    }

    /** Usage Access answered (turned on, or skipped). */
    fun usageDone(): Step = go(Step.USAGE)

    fun notificationsDone(): Step = go(Step.NOTIFICATIONS)

    /** The starters the person kept on (by id); none stored when skipped. */
    fun startersChosen(on: Set<String>?): Step {
        if (on != null) {
            reminders.put(Starters.ALL.map { it.copy(on = it.id in on) })
            runCatching { guessZone() } // the starters follow this zone at once; a failure is retried (zoneIfDone)
        }
        return go(Step.STARTERS)
    }

    /** Kept, and marked for the server (`PATCH /api/devices/{id}` `{sync}`) until the sync runner has sent it. */
    fun syncChosen(on: Boolean): Step =
        go(Step.SYNC, mapOf(SYNC_ON to byteArrayOf(if (on) 1 else 0), SYNC_PENDING to byteArrayOf(1)))

    /** Skipped: no choice recorded; sync stays as the server has it (on for a new device). */
    fun syncSkipped(): Step = go(Step.SYNC)

    fun syncOn(): Boolean? = secrets.get(SYNC_ON)?.let { it.isNotEmpty() && it[0] == 1.toByte() }

    companion object {
        const val MAX_NAME = 80 // POST/PATCH /api/devices name ≤ 80
        const val STEP = "onboarding_step"
        const val PATH = "onboarding_path"
        const val DEVICE_NAME = "device_name"
        const val NAME_PENDING = "device_name_pending"
        const val SYNC_ON = "sync_on"
        const val SYNC_PENDING = "sync_choice_pending"

        /**
         * Onboarding is over (or never ran: an install from before it). Sync waits until then, so nothing leaves
         * this phone before the person has answered "Sync your devices".
         */
        fun finished(secrets: Secrets): Boolean = secrets.getString(STEP).let { it == null || it == Step.DONE.name }

        /** The sync choice not sent to the server yet, or null. */
        fun pendingSyncChoice(secrets: Secrets): Boolean? =
            if (secrets.get(SYNC_PENDING) == null) null else secrets.get(SYNC_ON)?.let { it.isNotEmpty() && it[0] == 1.toByte() }

    }
}

/** A reminder as JSON text, with the web's field names (RECORDS.md), for the local store. */
object ReminderJson {
    private fun s(v: String) = JsonString(v)
    private fun b(v: Boolean) = JsonBool(v)

    fun write(r: Reminder): String {
        val trigger = when (val t = r.trigger) {
            is Reminder.Trigger.Clock -> JsonObject.of(
                "kind" to s("clock"),
                "every" to (t.every?.let { JsonNumber(it.toLong()) } ?: JsonNull),
                "at" to JsonArray(t.at.map(::s)),
            )
            is Reminder.Trigger.Screen -> JsonObject.of(
                "kind" to s("screen"), "after" to JsonNumber(t.after.toLong()), "pause" to JsonNumber(t.pause.toLong()),
            )
        }
        return Json.stringify(
            JsonObject.of(
                "id" to s(r.id), "title" to s(r.title), "message" to s(r.message), "icon" to s(r.icon),
                "trigger" to trigger, "days" to JsonArray(r.days.map(::b)), "from" to s(r.from), "until" to s(r.until),
                "devices" to (r.devices?.let { d -> JsonArray(d.map(::s)) } ?: JsonNull),
                "markDone" to b(r.markDone), "on" to b(r.on),
            ),
        )
    }

    fun read(text: String): Reminder {
        val o = Json.parse(text) as JsonObject
        fun str(k: String) = (o[k] as JsonString).value
        fun bool(k: String) = (o[k] as JsonBool).value
        val t = o["trigger"] as JsonObject
        val trigger = if ((t["kind"] as JsonString).value == "clock") {
            Reminder.Trigger.Clock(
                (t["every"] as? JsonNumber)?.value?.toInt(),
                (t["at"] as JsonArray).items.map { (it as JsonString).value },
            )
        } else {
            Reminder.Trigger.Screen((t["after"] as JsonNumber).value.toInt(), (t["pause"] as JsonNumber).value.toInt())
        }
        return Reminder(
            str("id"), str("title"), str("message"), str("icon"), trigger,
            (o["days"] as JsonArray).items.map { (it as JsonBool).value }, str("from"), str("until"),
            (o["devices"] as? JsonArray)?.items?.map { (it as JsonString).value }, bool("markDone"), bool("on"),
        )
    }
}
