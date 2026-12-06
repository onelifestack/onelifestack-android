package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.SyncDb
import com.onelifestack.wellbeing.usage.LocalStore
import java.time.Instant
import java.time.ZoneId

/**
 * The server keeps usage hours, sessions and reminder events for 13 months: it deletes those dated on or before the
 * same calendar day 13 months ago, in the account's time zone. The phone keeps to the same line: what is older is
 * neither queued for upload nor kept here (every device's rows).
 */
object Retention {
    const val MONTHS = 13L

    /** The first instant kept: the start of the day after today minus 13 months, in [zone]. Rows dated before it go. */
    fun cutoff(nowMs: Long, zone: ZoneId): Long {
        val lastDay = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().minusMonths(MONTHS)
        return lastDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /** The account's time zone (settings `timezone`) when it has one, else the phone's. */
    fun zone(db: SyncDb, phone: ZoneId = ZoneId.systemDefault()): ZoneId {
        val s = AccountSettings.read(db)
        return if (s.timezoneSet) ZoneId.of(s.timezone) else phone
    }

    /** Deletes usage hours, sessions (by start) and reminder events (by time) dated before [cutoff]. */
    fun prune(db: LocalStore, nowMs: Long, zone: ZoneId) {
        db.dropOlderThan(cutoff(nowMs, zone))
    }

    /**
     * The phone's own housekeeping, sync on or off (every read of screen time): [prune] in the account's zone when it
     * has one, else [phone]'s, in one transaction.
     */
    fun pruneHere(db: LocalStore, nowMs: Long, phone: ZoneId) {
        db.tx { prune(db, nowMs, zone(db, phone)) }
    }
}
