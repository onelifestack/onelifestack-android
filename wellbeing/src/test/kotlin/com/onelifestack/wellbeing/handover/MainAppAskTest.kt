package com.onelifestack.wellbeing.handover

import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.reminders.Due
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch

/**
 * Review #3 and #7: a reminder check asks the main app which reminders it still shows, waiting at most 3 s. When it
 * can't be asked (no answer in time, too old, not started, a failure), this app shows its own: a rare duplicate is
 * acceptable, silence is not.
 */
class MainAppAskTest {
    private val t = LocalDateTime.of(2026, 12, 1, 10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val db = MemoryLocalStore().also { d ->
        val water = Starters.ALL.first { it.id == "starter-water" }
        d.tx { Own.reminder(d, "local-uuid", water.id, SyncedReminders.fieldsOf(water), t - 7_200_000) }
    }
    private val posted = ArrayList<Due>()
    private val asking = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hang = CountDownLatch(1)

    @After fun tearDown() {
        hang.countDown()
        asking.cancel()
    }

    private fun runner(ask: suspend () -> (String) -> Boolean) = ReminderRunner(
        store = { db }, self = { "local-uuid" }, now = { t }, screenInUse = { false }, syncOn = { false },
        notify = { posted += it }, leftToMainApp = ask,
    )

    @Test fun aMainAppThatCantBeAskedLeavesThisAppToShowTheSlot() = runTest {
        assertFalse("nothing is left to it", MainAppReminders.check(db, MainApp.Lookup.Unknown)("starter-water"))
        runner { MainAppReminders.check(db, MainApp.Lookup.Unknown) }.tick()
        assertEquals(listOf("starter-water"), posted.map { it.reminderId })
    }

    @Test fun noAnswerWithinThreeSecondsCountsAsUnknownAndTheSlotIsShownHere() = runTest {
        val ask = MainAppAsk(
            store = { db },
            lookup = {
                hang.await() // a main app that is slow to start: never answers within the test
                MainApp.Lookup.Answered(com.onelifestack.core.handover.Handover.State(true, setOf("starter-water"), true, false))
            },
            asking = asking,
            io = Dispatchers.Unconfined,
        )
        val left = ask.leftToMainApp()
        assertEquals("waited exactly the limit", MainAppAsk.LIMIT_MS, testScheduler.currentTime)
        assertEquals(3_000L, MainAppAsk.LIMIT_MS)
        assertFalse(left("starter-water"))
        runner(ask::leftToMainApp).tick()
        assertEquals(listOf("starter-water"), posted.map { it.reminderId })
    }

    @Test fun anAskThatFailsShowsTheSlotHere() = runTest {
        val ask = MainAppAsk(store = { db }, lookup = { throw SecurityException("package manager") }, asking = asking, io = Dispatchers.Unconfined)
        runner(ask::leftToMainApp).tick()
        assertEquals(listOf("starter-water"), posted.map { it.reminderId })
    }

    @Test fun aRunnerWhoseAskThrowsStillShowsTheSlot() = runTest {
        runner { throw IllegalStateException("store locked") }.tick()
        assertEquals(listOf("starter-water"), posted.map { it.reminderId })
    }
}
