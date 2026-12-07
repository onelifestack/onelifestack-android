package com.onelifestack.wellbeing.handover

import com.onelifestack.core.contract.JsonBool
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.handover.Handover
import com.onelifestack.core.sync.Field
import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.sync.Everyday
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.SyncedReminders
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

/** Task 4: the main app's screen time and reminders come over once, under this phone's own id, and nothing twice. */
class ImportFromMainAppTest {
    private val t = 1_764_583_200_000L // 2025-12-01 10:00Z
    private val today = java.time.Instant.ofEpochMilli(t).atZone(ZoneOffset.UTC).toLocalDate().toString()
    private val yesterday = java.time.LocalDate.parse(today).minusDays(1).toString()
    private val me = "local-uuid"
    private val raw = MemoryLocalStore()
    private val db = NoOutbox(raw)
    private val main = FakeMainApp()

    private val import = ImportFromMainApp(store = { db }, main = main, self = { me }, now = { t }, zone = { ZoneOffset.UTC })

    private fun stamp(n: Int) = "1764583200000-${n.toString().padStart(4, '0')}-main-phone"

    private fun mainHas() {
        main.rows[Handover.Kind.HOURS] = listOf(
            Handover.Hour("com.a", t - 3_600_000, 1200), Handover.Hour("com.a", t, 300), Handover.Hour("com.b", t, 60),
        )
        main.rows[Handover.Kind.SESSIONS] = listOf(Handover.Session("com.a", t - 3_000_000, t - 1_800_000))
        main.rows[Handover.Kind.APPS] = listOf(Handover.App("com.a", "App A", "Social", madeUp = true), Handover.App("com.b", "App B", "Work", madeUp = false))
        // today's are counted by this app's own first read (from midnight): only earlier days come over
        main.rows[Handover.Kind.PICKUPS] = listOf(Handover.Pickups(yesterday, 42), Handover.Pickups(today, 40))
        val water = Starters.ALL.first { it.id == "starter-water" }
        val fields = SyncedReminders.fieldsOf(water).mapValues { (k, v) -> Field(if (k == "from") JsonString("07:00") else v, stamp(1)) } +
            ("deleted" to Field(JsonBool(false), stamp(1)))
        main.rows[Handover.Kind.REMINDERS] = listOf(
            Handover.Fields(water.id, fields),
            Handover.Fields("gone", mapOf("title" to Field(JsonString("Old"), stamp(2)), "deleted" to Field(JsonBool(true), stamp(2)))),
        )
        main.rows[Handover.Kind.SETTINGS] = listOf(Handover.Fields("settings", mapOf("timezone" to Field(JsonString("Asia/Kolkata"), stamp(3)))))
        main.rows[Handover.Kind.EVENTS] = listOf(Handover.Event(water.id, "2026-12-01@10:00", "fired", t))
    }

    @Test fun importsOnceAndMarksDone() {
        mainHas()
        val r = import.run()
        assertTrue(r is ImportFromMainApp.Result.Imported)
        // this phone's own id everywhere: one phone, not two devices
        assertEquals(setOf("$me|com.a|${t - 3_600_000}", "$me|com.a|$t", "$me|com.b|$t"), raw.hours.keys)
        assertEquals(1200, raw.hour(me, "com.a", t - 3_600_000)!!.seconds)
        assertEquals(listOf("$me|com.a|${t - 3_000_000}"), raw.sessions.keys.toList())
        assertTrue(raw.hours.values.all { it.hlc!!.endsWith("-$me") })
        assertEquals("Social", raw.app("com.a")!!.category)
        assertTrue("a made-up name stays made up", raw.app("com.a")!!.hlc!!.startsWith("0000000000000-"))
        assertEquals(42, raw.pickupRows[yesterday])
        assertNull("today's pickups aren't counted twice", raw.pickupRows[today])
        val water = SyncedReminders.read("starter-water", raw.reminders["starter-water"]!!)!!
        assertEquals("07:00", water.from)
        assertTrue(raw.reminders["starter-water"]!!.values.all { it.h.endsWith("-$me") })
        assertNull("a reminder deleted there isn't brought back", raw.reminders["gone"])
        assertEquals(JsonString("Asia/Kolkata"), raw.settings[Own.SETTINGS_ID]!!["timezone"]!!.v)
        assertEquals(listOf("starter-water|2026-12-01@10:00|$me|fired|$t"), raw.events.keys.toList())
        assertTrue(raw.kvs.containsKey(ImportFromMainApp.DONE))
        assertEquals(1, main.told)
        assertTrue("no account device: nothing queued", raw.outboxRows.isEmpty())
    }

