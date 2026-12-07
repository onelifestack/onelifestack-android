package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.wellbeing.usage.LocalStore
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * This phone's device id. Before any account it is a random UUID made once and kept in the store's kv ([KEY]), and
 * every own row (sessions, usage hours, device_meta, reminder events) and HLC is stamped with it. Once the server gave
 * one ([Everyday.ensureDevice]), every own row is re-keyed to it ([ReKey]) and it is the id ([Everyday.DEVICE]); the
 * local one stays stored but is no longer used.
 */
object LocalDevice {
    const val KEY = "everyday.localDevice"

    /** The server's id when there is one, else the local id, made on first use. */
    fun id(db: SyncDb, newId: () -> String = { UUID.randomUUID().toString() }): String =
        db.tx { db.kv(Everyday.DEVICE) ?: db.kv(KEY) ?: newId().also { db.setKv(KEY, it) } }

    /**
     * This phone's name in its `device_meta` and on its rows: the account's name for its device (the one the person
     * chose, e.g. in the main app; [Everyday.NAME], from the server's device list) when known, else [model].
     */
    fun name(db: SyncDb, model: String): String = db.tx { db.kv(Everyday.NAME) }?.takeIf { it.isNotBlank() } ?: model

    /** How many days of pickups this phone's `device_meta` carries (as the main app's sync round). */
    const val PICKUP_DAYS = 30L
    private const val DAY = 24 * 60 * 60 * 1000L

    /**
     * This phone's own `device_meta` after a read: what the charts' pickups and "counted until" come from. The main
     * app writes it in its sync round; with no sync here, the read writes it. Nothing read yet: nothing to tell.
     */
    fun meta(db: LocalStore, self: String, name: String, zone: String, now: Long) {
        db.tx {
            val st = db.tracker() ?: return@tx
            val from = Instant.ofEpochMilli(now - PICKUP_DAYS * DAY).atZone(ZoneId.of(zone)).toLocalDate().toString()
            val pickups = db.pickupsFrom(from).mapValues { it.value.toLong() }.takeIf { it.isNotEmpty() }
            Own.deviceMeta(db, self, name, st.tracking.wire, st.readUntil, pickups, now)
        }
    }
}

/**
 * Own writes stamp an HLC as ever, but nothing is queued for sending while there is no account device: the whole
 * history is queued when the phone gets one ([Everyday.ensureDevice]). From then on (kv [Everyday.DEVICE] stored)
 * every change is queued, whether sync is on or paused (paused just doesn't send).
 */
class NoOutbox(
    private val inner: LocalStore,
    private val accountDevice: () -> Boolean = { inner.kv(Everyday.DEVICE) != null },
) : LocalStore by inner {
    override fun queue(c: Change) {
        if (accountDevice()) inner.queue(c)
    }
}
