package com.onelifestack.android.reminders

import com.onelifestack.android.contract.CannotOpen
import com.onelifestack.android.contract.DataKey
import com.onelifestack.android.contract.Presence
import com.onelifestack.android.net.PresenceItem
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.sync.AccountSettings
import com.onelifestack.android.sync.FieldTable
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.LocalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The phone's reminder host (the web's `ReminderHost` + `firing.ts`), pure over its pieces so the JVM tests drive it:
 * [tick] reads the reminders, recent events, the account's settings, this phone's own use and others' sessions,
 * asks [Engine.dueOnPhone], and for each due slot records `fired` (a synced `reminder_event`), tells the others
 * (a presence ping with `fired`, best effort), then shows the notification. Then it arms the next check at
 * [Engine.nextDue]. [act] records Done, Snooze or Skip from a notification action.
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
    /** Others' latest pings, still sealed (empty when signed out or offline). */
    private val fetchPresence: suspend () -> List<PresenceItem> = { emptyList() },
    /** This phone's ping, sealed by the caller: `fired` = `<reminderId>|<slot>`. */
    private val announce: suspend (Presence) -> Unit = {},
    private val dataKey: () -> DataKey? = { null },
    private val notify: (Due) -> Unit,
    /** The next check (epoch ms), or null when nothing is due within a day (the 15-minute job still runs). */
    private val arm: (Long?) -> Unit = {},
    /** A local change to send: plan a sync round. */
    private val changed: () -> Unit = {},
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private val mutex = Mutex()

    /** Shows what is due now on this phone; returns it. Nothing without a device id (events need one). */
    suspend fun tick(): List<Due> = mutex.withLock {
        val me = self() ?: return@withLock emptyList()
        val t = now()
        val sync = syncOn()
        val peers = if (sync) peers(me) else emptyList()
        val input = input(me, t, sync, peers)
        val due = if (canShow()) Engine.dueOnPhone(input) else emptyList()
        val shown = ArrayList<Due>()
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
            try {
                if (sync) announce(Presence("idle", null, t, Engine.firedKey(d.reminderId, d.slot)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("reminder: fired not announced", e) // sync off, paused, offline: the synced event still tells them
            }
            runCatching { notify(d) }.onFailure { log("reminder: not shown", it) }
            shown += d
        }
        if (shown.isNotEmpty()) changed()
        armNext(me, t, sync, peers)
        shown
    }

    /**
     * Done, Snooze (10 min) or Skip from a notification: a synced `reminder_event` at now, then the next check is
     * armed (a snooze comes back 10 minutes later). False when it couldn't be recorded.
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

    data class Snapshot(val reminders: List<Reminder>, val events: List<com.onelifestack.android.sync.EventRec>, val settings: AccountSettings)

    private fun armNext(me: String, t: Long, sync: Boolean, peers: List<PeerPresence>) {
        val next = try {
            Engine.nextDue(input(me, t, sync, peers))?.second
        } catch (e: Exception) {
            log("reminder: next not worked out", e)
            null
        }
        // never in the past (a slot due right now was just handled): at least a minute on
        arm(next?.let { maxOf(it, t + MIN_GAP_MS) })
    }

    private fun reminders(db: LocalStore): List<Reminder> = db.allFields(FieldTable.REMINDER).mapNotNull { (id, f) -> SyncedReminders.read(id, f) }

    private fun input(me: String, t: Long, sync: Boolean, peers: List<PeerPresence>): EngineInput {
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
                reminders = reminders(db),
                events = db.eventsFrom(t - EVENTS_MS),
                quietHours = settings.quietHours,
                selfSpans = own + listOfNotNull(open),
            )
        }
    }

    /** Others' pings opened with the data key; kinds from the synced `device_meta`. One that won't open is left out. */
    private suspend fun peers(me: String): List<PeerPresence> {
        val key = dataKey() ?: return emptyList()
        val items = try {
            fetchPresence()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("reminder: presence not fetched", e)
            return emptyList()
        }
        val kinds = store().let { db -> db.tx { db.allDevices().associate { it.deviceId to it.kind } } }
        return openPeers(items, key, kinds, me)
    }

    companion object {
        /** Events older than this can't affect a slot that can still fire (clock: today and yesterday). */
        const val EVENTS_MS = 2 * 86_400_000L
        const val SESSIONS_MS = 12 * 3_600_000L
        const val MIN_GAP_MS = 60_000L

        fun openPeers(items: List<PresenceItem>, key: DataKey, kinds: Map<String, String>, me: String): List<PeerPresence> =
            items.mapNotNull { it ->
                val kind = kinds[it.device] ?: return@mapNotNull null
                if (it.device == me) return@mapNotNull null
                try {
                    val p = Presence.open(key, it.device, it.sealed)
                    PeerPresence(it.device, kind, p.state, p.inUseSince, p.lastInputAt, p.fired)
                } catch (e: CannotOpen) {
                    null // an old key or a tampered ping
                }
            }
    }
}
