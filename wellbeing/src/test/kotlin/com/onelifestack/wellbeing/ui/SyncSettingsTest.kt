package com.onelifestack.wellbeing.ui

import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.net.ApiError
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.sync.Everyday as Sync
import com.onelifestack.wellbeing.sync.EverydayRunner
import com.onelifestack.wellbeing.sync.FakeEverydayServer
import com.onelifestack.wellbeing.sync.LocalDevice
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.sync.Own
import com.onelifestack.wellbeing.sync.UnlinkedNotice
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.Today
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * Settings → Sync & data with the real runner over the in-memory server: Sign in first (the main app's, or this app's
 * own in the browser), then the switch: on reaches the server in order (register, the switch, a push), a failure or a
 * server that never answers leaves it off and says so, off switches the server off, and a phone removed from the
 * account is told.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncSettingsTest {
    private val now = Instant.parse("2026-12-05T10:00:00Z").toEpochMilli()
    private val server = FakeEverydayServer { now }
    private val db = MemoryLocalStore()
    private val store = NoOutbox(db)
    private val api = server.client("phone")
    private val runner = EverydayRunner({ store }, api, { "Pixel" }, { now }, { ZoneId.of("UTC") })

    private var account = AccountView(signedIn = true, holder = false)

    private inner class Data : TabsData {
        override fun now() = this@SyncSettingsTest.now
        override fun phoneZone() = "UTC"
        override fun selfId() = LocalDevice.id(store)
        override fun usage(from: Long, to: Long) = UsageRows()
        override fun snapshot() = ReminderRunner.Snapshot(emptyList(), emptyList(), AccountSettings())
        override fun upcoming() = emptyMap<String, Long>()
        override fun saveReminder(before: Reminder?, after: Reminder) = true
        override fun deleteReminder(id: String) = Unit
        override fun saveSettings(patch: Map<String, JsonValue>) = Unit
        override fun syncOn() = store.tx { Sync.syncChoice(store) }
        override fun syncNotice() = Sync.notice(store)
        override suspend fun account() = this@SyncSettingsTest.account
        override fun newId() = "new-1"
        override val version = "0.1.0"
    }

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today? = null
    }

    /** This app's own sign-in, faked: the browser's "intent" is a string; the redirect signs in unless [declined]. */
    private inner class OwnSignIn : AppController.Account {
        var started = 0
        var cancelled = 0
        var declined = false
        override suspend fun startSignIn(): Any? {
            started++
            return if (account.holder) null else "browser-intent"
        }

        override suspend fun finishSignIn(redirect: String): Boolean {
            if (declined) return false
            account = account.copy(signedIn = true)
            return true
        }

        override suspend fun cancelSignIn() { cancelled++ }
    }

    private val signIn = OwnSignIn()
    private var localFails = false
    private val launched = ArrayList<AppController.Launch>()
    private val browser = ArrayList<Any>()

    private var signInAvailable = true

    private suspend fun TestScope.settings(): AppController {
        val c = AppController(
            signInAvailable = signInAvailable,
            scope = this,
            dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(MemorySecrets(), 34, MemoryReminders()),
            screenTime = Phone(),
            tabsData = Data(),
            turnOnSync = runner::turnOn,
            turnOffSync = runner::turnOff,
            account = signIn,
            deleteEverything = { runner.deleteEverything() },
            unlinkedNotice = UnlinkedNotice { store },
            deleteLocal = {
                check(!localFails) { "database unreadable" }
                runner.deleteLocal()
            },
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.launches.collect { launched += it } }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.browserLaunch.collect { browser += it } }
        c.start()
        advanceUntilIdle()
        repeat(3) { c.skipStep(); advanceUntilIdle() }
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
        return c
    }

    private val AppController.settings get() = screen.value as Screen.Settings

    private fun history() {
        store.tx { Own.hour(store, LocalDevice.id(store), "com.a", now - 3_600_000, 600, now) }
    }

    private suspend fun TestScope.turnOn(c: AppController) {
        c.syncSwitch(true)
        c.syncConfirm()
        advanceUntilIdle()
    }

    // ---- signed in: the switch ----

    @Test fun confirmingReachesTheServerInOrderAndShowsSyncOn() = runTest {
        history()
        val c = settings()
        turnOn(c)

        val log = server.callLog.filter { it in setOf("register", "setSync:on", "push") }
        assertEquals(listOf("register", "setSync:on", "push"), log)
        val s = c.settings
        assertTrue(s.view!!.syncOn)
        assertFalse(s.syncAsk)
        assertNull(s.error)
        assertEquals(Everyday.PRIVACY, s.syncText)
        assertEquals(1, server.log.size)
    }

    @Test fun aFailedTurnOnLeavesSyncOffAndSaysSo() = runTest {
        history()
        server.beforePush = { throw ApiError(0, ApiError.NETWORK, "no answer") }
        val c = settings()
        turnOn(c)

        val s = c.settings
        assertFalse("the choice went back to off", Sync.syncChoice(db))
        assertFalse(s.view!!.syncOn)
        assertFalse("the switch doesn't look on", s.syncAsk)
        assertFalse(s.busy)
        assertEquals(AppController.SYNC_FAILED, s.error)
        assertEquals(Everyday.OFF, s.syncText)
    }

    /** PR #31 review 1: an unlinked sign-in at the first turn-on keeps the never-synced history and says sign in again. */
    @Test fun turningOnWithAnUnlinkedSignInKeepsThisPhonesHistoryAndSaysSignInAgain() = runTest {
        history()
        server.refuse = { if (it == "devices") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }
        val c = settings()
        turnOn(c)

        val s = c.settings
        assertTrue("kept", db.hours.isNotEmpty())
        assertFalse(Sync.syncChoice(db))
        assertEquals(AppController.SYNC_SIGN_IN_AGAIN, s.error)
        assertNull(s.view!!.syncNote)
        assertFalse("no erased banner", c.unlinked.value)
        assertFalse(s.busy)
    }

    /** Review 7: a notice an earlier build stored as its copy still shows above every screen, and OK removes it. */
    @Test fun anUnlinkedNoticeStoredAsCopyByAnEarlierBuildStillShowsUntilOk() = runTest {
        db.setKv(
            Sync.NOTICE,
            "This phone was unlinked from your account on another device, so its screen time and reminders were erased here and sync is off. Sign in again to turn sync back on.",
        )
        val c = settings()
        assertTrue(c.unlinked.value)
        assertEquals(EverydayRunner.UNLINKED, c.settings.view!!.syncNote)
        c.dismissUnlinked()
        advanceUntilIdle()
        assertNull(db.kv(Sync.NOTICE))
        assertFalse(c.unlinked.value)
    }

    @Test fun aServerThatNeverAnswersEndsInTheSameError() = runTest {
        history()
        server.hang = true
        val c = settings()
        turnOn(c) // advanceUntilIdle runs the virtual clock past the round's limit

        val s = c.settings
        assertFalse(Sync.syncChoice(db))
        assertFalse(s.busy)
        assertEquals(AppController.SYNC_FAILED, s.error)
        server.hang = false
        Sync.deleteEverything(db, api) // the lock was let go
    }

    @Test fun switchingOffStopsSyncAndTheServerSwitch() = runTest {
        history()
        val c = settings()
        turnOn(c)
        val id = db.kv(Sync.DEVICE)!!
        c.syncSwitch(false)
        advanceUntilIdle()

        assertFalse(Sync.syncChoice(db))
        assertFalse(server.dev(id).sync)
        assertFalse(c.settings.view!!.syncOn)
        assertEquals(Everyday.OFF, c.settings.syncText)
    }

    @Test fun aPhoneRemovedFromTheAccountIsToldInSettings() = runTest {
        history()
        val c = settings()
        turnOn(c)
        val old = db.kv(Sync.DEVICE)!!
        server.unlink(old) // removed from another device
        runner.round() // the job's next round finds it

        c.goTab(Tab.HOME)
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
        val v = c.settings.view!!
        assertFalse(v.syncOn)
        assertEquals(EverydayRunner.REMOVED, v.syncNote)
        assertTrue("registered again under a new id", db.kv(Sync.DEVICE) != old)

        turnOn(c) // on again: the notice goes
        assertNull(c.settings.view!!.syncNote)
        assertTrue(c.settings.view!!.syncOn)
    }

    // ---- Delete everything ----

    @Test fun deleteEverythingAsksThenDeletesOnTheServerAndHere() = runTest {
        history()
        val c = settings()
        turnOn(c)
        store.tx { Own.hour(store, db.kv(Sync.DEVICE)!!, "com.b", now - 3_600_000, 60, now) } // queued, not sent
        assertTrue(server.log.isNotEmpty())

        c.deleteConfirm() // never without its question shown first
        advanceUntilIdle()
        assertFalse(server.callLog.contains("deleteAll"))

        c.deleteAsk()
        assertTrue(c.settings.deleteAsk)
        c.deleteConfirm()
        advanceUntilIdle()

        assertEquals("the server got the DELETE", 1, server.callLog.count { it == "deleteAll" })
        assertTrue(server.log.isEmpty())
        assertTrue("local rows cleared", db.hours.isEmpty())
        assertTrue(
            "outbox cleared, but for this phone's zone going up again (device pass finding 2)",
            db.outboxRows.values.all { it.t == "settings" && it.body.toString().contains("timezone") },
        )
        val s = c.settings
        assertFalse(s.deleteAsk)
        assertFalse(s.busy)
        assertEquals(Everyday.DELETED, s.note)
        assertNull(s.error)
        assertTrue("sync stays as it was", s.view!!.syncOn)
    }

    @Test fun deleteEverythingWorksWithSyncOffToo() = runTest {
        history()
        val c = settings()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertEquals(1, server.callLog.count { it == "deleteAll" })
        assertTrue(db.hours.isEmpty())
        assertEquals(Everyday.DELETED, c.settings.note)
    }

    @Test fun keepItDeletesNothing() = runTest {
        history()
        val c = settings()
        c.deleteAsk()
        c.deleteCancel()
        assertFalse(c.settings.deleteAsk)
        c.deleteConfirm()
        advanceUntilIdle()
        assertFalse(server.callLog.contains("deleteAll"))
        assertTrue(db.hours.isNotEmpty())
    }

    @Test fun aFailedDeleteKeepsEverythingHereAndSaysSo() = runTest {
        history()
        server.refuse = { if (it == "deleteAll") ApiError(0, ApiError.NETWORK, "no answer") else null }
        val c = settings()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertTrue("nothing deleted here", db.hours.isNotEmpty())
        assertEquals(Everyday.DELETE_FAILED, c.settings.error)
        assertFalse(c.settings.busy)
    }

    /** Review 3: unlinked elsewhere, the delete erased this phone's data: Settings doesn't say "nothing was deleted". */
    @Test fun aDeleteAnsweredUnlinkedSaysSoNotNothingDeleted() = runTest {
        history()
        val c = settings()
        turnOn(c)
        server.refuse = { if (it == "deleteAll") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        val s = c.settings
        assertTrue(db.hours.isEmpty())
        assertNull("the notice says it all", s.error)
        assertEquals(EverydayRunner.UNLINKED, s.view!!.syncNote)
        assertFalse(s.busy)
    }

    @Test fun aDeleteWhenSignedOutSaysSignIn() = runTest {
        history()
        server.refuse = { if (it == "deleteAll") ApiError(401, "unauthorized", "You're signed out.") else null }
        val c = settings()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertTrue(db.hours.isNotEmpty())
        assertEquals(Everyday.DELETE_SIGNED_OUT, c.settings.error)
    }

    // ---- unlinked from another device: the one-time notice ----

    /** Erased by the job (app closed): told above every screen, once, until OK; not again in a new start. */
    @Test fun theUnlinkedNoticeShowsAboveEveryScreenUntilOk() = runTest {
        history()
        val c = settings()
        turnOn(c)
        assertFalse(c.unlinked.value)
        server.refuse = { if (it == "pull") ApiError(401, ApiError.DEVICE_UNLINKED, "unlinked") else null }
        runCatching { runner.round() } // the job's round

        c.goTab(Tab.HOME)
        advanceUntilIdle()
        assertTrue("told on Home, where the erased data is missed", c.unlinked.value)
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
        assertTrue(c.unlinked.value)
        assertEquals(EverydayRunner.UNLINKED, c.settings.view!!.syncNote)

        c.dismissUnlinked()
        advanceUntilIdle()
        assertFalse(c.unlinked.value)
        assertNull("seen: gone for good", Sync.notice(db))
        c.goTab(Tab.HOME)
        advanceUntilIdle()
        assertFalse(c.unlinked.value)
        assertFalse("a new start doesn't tell it again", settings().unlinked.value)
    }

    @Test fun aRemovedPhonesNoteIsNotTheUnlinkedBanner() = runTest {
        history()
        val c = settings()
        turnOn(c)
        server.unlink(db.kv(Sync.DEVICE)!!) // removed (404 on the push), not device_unlinked: no erase, no banner
        runner.round()
        c.goTab(Tab.HOME)
        advanceUntilIdle()
        assertFalse(c.unlinked.value)
        assertEquals(EverydayRunner.REMOVED, Sync.notice(db))
    }

    /**
     * PR #31 review 4 (replaces "signed out there is no delete"): signed out, the delete is still offered, for this
     * phone's copy only; it asks, deletes here, makes no call and says the server was not touched.
     */
    @Test fun signedOutTheDeleteStillWorksOnThisPhoneOnly() = runTest {
        account = AccountView(signedIn = false, holder = false)
        history()
        val c = settings()
        c.deleteAsk()
        assertTrue(c.settings.deleteAsk)
        val calls = server.calls
        c.deleteConfirm()
        advanceUntilIdle()

        assertTrue("deleted here", db.hours.isEmpty())
        assertEquals("nothing asked of the server", calls, server.calls)
        val s = c.settings
        assertEquals(Everyday.DELETED_LOCAL, s.note)
        assertNull(s.error)
        assertFalse(s.deleteAsk)
        assertFalse(s.busy)
        assertTrue("the copy says it is this phone only", Everyday.DELETE_LOCAL.contains("on this phone"))
    }

    /**
     * #40 item 13 (not reproduced; kept as a guard): onboarding's "Pick some reminders" was seen after the on-phone
     * delete. Where onboarding is lives in the app's secrets, not in the data the delete empties: with every reminder
     * gone, the app still opens on Home.
     */
    @Test fun afterTheOnPhoneDeleteTheAppStillOpensOnHome() = runTest {
        account = AccountView(signedIn = false, holder = false)
        history()
        val secrets = MemorySecrets()
        val ob = Onboarding(secrets, 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(setOf("starter-water"))
        val c = AppController(
            scope = this, dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = ob, screenTime = Phone(), tabsData = Data(), account = signIn,
            deleteLocal = { runner.deleteLocal() },
        )
        c.start()
        advanceUntilIdle()
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertEquals(Everyday.DELETED_LOCAL, c.settings.note)

        // the app opened again, every reminder gone
        val again = AppController(
            scope = this, dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(secrets, 34, MemoryReminders()), screenTime = Phone(), tabsData = Data(),
        )
        again.start()
        advanceUntilIdle()
        assertTrue("Home, not the starters: ${again.screen.value}", again.screen.value is Screen.Home)
    }

    @Test fun signedOutKeepItDeletesNothing() = runTest {
        account = AccountView(signedIn = false, holder = false)
        history()
        val c = settings()
        c.deleteAsk()
        c.deleteCancel()
        c.deleteConfirm()
        advanceUntilIdle()
        assertTrue(db.hours.isNotEmpty())
    }

    /** PR #31 review 4: a delete answered unlinked that erased nothing (never synced) says so instead of nothing. */
    @Test fun aDeleteAnsweredUnlinkedThatErasedNothingSaysSo() = runTest {
        history()
        server.refuse = { if (it == "deleteAll") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }
        val c = settings()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        val s = c.settings
        assertTrue("nothing erased: never synced", db.hours.isNotEmpty())
        assertEquals(Everyday.DELETE_UNLINKED, s.error)
        assertFalse(c.unlinked.value)
        assertFalse(s.busy)

        // still looks signed in (the main app's token not yet refused): the on-phone delete is what's offered now
        assertEquals(true, s.view!!.signedIn)
        assertTrue(s.localDelete)
        val calls = server.calls
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertTrue("deleted here", db.hours.isEmpty())
        assertEquals("no call", calls, server.calls)
        assertEquals(Everyday.DELETED_LOCAL, c.settings.note)
    }

    /** Review of the fixes, 5: an unlinked notice left from an earlier erase isn't taken as this delete's erase. */
    @Test fun aLeftoverUnlinkedNoticeDoesntHideADeleteThatErasedNothing() = runTest {
        db.setKv(Sync.NOTICE, Sync.NOTICE_UNLINKED) // erased earlier, not dismissed; no device since
        history()
        server.refuse = { if (it == "deleteAll") ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked") else null }
        val c = settings()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertTrue(db.hours.isNotEmpty())
        assertEquals(Everyday.DELETE_UNLINKED, c.settings.error)
    }

    /** Review of the fixes, 7: the on-phone delete makes no call, so its failure doesn't blame the connection. */
    @Test fun aFailedOnPhoneDeleteSaysSoWithoutBlamingTheConnection() = runTest {
        account = AccountView(signedIn = false, holder = false)
        history()
        localFails = true
        val c = settings()
        c.deleteAsk()
        c.deleteConfirm()
        advanceUntilIdle()
        assertTrue(db.hours.isNotEmpty())
        assertEquals(Everyday.DELETE_LOCAL_FAILED, c.settings.error)
        assertFalse(c.settings.busy)
    }

    /** The privacy copy promises the button: it names where it is, and the button is there under that name. */
    @Test fun thePrivacyCopyMatchesTheButton() {
        assertTrue(Everyday.PRIVACY.contains("You can delete all of it at any time in Settings, under Sync & data."))
        assertTrue(Everyday.DELETE.startsWith("Delete"))
    }

    // ---- not known: the main app holds the sign-in but didn't answer (fix/account-client-binding, PR #45 review) ----

    /**
     * Neither signed out (no own Sign in, no "signed out" copy) nor the switch: Open OneLifeStack (the main app) and the
     * on-phone delete (PR #45 re-review N1); read again when the app comes to the front or resumes.
     */
    @Test fun anUnansweringMainAppIsNeitherSignedInNorOut() = runTest {
        history()
        account = AccountView(signedIn = null, holder = true)
        val c = settings()
        val s = c.settings
        assertNull(s.view!!.signedIn)
        assertNotEquals(Everyday.SIGNED_OUT, s.syncText)
        assertTrue("the server's delete needs the main app: this phone's copy", s.deletesLocally)
        c.signIn()
        advanceUntilIdle()
        assertEquals("Open OneLifeStack opens the main app", listOf(AppController.Launch.MAIN_APP), launched)
        assertTrue("never this app's own browser sign-in", browser.isEmpty())
        c.syncSwitch(true)
        assertFalse("no switch either", c.settings.syncAsk)
        c.deleteAsk()
        assertTrue("the delete answers", c.settings.deleteAsk)
        c.deleteCancel()
        advanceUntilIdle()

        account = AccountView(signedIn = true, holder = true) // it answers again: read on resume too
        c.onResume()
        advanceUntilIdle()
        assertEquals(true, c.settings.view!!.signedIn)
        c.syncSwitch(true)
        assertTrue(c.settings.syncAsk)
    }

    /** PR #45 review: a re-read on resume (or start) never closes a delete ask the person has open. */
    @Test fun aResumeKeepsAnOpenDeleteAsk() = runTest {
        history()
        account = AccountView(signedIn = false, holder = false)
        val c = settings()
        c.deleteAsk()
        assertTrue(c.settings.deleteAsk)
        c.onResume()
        advanceUntilIdle()
        assertTrue("still open after resume", c.settings.deleteAsk)
        c.onStart()
        advanceUntilIdle()
        assertTrue("still open after start", c.settings.deleteAsk)
    }

    /**
     * PR #45 review: "Open OneLifeStack" with the main app gone is no dead button: Settings says so, keeps saying it
     * over a re-read, and once the main app is gone for good this app's own Sign in is offered.
     */
    @Test fun aMissingMainAppIsSaidAndKeptOverAResume() = runTest {
        account = AccountView(signedIn = null, holder = true)
        val c = settings()
        c.mainAppMissing()
        advanceUntilIdle()
        assertEquals(AppController.MAIN_APP_MISSING, c.settings.error)
        c.onResume()
        advanceUntilIdle()
        assertEquals("kept over the re-read", AppController.MAIN_APP_MISSING, c.settings.error)
        account = AccountView(signedIn = false, holder = false) // uninstalled for good: this app's own sign-in
        c.onResume()
        advanceUntilIdle()
        assertEquals(false, c.settings.view!!.signedIn)
        assertFalse(c.settings.view!!.holder)
    }

    // ---- signed out: Sign in first ----

    @Test fun signedOutSettingsOffersSignInNotTheSwitch() = runTest {
        account = AccountView(signedIn = false, holder = false)
        val c = settings()
        val v = c.settings.view!!
        assertEquals(false, v.signedIn)
        c.syncSwitch(true)
        assertFalse("no privacy copy, no switch, while signed out", c.settings.syncAsk)
    }

    @Test fun aBuildWithNoAccountsHostSaysSignInIsNotInTheBetaAndStartsNothing() = runTest {
        account = AccountView(signedIn = false, holder = false)
        signInAvailable = false
        val c = settings()
        c.signIn()
        advanceUntilIdle()
        assertEquals(AppController.SIGN_IN_NOT_IN_BUILD, c.settings.note)
        assertEquals(null, c.settings.error)
        assertFalse(c.settings.busy)
        assertEquals(0, signIn.started)
        assertTrue(browser.isEmpty() && launched.isEmpty())
    }

    @Test fun signedOutWithSyncChosenSaysNothingIsSent() = runTest {
        history()
        val c = settings()
        turnOn(c)
        account = AccountView(signedIn = false, holder = false) // the sign-in ended (e.g. removed elsewhere: 401)
        c.goTab(Tab.HOME)
        c.goTab(Tab.SETTINGS)
        advanceUntilIdle()
        assertEquals("not \"Sync is off\" while the choice is on", Everyday.SIGNED_OUT, c.settings.syncText)
    }

    @Test fun aSecondRedirectWhileOneIsHandledIsIgnored() = runTest {
        account = AccountView(signedIn = false, holder = false)
        var finished = 0
        val slow = object : AppController.Account by signIn {
            override suspend fun finishSignIn(redirect: String): Boolean {
                finished++
                kotlinx.coroutines.delay(1_000) // the code being traded
                return signIn.finishSignIn(redirect)
            }
        }
        val c = AppController(
            scope = this, dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = Onboarding(MemorySecrets(), 34, MemoryReminders()), screenTime = Phone(), tabsData = Data(),
            turnOnSync = runner::turnOn, turnOffSync = runner::turnOff, account = slow,
        )
        c.start()
        c.browserReturned("com.onelifestack.app:/oauth2redirect?code=c&state=s")
        c.browserReturned("com.onelifestack.app:/oauth2redirect?code=c&state=s")
        advanceUntilIdle()
        assertEquals("the code is good once: only the first is completed", 1, finished)
        assertEquals(AppController.SIGNED_IN, c.settings.note)
        assertNull(c.settings.error)
    }

    @Test fun aColdStartByTheRedirectEndsOnSettingsSignedIn() = runTest {
        account = AccountView(signedIn = false, holder = false)
        val secrets = MemorySecrets()
        val ob = Onboarding(secrets, 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(null) // onboarded earlier
        val c = AppController(
            scope = this, dispatcher = StandardTestDispatcher(testScheduler),
            onboarding = ob, screenTime = Phone(), tabsData = Data(),
            turnOnSync = runner::turnOn, turnOffSync = runner::turnOff, account = signIn,
        )
        // MainActivity.onCreate of a new process: the ViewModel's start(), then the redirect in the intent; the
        // exchange answers before the start's read
        c.browserReturned("com.onelifestack.app:/oauth2redirect?code=c&state=s")
        c.start()
        advanceUntilIdle()
        val s = c.screen.value
        assertTrue("Settings, not Home over it: $s", s is Screen.Settings)
        assertEquals(AppController.SIGNED_IN, (s as Screen.Settings).note)
        assertEquals(true, s.view!!.signedIn)
    }

    @Test fun withTheMainAppSignInOpensIt() = runTest {
        account = AccountView(signedIn = false, holder = true)
        val c = settings()
        c.signIn()
        advanceUntilIdle()
        assertEquals(listOf(AppController.Launch.MAIN_APP), launched)
        assertTrue(browser.isEmpty())
    }

    @Test fun withoutTheMainAppSignInOpensTheBrowserAndTheRedirectSignsIn() = runTest {
        account = AccountView(signedIn = false, holder = false)
        val c = settings()
        c.signIn()
        advanceUntilIdle()
        assertEquals(listOf<Any>("browser-intent"), browser)

        c.browserReturned("com.onelifestack.app:/oauth2redirect?code=c&state=s")
        advanceUntilIdle()
        val s = c.settings
        assertEquals(true, s.view!!.signedIn)
        assertEquals(AppController.SIGNED_IN, s.note)
    }

    @Test fun noBrowserSwitchesTheRedirectOffAgain() = runTest {
        account = AccountView(signedIn = false, holder = false)
        val c = settings()
        c.signIn()
        advanceUntilIdle()
        c.browserMissing()
        advanceUntilIdle()
        assertEquals(1, signIn.cancelled)
        assertEquals(AppController.NO_BROWSER, c.settings.error)
    }
}
