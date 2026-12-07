package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change
import com.onelifestack.core.contract.JsonNumber
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.wellbeing.usage.LocalStore
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * As the server's retention: usage hours, sessions and reminder events dated on or before the same calendar day
 * 13 months ago, in the account's time zone, go (every device's, here too).
 */
class RetentionTest {
    private fun ms(s: String) = Instant.parse(s).toEpochMilli()

    @Test fun cutoffInAZoneWithoutDst() {
        val kolkata = ZoneId.of("Asia/Kolkata") // +05:30 all year
        // today 2026-12-05 → last day kept away: 2025-11-05; everything from 2025-11-06 00:00 local stays
        assertEquals(ms("2025-11-05T18:30:00Z"), Retention.cutoff(ms("2026-12-05T12:00:00Z"), kolkata))
        assertEquals(ms("2025-11-06T00:00:00Z"), Retention.cutoff(ms("2026-12-05T00:00:00Z"), ZoneId.of("UTC")))
    }

    @Test fun cutoffInADstZoneUsesThatDaysOffset() {
        val berlin = ZoneId.of("Europe/Berlin")
        // now in summer (+02), the cutoff day in winter (+01): 2025-03-16T00:00+01:00
        assertEquals(ms("2025-03-15T23:00:00Z"), Retention.cutoff(ms("2026-04-15T10:00:00Z"), berlin))
        // now in winter, the cutoff day in summer: 2025-10-16T00:00+02:00
        assertEquals(ms("2025-10-15T22:00:00Z"), Retention.cutoff(ms("2026-11-15T10:00:00Z"), berlin))
        // the local day, not the UTC one: 2026-11-15T23:30Z is already the 16th in Berlin
        assertEquals(ms("2025-10-16T22:00:00Z"), Retention.cutoff(ms("2026-11-15T23:30:00Z"), berlin))
    }

    @Test fun aShortMonthClampsAsTheServerDoes() {
        // 2026-03-31 minus 13 months = 2025-02-28 → from 2025-03-01
        assertEquals(ms("2025-03-01T00:00:00Z"), Retention.cutoff(ms("2026-03-31T12:00:00Z"), ZoneId.of("UTC")))
    }

    @Test fun pruneDropsRowsBeforeTheBoundaryDayOfEveryDevice() {
        val db = MemoryLocalStore()
        val zone = ZoneId.of("UTC")
        val now = ms("2026-12-05T12:00:00Z")
        val before = ms("2025-11-06T00:00:00Z")
        for ((dev, start) in listOf("a" to before - 3_600_000, "b" to before - 3_600_000, "a" to before, "b" to before + 3_600_000)) {
            db.putHour(UsageHourRec(dev, "com.x", start, 60, "h"))
            db.putSession(SessionRec("$dev|com.x|$start", dev, "com.x", start, start + 7_200_000, "h"))
            db.addEvent(EventRec("r|s|$dev|done|$start", "r", dev, "s", "done", start))
        }
        db.addEvent(EventRec("r|s|a|done|${before - 1}", "r", "a", "s", "done", before - 1))
        Retention.prune(db, now, zone)
        assertEquals(listOf(before, before + 3_600_000), db.hours.values.map { it.hourStart }.sorted())
        // a session is dated by its start, even when it ends after the boundary
        assertEquals(listOf(before, before + 3_600_000), db.sessions.values.map { it.start }.sorted())
        assertEquals(listOf(before, before + 3_600_000), db.events.values.map { it.at }.sorted())
    }

    @Test fun withSyncOffThePhoneStillPrunesInTheAccountsZone() {
        val db = MemoryLocalStore()
        val tokyo = ZoneId.of("Asia/Tokyo")
        db.tx { Own.settings(db, "0f8fad5b-d9cb-469f-a165-70867728950e", mapOf("timezone" to JsonString("Asia/Tokyo")), 1L) }
        val now = ms("2026-12-05T12:00:00Z") // 21:00 in Tokyo; the first day kept there: 2025-11-06 (Tokyo)
        val before = Retention.cutoff(now, tokyo)
        assertEquals(ms("2025-11-05T15:00:00Z"), before)
        for (start in listOf(before - 3_600_000, before)) {
            db.putHour(UsageHourRec("a", "com.x", start, 60, null))
            db.putSession(SessionRec("a|com.x|$start", "a", "com.x", start, start + 60_000, null))
        }
        assertEquals(null, db.kv(Everyday.SYNC)) // never synced
        Retention.pruneHere(db, now, ZoneId.of("America/New_York"))
        assertEquals(listOf(before), db.hours.values.map { it.hourStart })
        assertEquals(listOf(before), db.sessions.values.map { it.start })
    }

    @Test fun theZoneIsTheAccountsWhenSetElseThePhones() {
        val db = MemoryLocalStore()
        val phone = ZoneId.of("America/New_York")
        assertEquals(phone, Retention.zone(db, phone))
        db.tx { Own.settings(db, "0f8fad5b-d9cb-469f-a165-70867728950e", mapOf("timezone" to JsonString("Asia/Tokyo")), 1L) }
        assertEquals(ZoneId.of("Asia/Tokyo"), Retention.zone(db, phone))
    }

