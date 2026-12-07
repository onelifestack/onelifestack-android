package com.onelifestack.wellbeing.reminders

import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.LocalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The phone's reminder host (the web's `ReminderHost` + `firing.ts`), pure over its pieces so the JVM tests drive it:
 * [tick] reads the reminders, recent events, the settings, this phone's own use and others' sessions, asks
 * [Engine.dueOnPhone], and for each due slot records `fired` (a `reminder_event`) and shows the notification, then arms
 * the next check at [Engine.nextDue]. [act] records Done, Snooze or Skip from a notification action.
 *
 * The main app's runner, copied, without presence routing: it never reads others' pings and announces nothing (the
 * sync round sends this phone's ping), so there are never peers and clock reminders always show here. With sync on,
 * other devices' synced sessions count towards continuous use.
 */
class ReminderRunner(
    private val store: () -> LocalStore,
    private val self: () -> String?,
    private val now: () -> Long,
    /** Is this phone's screen in use now (on and unlocked)? */
    private val screenInUse: () -> Boolean,
    /** Sync on for this phone (peers count only then). */
    private val syncOn: () -> Boolean,
    /**
     * Notifications allowed? If not, nothing fires here: a `fired` record would close the slot on every device while
     * nobody saw it. The next check is still armed.
     */
    private val canShow: () -> Boolean = { true },
    private val notify: (Due) -> Unit,
    /** The next check (epoch ms), or null when nothing is due within a day (the 15-minute job still runs). */
    private val arm: (Long?) -> Unit = {},
    /** A local change to send: plan a sync round. */
    private val changed: () -> Unit = {},
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /**
     * The reminders the main app still shows on this phone (before the handover, or an older main app:
     * [com.onelifestack.wellbeing.handover.MainAppReminders]): left to it, so a slot is shown once on this phone. Asked
     * once per check, before the lock (it may wait on the main app's process).
     */
    private val leftToMainApp: suspend () -> (String) -> Boolean = { { _ -> false } },
) {
    private val mutex = Mutex()

    /**
     * Shows what is due now on this phone; returns it. Nothing without a device id (events need one). Runs inside
     * `goAsync()` receivers: the lock covers only the local decide, record and show (the notification goes up right
     * after its `fired` record).
     */
    suspend fun tick(): List<Due> {
        val me = self() ?: return emptyList()
        val sync = syncOn()
        val peers = emptyList<PeerPresence>() // no presence routing here (see the class note)
        // a failed ask leaves nothing to the main app: this app shows its own (review #3: never silence)
        val mainShows: (String) -> Boolean = try {
            leftToMainApp()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("reminder: the main app couldn't be asked", e)
            NONE_LEFT
        }
        val shown = mutex.withLock {
            val t = now()
            val input = input(me, t, sync, peers, mainShows)
            val due = if (canShow()) Engine.dueOnPhone(input) else emptyList()
            val shown = ArrayList<Pair<Due, Long>>()
            for (d in due) {
                // recorded first: once `fired` is stored the slot is closed here, so a second tick never shows it twice
                val recorded = try {
                    store().let { db -> db.tx { Own.event(db, me, d.reminderId, d.slot, "fired", t, t) } }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("reminder: fired not recorded", e)
                    false
                }
                if (!recorded) continue // never shown without its record: it would come back on every tick
                // shown at once: nothing between the record and the notification can wait on the network
                runCatching { notify(d) }.onFailure { log("reminder: not shown", it) }
                shown += d to t
            }
            armNext(me, t, sync, peers, mainShows)
            shown
        }
        if (shown.isNotEmpty()) changed()
        return shown.map { it.first }
    }

    /**
     * Done, Snooze (10 min) or Skip from a notification: a synced `reminder_event` at now, then the next check is
     * armed (a snooze comes back 10 minutes later). False when it couldn't be recorded. No network: the lock is only
     * ever held for local work, so this never waits on a tick's network call.
     */
    suspend fun act(reminderId: String, slot: String, action: String): Boolean = mutex.withLock {
        require(action == "done" || action == "snoozed" || action == "skipped") { "unknown action" }
        val me = self() ?: return@withLock false
        val t = now()
        try {
            store().let { db -> db.tx { Own.event(db, me, reminderId, slot, action, t, t) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("reminder: $action not recorded", e)
            return@withLock false
        }
        changed()
        armNext(me, t, syncOn(), emptyList())
        true
    }

    /** What the reminders list and Home show: the reminders, the events of the last two days and the settings. */
    fun snapshot(): Snapshot {
        val t = now()
        val db = store()
        return db.tx {
            Snapshot(
                reminders(db),
                db.eventsFrom(t - EVENTS_MS),
                AccountSettings.read(db),
            )
        }
    }

    /** When each reminder is next due (the list's "Next at"), from this phone's view now; no peers. */
    fun upcoming(): Map<String, Long> {
        val me = self() ?: return emptyMap()
        val t = now()
        val input = input(me, t, syncOn(), emptyList())
        return input.reminders.mapNotNull { r -> Engine.nextAt(input, r)?.let { r.id to it } }.toMap()
    }

    data class Snapshot(val reminders: List<Reminder>, val events: List<com.onelifestack.core.sync.EventRec>, val settings: AccountSettings)

    private fun armNext(me: String, t: Long, sync: Boolean, peers: List<PeerPresence>, mainShows: (String) -> Boolean = { false }) {
        val next = try {
            Engine.nextDue(input(me, t, sync, peers, mainShows))?.second
        } catch (e: Exception) {
            log("reminder: next not worked out", e)
            null
        }
        // never in the past (a slot due right now was just handled): at least a minute on
        arm(next?.let { maxOf(it, t + MIN_GAP_MS) })
    }

    private fun reminders(db: LocalStore): List<Reminder> = db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f) }

    /** [mainShows]: reminders left to the main app are out of this check (neither shown nor armed for). */
    private fun input(me: String, t: Long, sync: Boolean, peers: List<PeerPresence>, mainShows: (String) -> Boolean = { false }): EngineInput {
        val db = store()
        return db.tx {
            val settings = AccountSettings.read(db)
            val sessions = db.sessionsBetween(t - SESSIONS_MS, t + 60_000)
            val own = sessions.filter { it.deviceId == me }.map { it.start to it.end }
            val open = db.tracker()?.open(t)?.let { it.start to it.end }
            val inUse = screenInUse()
            EngineInput(
                now = t,
                timeZone = settings.timezone,
                // in use: since the app in front opened (the spans chain the rest); its input counts as now
                self = Self(me, inUse, if (inUse) open?.first ?: t else null),
                syncOn = sync,
                peers = peers,
                sessions = sessions.filter { it.deviceId != me },
                reminders = reminders(db).filterNot { mainShows(it.id) },
                events = db.eventsFrom(t - EVENTS_MS),
                quietHours = settings.quietHours,
                selfSpans = own + listOfNotNull(open),
            )
        }
    }

    companion object {
        private val NONE_LEFT: (String) -> Boolean = { _ -> false }

        /** Events older than this can't affect a slot that can still fire (clock: today and yesterday). */
        const val EVENTS_MS = 2 * 86_400_000L
        const val SESSIONS_MS = 12 * 3_600_000L
        const val MIN_GAP_MS = 60_000L
    }
}