    @Test fun theImportIsIdempotent() {
        mainHas()
        raw.setKv(Everyday.DEVICE, me) // a phone already on the account: imported rows go up with the next round
        import.run()
        val rows = listOf(raw.hours.toMap(), raw.sessions.toMap(), raw.apps.toMap(), raw.reminders.toMap(), raw.settings.toMap(), raw.events.toMap(), raw.pickupRows.toMap())
        val queued = raw.outboxRows.size
        assertTrue("queued once", queued > 0)
        // run again as if the mark were lost (a crash between the write and the mark can't happen: one transaction)
        raw.kvs.remove(ImportFromMainApp.DONE)
        raw.kvs.remove(ImportFromMainApp.TOLD)
        raw.kvs.remove(ImportFromMainApp.FIRST) // every kind again, reminders and settings too
        import.run()
        assertEquals(rows, listOf(raw.hours.toMap(), raw.sessions.toMap(), raw.apps.toMap(), raw.reminders.toMap(), raw.settings.toMap(), raw.events.toMap(), raw.pickupRows.toMap()))
        assertEquals("nothing queued twice", queued, raw.outboxRows.size)
        // and with the mark: nothing is read at all
        val reads = main.pageReads
        assertEquals(ImportFromMainApp.Result.AlreadyDone, import.run())
        assertEquals(reads, main.pageReads)
    }

    @Test fun timeAlreadyCountedHereIsNeverCountedTwice() {
        mainHas()
        db.tx {
            Own.hour(db, me, "com.a", t, 900, t) // this app counted more of that hour already
            Own.session(db, SessionRec("$me|com.a|${t - 3_000_000}", me, "com.a", t - 3_000_000, t - 1_800_000, null), t)
        }
        import.run()
        assertEquals(900, raw.hour(me, "com.a", t)!!.seconds)
        assertEquals(1, raw.sessions.size)
    }

    @Test fun noMainAppNothingToImport() {
        main.installed = false
        assertEquals(ImportFromMainApp.Result.NoMainApp, import.run())
        assertTrue(raw.hours.isEmpty() && raw.reminders.isEmpty() && raw.kvs.isEmpty() && raw.outboxRows.isEmpty())
        assertEquals(0, main.told)
    }

    @Test fun mainAppRemindersSwitchedOffAfterImport() {
        mainHas()
        assertTrue(main.state()!!.remindersOn)
        import.run()
        assertEquals(1, main.told)
        assertTrue("the main app stops its reminders once told", !main.state()!!.remindersOn)
    }

    @Test fun aFailedAckIsRetriedWithoutImportingAgain() {
        mainHas()
        main.ackFails = true
        import.run()
        assertTrue(raw.kvs.containsKey(ImportFromMainApp.DONE))
        assertNull(raw.kvs[ImportFromMainApp.TOLD])
        val reads = main.pageReads
        main.ackFails = false
        assertEquals(ImportFromMainApp.Result.Told, import.run())
        assertEquals("no second import", reads, main.pageReads)
        assertEquals(1, main.told)
    }

