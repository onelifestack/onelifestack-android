package com.onelifestack.wellbeing.handover

import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.reminders.Due
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Both apps on one phone with the same clock reminder (#15 fix 2, plan Review Focus 4): one slot, exactly one
 * notification, before the import (the main app shows it), after it (this app does), and with no main app (this app
 * does). A main app too old to ask is the exception: both show it (review #3, fail open).
 *
 * The main app is played by a second runner over its own store: the same engine (the main app's is the copy this app
 * started from), showing only while its reminders are on, which is the rule its own runner keeps
 * (`:app` HandedOverRemindersTest). This app's runner is the real one with the real rule ([MainAppReminders]).
 */
class OneNotificationPerSlotTest {
    private fun at(hh: Int, mm: Int) = LocalDateTime.of(2026, 12, 1, hh, mm).toInstant(ZoneOffset.UTC).toEpochMilli()

    private var t = at(10, 0)
    private val main = FakeMainApp()
    private val mainDb = MemoryLocalStore()
    private val hereDb = MemoryLocalStore()
    private val posted = ArrayList<Pair<String, Due>>()

    private val mainRunner = ReminderRunner(
        store = { mainDb }, self = { "main-phone" }, now = { t }, screenInUse = { false }, syncOn = { false },
        notify = { posted += "main" to it },
        leftToMainApp = { if (main.remindersOn) { _ -> false } else { _ -> true } },
    )
    private val hereRunner = ReminderRunner(
        store = { hereDb }, self = { "local-uuid" }, now = { t }, screenInUse = { false }, syncOn = { false },
        notify = { posted += "wellbeing" to it },
        // the rule ScreenTimeService.leftToMainApp keeps, over this app's own marks
        leftToMainApp = { MainAppReminders.check(hereDb, main.lookup()) },
    )
    private fun import() = ImportFromMainApp(store = { hereDb }, main = main, self = { "local-uuid" }, now = { t }, zone = { ZoneOffset.UTC }).run()

    init {
        val water = Starters.ALL.first { it.id == "starter-water" }
        mainDb.tx { Own.reminder(mainDb, "main-phone", water.id, SyncedReminders.fieldsOf(water), at(8, 0)) }
        hereDb.tx { Own.reminder(hereDb, "local-uuid", water.id, SyncedReminders.fieldsOf(water), at(8, 0)) }
        main.rows[com.onelifestack.core.handover.Handover.Kind.HOURS] = listOf(com.onelifestack.core.handover.Handover.Hour("com.a", at(9, 0), 60))
    }

    private suspend fun slot(): List<String> {
        posted.clear()
        mainRunner.tick()
        hereRunner.tick()
        // a second check in the same slot (the 15-minute job, the alarm) adds nothing either
        mainRunner.tick()
        hereRunner.tick()
        assertEquals("one slot", setOf("2026-12-01@${"%02d".format(LocalDateTime.ofEpochSecond(t / 1000, 0, ZoneOffset.UTC).hour)}:00"), posted.map { it.second.slot }.toSet())
        return posted.map { it.first }
    }

    @Test fun bothAppsOnBeforeTheImportTheMainAppShowsItAlone() = runTest {
        assertEquals(listOf("main"), slot())
    }

    @Test fun afterTheImportThisAppShowsItAlone() = runTest {
        ImportFromMainApp(store = { hereDb }, main = main, self = { "local-uuid" }, now = { t }, zone = { ZoneOffset.UTC }).run()
        t = at(11, 0)
        assertEquals(listOf("wellbeing"), slot())
    }

    /**
     * Review #3 (controller's ruling): a main app that can't be asked is no longer left the slot. This app fails open
     * and shows it too; a duplicate is acceptable, silence is not. (Was: this app stepped back and showed none.)
     */
    @Test fun aMainAppTooOldToAskMeansThisAppShowsItsOwnToo() = runTest {
        main.old = true
        assertEquals(listOf("main", "wellbeing"), slot())
    }

    @Test fun noMainAppThisAppShowsIt() = runTest {
        main.installed = false
        assertEquals(listOf("wellbeing"), slot())
    }

    @Test fun aMainAppReinstalledAfterTheHandoverStillGivesOneNotificationAndIsToldAgain() = runTest {
        import()
        main.forget() // reinstalled or its data cleared: its reminders are on again
        t = at(11, 0)
        assertEquals(listOf("main"), slot())
        // the next start imports again (idempotent) and tells it again; from then on this app shows the slot
        assertTrue(import() is ImportFromMainApp.Result.Imported)
        assertEquals(1, main.told)
        t = at(12, 0)
        assertEquals(listOf("wellbeing"), slot())
    }

    @Test fun afterTheHandoverAMainAppThatDoesntAnswerDoesntSilenceThisOne() = runTest {
        import()
        main.old = true // no answer in time, or the provider gone
        t = at(11, 0)
        assertEquals(listOf("wellbeing"), slot())
    }

    @Test fun aScreenUseOrCustomReminderTheMainAppDoesntHaveStillShowsHere() = runTest {
        hereDb.tx { Own.reminder(hereDb, "local-uuid", "mine", SyncedReminders.fieldsOf(Starters.ALL.first { it.id == "starter-water" }.copy(id = "mine")), at(8, 0)) }
        posted.clear()
        mainRunner.tick()
        hereRunner.tick()
        assertEquals(listOf("main" to "starter-water", "wellbeing" to "mine"), posted.map { it.first to it.second.reminderId })
    }
}
