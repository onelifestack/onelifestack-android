package com.onelifestack.wellbeing.onboarding

import com.onelifestack.account.Secrets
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

/** Reminders kept on this phone. */
interface ReminderStore {
    fun put(reminders: List<Reminder>)
    fun all(): List<Reminder>

    /** The reminder time zone becomes [zone] if there is none yet (the web's default is "UTC"). */
    fun zoneIfUnset(zone: String) = Unit
}

/**
 * Onboarding on first open (the main app's rules, spec 5.7, without the account steps): Usage Access (a plain reason
 * first, then system settings) → notifications (Android 13+) → starter reminders and this phone's time zone. Every
 * step can be skipped. No name step (this phone is named by its maker and model, on the account too) and
 * no sync step (sync is off until it is turned on in Settings, after its privacy copy). Kept in [Secrets] after every
 * step, so it resumes after the process dies (for example while the person is in system settings).
 */
class Onboarding(
    private val secrets: Secrets,
    private val sdk: Int,
    private val reminders: ReminderStore,
    /** This phone's time zone: reminders follow it once onboarding ends (else they'd fire on "UTC" hours). */
    private val zone: () -> String? = { null },
    /** False where no reminder can show (a TV shows no notifications): Usage Access is then the only step. */
    private val reminds: Boolean = true,
) {
    enum class Step { USAGE, NOTIFICATIONS, STARTERS, DONE }

    /** The step to show; a fresh install starts at the first one. */
    fun step(): Step = secrets.getString(STEP)?.let { s -> Step.entries.firstOrNull { it.name == s } ?: Step.DONE } ?: Step.USAGE

    /**
     * Back from [from]: the step before it that applies to this phone, stored (so a restart resumes there too).
     * Nothing entered is undone: the chosen starters stay as they were. Null from the first step and from DONE.
     */
    fun back(from: Step): Step? {
        if (from == Step.USAGE || from == Step.DONE) return null
        var p = Step.entries[from.ordinal - 1]
        while (p != Step.USAGE && !applies(p)) p = Step.entries[p.ordinal - 1]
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

    /** The step after [s] for this phone. */
    fun after(s: Step): Step {
        var n = Step.entries[s.ordinal + 1]
        while (n != Step.DONE && !applies(n)) n = Step.entries[n.ordinal + 1]
        return n
    }

    private fun applies(s: Step) = when (s) {
        Step.NOTIFICATIONS -> reminds && sdk >= 33 // asked at runtime from Android 13 only
        Step.STARTERS -> reminds
        else -> true
    }

    private fun go(from: Step): Step {
        val next = after(from)
        // onboarding ends however it ends (starters saved or skipped): reminders follow this phone's zone unless one is
        // set (issue #16: skipped, it stayed "UTC" and a 13:30 reminder fired at 19:00 in Kolkata). Only a guess: a
        // failure never keeps onboarding from ending, since every start and reminder check retry it ([zoneIfDone], #20).
        if (next == Step.DONE) runCatching { zone()?.let(reminders::zoneIfUnset) }
        secrets.putAll(mapOf(STEP to next.name.encodeToByteArray()))
        return next
    }

    /**
     * Once onboarding is over, reminders follow this phone's zone unless one is stored (a guess, as [go] writes).
     * Called at every app start and before every reminder check: an install that ended onboarding before issue #16's
     * fix never runs [go] again, so its reminders stayed on "UTC" until a reminder was saved (issue #20). Writes
     * nothing once a zone is stored, nor while signed in to an account with sync on (the store's `synced`: the
     * account's zone wins).
     */
    fun zoneIfDone() {
        if (step() == Step.DONE) zone()?.let(reminders::zoneIfUnset)
    }

    /** Usage Access answered (turned on, or skipped). */
    fun usageDone(): Step = go(Step.USAGE)

    fun notificationsDone(): Step = go(Step.NOTIFICATIONS)

    /** The starters the person kept on (by id); none stored when skipped. */
    fun startersChosen(on: Set<String>?): Step {
        if (on != null) reminders.put(Starters.ALL.map { it.copy(on = it.id in on) })
        return go(Step.STARTERS) // sets the zone (the last step)
    }

    companion object {
        const val STEP = "onboarding_step"

        /** Onboarding is over. Reminder checks wait until then. A fresh install (nothing stored) has not finished. */
        fun finished(secrets: Secrets): Boolean = secrets.getString(STEP) == Step.DONE.name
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
