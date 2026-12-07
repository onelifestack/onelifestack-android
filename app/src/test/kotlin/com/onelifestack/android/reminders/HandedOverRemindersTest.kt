package com.onelifestack.android.reminders

import com.onelifestack.android.onboarding.Starters
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.MemoryLocalStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Once My Digital Well Being has imported, this app's reminders stop: no notification, no `fired`, no alarm. */
class HandedOverRemindersTest {
    private fun at(hh: Int, mm: Int) = LocalDateTime.of(2026, 12, 1, hh, mm).toInstant(ZoneOffset.UTC).toEpochMilli()

    private val me = "phone-1"
    private val db = MemoryLocalStore()
    private var handedOver = false
    private val shown = ArrayList<Due>()
    private val armed = ArrayList<Long?>()

    private val runner = ReminderRunner(
        store = { db }, self = { me }, now = { at(10, 0) }, screenInUse = { false }, syncOn = { false },
        notify = { shown += it }, arm = { armed += it }, handedOver = { handedOver },
    )

    init {
        val water = Starters.ALL.first { it.id == "starter-water" }
        db.tx { Own.reminder(db, me, water.id, SyncedReminders.fieldsOf(water), at(8, 0)) }
    }

    @Test fun beforeTheHandoverTheSlotShowsHere() = runTest {
        assertEquals(1, runner.tick().size)
        assertEquals(1, shown.size)
    }

    @Test fun afterTheHandoverNothingShowsNothingIsRecordedAndTheAlarmIsCancelled() = runTest {
        handedOver = true
        assertTrue(runner.tick().isEmpty())
        assertTrue(shown.isEmpty())
        assertTrue("no fired record", db.events.isEmpty())
        assertEquals(listOf<Long?>(null), armed)
    }
}