    /** A synced zone this phone can't read (another device's typo, a newer tz name) never stops the prune. */
    @Test fun aZoneThisPhoneCantReadFallsBackToThePhones() {
        val db = MemoryLocalStore()
        val phone = ZoneId.of("America/New_York")
        db.tx { Own.settings(db, "0f8fad5b-d9cb-469f-a165-70867728950e", mapOf("timezone" to JsonString("Not/AZone")), 1L) }
        assertEquals(phone, Retention.zone(db, phone))
        Retention.pruneHere(db, ms("2026-12-05T12:00:00Z"), phone) // doesn't throw
    }

    /**
     * The outbox keeps to the same line: a queued change of a row dated before it is dropped with the row, never sent
     * (the server would only delete it again); a row on the boundary day goes up.
     */
    @Test fun queuedChangesOfPrunedRowsAreDroppedNotPushed() {
        val db = MemoryLocalStore()
        val zone = ZoneId.of("UTC")
        val now = ms("2026-12-05T12:00:00Z")
        val before = ms("2025-11-06T00:00:00Z")
        val dev = "0f8fad5b-d9cb-469f-a165-70867728950e"
        db.tx {
            for (start in listOf(before - 3_600_000, before)) {
                Own.hour(db, dev, "com.x", start, 60, now)
                Own.session(db, SessionRec("$dev|com.x|$start", dev, "com.x", start, start + 60_000, null), now)
                Own.event(db, dev, "r", "s", "done", start, now)
            }
            Own.settings(db, dev, mapOf("displayName" to JsonString("Me")), now) // undated: always kept
        }
        assertEquals(7, db.outbox(Int.MAX_VALUE).size)

        Retention.prune(db, now, zone)

        val left = db.outbox(Int.MAX_VALUE).map { (_, c) -> c.t to c.id }
        assertEquals(
            listOf(
                "usage_hour" to "$dev|com.x|$before",
                "session" to "$dev|com.x|$before",
                "reminder_event" to "r|s|$dev|done|$before",
                "settings" to Own.SETTINGS_ID,
            ),
            left,
        )
    }

    /** Review 6: the phone's own housekeeping (every read) leaves the outbox to the round, which prunes it before a push. */
    @Test fun theReadsHousekeepingLeavesTheOutboxToTheRound() {
        val db = MemoryLocalStore()
        val now = ms("2026-12-05T12:00:00Z")
        val old = ms("2025-11-06T00:00:00Z") - 3_600_000
        db.tx { Own.hour(db, "0f8fad5b-d9cb-469f-a165-70867728950e", "com.x", old, 60, now) }
        Retention.pruneHere(db, now, ZoneId.of("UTC"))
        assertEquals("the row goes", 0, db.hours.size)
        assertEquals("the queued change waits for the round's prune", 1, db.outbox(Int.MAX_VALUE).size)
        db.tx { Retention.prune(db, now, ZoneId.of("UTC")) } // the read left no mark that skips the round's prune
        assertEquals("the round drops it", 0, db.outbox(Int.MAX_VALUE).size)
    }

    /**
     * PR #31 review 3: a long outbox (sync paused for months) is pruned page by page, never read whole, and only when
     * the cutoff has moved since the last prune.
     */
    @Test fun aLongOutboxIsPrunedInPagesAndOnlyWhenTheLineMoves() {
        val mem = MemoryLocalStore()
        var pages = 0
        val db = object : LocalStore by mem {
            override fun outbox(limit: Int): List<Pair<Long, Change>> {
                check(limit <= Retention.PAGE) { "the whole outbox read ($limit)" }
                return mem.outbox(limit)
            }

            override fun outboxAfter(afterSeq: Long, limit: Int): List<Pair<Long, Change>> {
                check(limit <= Retention.PAGE) { "a page of $limit" }
                pages++
                return mem.outboxAfter(afterSeq, limit)
            }
        }
        val zone = ZoneId.of("UTC")
        val now = ms("2026-12-05T12:00:00Z")
        val before = ms("2025-11-06T00:00:00Z")
        val dev = "0f8fad5b-d9cb-469f-a165-70867728950e"
        val n = 50_000
        fun hourChange(start: Long) = Change(
            "usage_hour", "$dev|com.x|$start", "1764000000000-0000-$dev",
            JsonObject.of("hourStart" to JsonNumber(start), "seconds" to JsonNumber(60)),
        )
        // every other change dated an hour before the line, the rest on or after it
        for (i in 0 until n) {
            val start = if (i % 2 == 0) before - 3_600_000 - i * 1_000L else before + i * 1_000L
            mem.queue(hourChange(start))
        }

        db.tx { Retention.prune(db, now, zone) }

        val left = mem.outboxRows.values.map { ((it.body as JsonObject)["hourStart"] as JsonNumber).value }
        assertEquals(n / 2, left.size)
        assertTrue("only rows on or after the line stay", left.all { it >= before })
        assertTrue("read in pages", pages >= n / Retention.PAGE)

        val read = pages
        db.tx { Retention.prune(db, now + 3_600_000, zone) } // the same day: the line hasn't moved
        assertEquals("nothing read again", read, pages)
        db.tx { Retention.prune(db, now + 86_400_000, zone) } // the next day: pruned again
        assertTrue(pages > read)
    }
}