    @Test fun aMainAppThatForgotTheHandoverIsImportedFromAgainWithoutTakingBackTheReminders() {
        mainHas()
        import.run()
        // edited here after the handover
        db.tx { Own.reminder(db, me, "starter-water", mapOf("from" to JsonString("09:30")), t + 60_000) }
        // the main app reinstalled: fresh starters, its reminders on again, and a slot it showed since
        main.forget()
        val water = Starters.ALL.first { it.id == "starter-water" }
        main.rows[Handover.Kind.REMINDERS] = listOf(Handover.Fields(water.id, SyncedReminders.fieldsOf(water).mapValues { (_, v) -> Field(v, "1764590000000-0000-main-phone") }))
        main.rows[Handover.Kind.SETTINGS] = listOf(Handover.Fields("settings", mapOf("timezone" to Field(JsonString("UTC"), "1764590000000-0001-main-phone"))))
        main.rows[Handover.Kind.EVENTS] = main.rows[Handover.Kind.EVENTS]!! + Handover.Event(water.id, "2026-12-01@11:00", "fired", t + 3_600_000)
        MainAppReminders.check(db, main.lookup())
        assertNull("the marks are dropped", raw.kvs[ImportFromMainApp.TOLD])
        assertTrue(import.run() is ImportFromMainApp.Result.Imported)
        assertEquals("told again", 1, main.told)
        assertEquals("the edit made here stays", "09:30", SyncedReminders.read("starter-water", raw.reminders["starter-water"]!!)!!.from)
        assertEquals(JsonString("Asia/Kolkata"), raw.settings[Own.SETTINGS_ID]!!["timezone"]!!.v)
        assertTrue("the slot it showed stays closed here", raw.events.keys.any { it.startsWith("starter-water|2026-12-01@11:00|$me|fired") })
    }

    @Test fun notImportedNorToldUntilThisAppCanCountAndShowReminders() {
        mainHas()
        var ready = false
        val imp = ImportFromMainApp(store = { db }, main = main, self = { me }, now = { t }, zone = { ZoneOffset.UTC }, ready = { ready })
        assertEquals(ImportFromMainApp.Result.NotYet, imp.run())
        assertEquals("the main app keeps counting and reminding", 0, main.told)
        assertTrue(raw.hours.isEmpty() && raw.kvs.isEmpty())
        ready = true
        assertTrue(imp.run() is ImportFromMainApp.Result.Imported)
        assertEquals(1, main.told)
    }

    @Test fun aMainAppWithNothingToHandOverIsNotToldYet() {
        // signed out or never used: nothing to bring, and told now it would stay handed over once it signs in
        assertEquals(ImportFromMainApp.Result.NotYet, import.run())
        assertEquals(0, main.told)
        assertTrue(raw.kvs.isEmpty())
        mainHas()
        assertTrue(import.run() is ImportFromMainApp.Result.Imported)
    }

    private fun waterHere(from: String, h: String) = db.tx {
        val water = Starters.ALL.first { it.id == "starter-water" }
        db.putFields(FieldTable.REMINDER, water.id, SyncedReminders.fieldsOf(water).mapValues { (k, v) -> Field(if (k == "from") JsonString(from) else v, h) })
    }

    @Test fun aNewerEditFromAnotherDeviceIsntOverwrittenByTheMainAppsOlderValue() {
        mainHas() // from=07:00, stamped 1764583200000 by the main app
        waterHere("08:15", "1764590000000-0000-web") // pulled from the web, later
        import.run()
        assertEquals("08:15", SyncedReminders.read("starter-water", raw.reminders["starter-water"]!!)!!.from)
    }

    @Test fun theMainAppsValueBeatsThisPhonesOwnStarterAndAnOlderEditFromElsewhere() {
        mainHas()
        waterHere("06:00", "1764500000000-0000-web") // an older web edit
        import.run()
        assertEquals("07:00", SyncedReminders.read("starter-water", raw.reminders["starter-water"]!!)!!.from)
        raw.kvs.clear()
        waterHere("06:00", "1764599999999-0000-$me") // this app's own starter, written at its onboarding
        import.run()
        assertEquals("07:00", SyncedReminders.read("starter-water", raw.reminders["starter-water"]!!)!!.from)
    }

    @Test fun aReminderDeletedInTheMainAppIsDeletedHereToo() {
        mainHas() // "gone" is deleted there
        db.tx { db.putFields(FieldTable.REMINDER, "gone", mapOf("title" to Field(JsonString("Old"), "1764500000000-0000-$me"), "deleted" to Field(JsonBool(false), "1764500000000-0000-$me"))) }
        import.run()
        assertEquals(JsonBool(true), raw.reminders["gone"]!!["deleted"]!!.v)
    }

