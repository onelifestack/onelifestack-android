package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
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

    /**
     * The account's time zone (settings `timezone`) when it has one this phone can read, else the phone's.
     * [AccountSettings.read] already drops an unreadable zone; the `runCatching` keeps that true here whatever it does.
     */
    fun zone(db: SyncDb, phone: ZoneId = ZoneId.systemDefault()): ZoneId {
        val s = AccountSettings.read(db)
        if (!s.timezoneSet) return phone
        return runCatching { ZoneId.of(s.timezone) }.getOrDefault(phone)
    }

    /** kv: the cutoff (ms) of the last [prune], so a round only prunes again once the line has moved. */
    const val PRUNED = "everyday.prunedBefore"

    /** How many queued changes [prune] reads at a time. */
    const val PAGE = 500

    /**
     * Deletes usage hours, sessions (by start) and reminder events (by time) dated before [cutoff], and their queued
     * changes: the server would delete them again at once, so they are never sent. The rows every time; the outbox
     * only when the cutoff moved since the last prune ([PRUNED]: a new day, or another zone), read [PAGE] changes at a
     * time, never whole (it grows while sync is paused). Called in the caller's transaction.
     *
     * A change of a row already past the line, queued after the prune at that same line, waits for the next day's
     * prune (the server deletes it on arrival meanwhile); every own write dates its rows now, so none is expected.
     */
    fun prune(db: LocalStore, nowMs: Long, zone: ZoneId) {
        val before = cutoff(nowMs, zone)
        db.dropOlderThan(before) // a few indexed deletes: every time (pulled rows may be older)
        if (db.kv(PRUNED) == before.toString()) return
        var after = Long.MIN_VALUE
        while (true) {
            val page = db.outboxAfter(after, PAGE)
            for ((seq, c) in page) {
                val at = dated(c) ?: continue
                if (at < before) db.deleteOutbox(seq)
            }
            if (page.size < PAGE) break
            after = page.last().first
        }
        db.setKv(PRUNED, before.toString())
    }

    /** When a queued change's row is dated (an hour's start, a session's start, an event's time); null: undated. */
    private fun dated(c: Change): Long? {
        val key = when (c.t) {
            "usage_hour" -> "hourStart"
            "session" -> "start"
            "reminder_event" -> "at"
            else -> return null
        }
        return ((c.body as? JsonObject)?.get(key) as? JsonNumber)?.value
    }

    /**
     * The phone's own housekeeping, sync on or off (every read of screen time): the rows [prune] deletes, in the
     * account's zone when it has one, else [phone]'s, in one transaction. The outbox is left to the round's [prune]
     * before its push, so a read never parses a long outbox (it grows while sync is paused).
     */
    fun pruneHere(db: LocalStore, nowMs: Long, phone: ZoneId) {
        db.tx { db.dropOlderThan(cutoff(nowMs, zone(db, phone))) }
    }
}
