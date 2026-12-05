package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.wellbeing.usage.LocalStore
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * This phone before any account (Task 2): its device id is a random UUID made once and kept in the store's kv, and
 * every own row (sessions, usage hours, device_meta, reminder events) and HLC is stamped with it. Task 3 re-keys it to
 * the id the server gives.
 */
object LocalDevice {
    const val KEY = "everyday.localDevice"

    /** The id, made on first use. */
    fun id(db: SyncDb, newId: () -> String = { UUID.randomUUID().toString() }): String =
        db.tx { db.kv(KEY) ?: newId().also { db.setKv(KEY, it) } }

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
 * Own writes stamp an HLC as ever, but nothing is queued for sending while there is no account device: Task 3 queues
 * the whole history when sync is switched on. The outbox table stays for it.
 */
class NoOutbox(private val inner: LocalStore, private val accountDevice: () -> Boolean = { false }) : LocalStore by inner {
    override fun queue(c: Change) {
        if (accountDevice()) inner.queue(c)
    }
}