    @Test fun anAnswerFromBeforeTheMainAppWasToldDoesntDropTheMarks() {
        mainHas()
        val stale = main.lookup() // asked before the import: not handed over yet
        val toldWhenAsked = MainAppReminders.told(db)
        import.run()
        MainAppReminders.check(db, stale, toldWhenAsked)
        assertTrue("still told", raw.kvs.containsKey(ImportFromMainApp.TOLD))
    }

    /**
     * Review #5: this app's data was cleared (or it was reinstalled) after the handover. The main app still says it was
     * handed over and still has its rows; this app's DONE mark is gone. It imports everything again and tells again.
     */
    @Test fun handedOverThereButNoMarksHereImportsAgainAndTellsAgain() {
        mainHas()
        main.told = 1 // handed over before this app's data was cleared
        val a = main.lookup() as MainApp.Lookup.Answered
        assertTrue(a.state.handedOver && a.state.hasData)
        assertTrue(raw.kvs.isEmpty())
        val r = import.run()
        assertTrue("imported again: $r", r is ImportFromMainApp.Result.Imported && r.told)
        assertEquals("told again", 2, main.told)
        assertEquals("reminders and settings too: nothing of them is left here", "07:00", SyncedReminders.read("starter-water", raw.reminders["starter-water"]!!)!!.from)
        assertTrue(raw.kvs.containsKey(ImportFromMainApp.DONE) && raw.kvs.containsKey(ImportFromMainApp.TOLD))
    }

    /**
     * Review of the fixes, finding 1: a re-import after the handover (this app's data cleared) brings the main app's
     * reminders and settings with the main app's own stamps, never stamped now, and queues none of them: the main app's
     * copy may be months old, and a newer edit on the account must still win when sync pulls it.
     */
    @Test fun aReimportAfterTheHandoverKeepsTheMainAppsStampsAndQueuesNoReminder() {
        mainHas()
        main.told = 1
        raw.setKv(Everyday.DEVICE, me) // on the account: anything stamped now would be queued
        assertTrue(import.run() is ImportFromMainApp.Result.Imported)
        assertTrue("the main app's own stamps", raw.reminders["starter-water"]!!.values.all { it.h == stamp(1) })
        assertEquals(stamp(3), raw.settings[Own.SETTINGS_ID]!!["timezone"]!!.h)
        assertTrue("no reminder or settings change queued", raw.outboxRows.values.none { it.t == "reminder" || it.t == "settings" })
        // a newer edit from the account, pulled later, beats it field by field (stamps compared, not import time)
        assertTrue(com.onelifestack.core.contract.Hlc.compare("1764590000000-0000-web", raw.reminders["starter-water"]!!["from"]!!.h) > 0)
    }

    /** Review #2/#6: the first handover waits for the person's yes on Home; nothing is read before it. */
    @Test fun theFirstImportWaitsForTheYes() {
        mainHas()
        var yes = false
        val imp = ImportFromMainApp(store = { db }, main = main, self = { me }, now = { t }, zone = { ZoneOffset.UTC }, agreed = { yes })
        assertEquals(ImportFromMainApp.Result.NotYet, imp.run())
        assertEquals(0, main.pageReads)
        assertEquals(0, main.told)
        yes = true
        assertTrue(imp.run() is ImportFromMainApp.Result.Imported)
    }

    @Test fun handedOverThereImportsAgainWithoutAskingAndKeepsThatTheMainAppSynced() {
        mainHas()
        main.told = 1
        main.syncOn = true
        val imp = ImportFromMainApp(store = { db }, main = main, self = { me }, now = { t }, zone = { ZoneOffset.UTC }, agreed = { false })
        assertTrue(imp.run() is ImportFromMainApp.Result.Imported)
        assertEquals("true", raw.kvs[ImportFromMainApp.MAIN_SYNC])
    }

    @Test fun historyOlderThanThirteenMonthsStaysBehind() {
        val old = t - 400L * 86_400_000
        main.rows[Handover.Kind.HOURS] = listOf(Handover.Hour("com.a", old, 60), Handover.Hour("com.a", t, 60))
        import.run()
        assertEquals(setOf("$me|com.a|$t"), raw.hours.keys)
    }
}
