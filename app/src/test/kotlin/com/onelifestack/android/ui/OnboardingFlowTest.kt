package com.onelifestack.android.ui

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import com.onelifestack.core.contract.RecoveryCode
import com.onelifestack.android.onboarding.MemoryReminders
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.onboarding.Onboarding.Step
import com.onelifestack.android.browserSignIn
import com.onelifestack.android.sync.RoundResult
import com.onelifestack.android.sync.SyncRunner
import com.onelifestack.android.usage.AppToday
import com.onelifestack.android.usage.Today
import com.onelifestack.android.usage.Tracking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Plan 4 phase 3: onboarding after an account arrives (spec 5.7), and Home's screen time. */
class OnboardingFlowTest {
    private val server = FakeServerApi()
    private val secrets = MemorySecrets()
    private val browser = com.onelifestack.android.FakeBrowser(server, secrets)
    private val reminders = MemoryReminders()
    private val root = ByteArray(16) { (it * 7).toByte() }
    private val code = RecoveryCode.rootToCode(root)

    private class FakeScreenTime : AppController.ScreenTime {
        var access = false
        var reads = 0
        var today: Today? = null
        var fails = false

        /** While set, each refresh waits for the test to answer it (in any order). */
        var holding = false
        val held = mutableListOf<kotlinx.coroutines.CompletableDeferred<Today?>>()
        override fun hasAccess() = access
        override suspend fun refresh(): Today? {
            reads++
            if (holding) return kotlinx.coroutines.CompletableDeferred<Today?>().also { held += it }.await()
            if (fails) throw IllegalStateException("database closed")
            return today
        }

        var handed = false
        override fun handedOver() = handed

        /** The mark as the app watches it: flips while any screen is up. */
        val handedFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
        override fun handedOverChanges() = handedFlow

        var gap = false
        override fun syncGap() = gap

        var syncs = 0
        var onSync: () -> SyncRunner.Outcome = { SyncRunner.Outcome.Done(RoundResult()) }

        /** While set, the next round waits for it before answering (a late answer). */
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun sync(): SyncRunner.Outcome {
            syncs++
            gate?.let { g -> gate = null; val answer = onSync; g.await(); return answer() }
            return onSync()
        }
    }

    /**
     * Phase 4 review (high 2): signing in with the recovery code joins an account that already exists, so it is
     * onboarded like a QR join: no starters (they would overwrite the account's own reminders by sync), no sync step.
     */
    @Test fun aCodeSignInSkipsTheStartersAndTheSyncStep() = runTest {
        val acc = server.addAccount("a@b.c")
        acc.check = com.onelifestack.android.account.AccountCheck.seal(root)
        server.devices += FakeServerApi.Device("web-1", acc.user.id, "", "", "web-session") // the account's browser
        val c = controller()
        c.browserSignIn()
        runCurrent()
        c.enterCode(c.screen.value as Screen.EnterRecovery, code)
        runCurrent()
        assertEquals(Step.NAME, c.onboard.step)
        c.onboardName("Phone")
        runCurrent()
        val seen = mutableListOf<Step>()
        while (c.screen.value is Screen.Onboard) {
            seen += c.onboard.step
            c.skipStep()
            runCurrent()
        }
        assertEquals(listOf(Step.USAGE, Step.NOTIFICATIONS), seen)
        assertTrue(c.screen.value is Screen.Home)
        assertTrue(reminders.all().isEmpty())
    }

    /** Plan 4 phase 4: every Home read is followed by a sync round; one that finds this phone unlinked ends on Welcome. */
    @Test fun aSyncThatFindsThisPhoneUnlinkedWipesAndGoesBackToWelcome() = runTest {
        st.access = true
        var gone = 0
        val c = controller(onAccountGone = { gone++ })
        onHomeAfterSkipping(c)
        assertTrue(st.syncs > 0)
        st.onSync = {
            secrets.clear() // the runner's wipe: Keystore entries and the database
            SyncRunner.Outcome.Unlinked
        }
        c.onStart()
        runCurrent()
        assertEquals(Screen.Welcome("This phone was removed from your account. Sign in again to add it back."), c.screen.value)
        assertTrue(gone > 0)
        assertNull(secrets.get(Secrets.ROOT))
    }

    /** The 15-minute job wiped (unlinked) while Home was up: the next round finds no account and goes to Welcome. */
    @Test fun aWipeByTheJobIsNoticedOnTheNextOpen() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        secrets.clear()
        st.onSync = { SyncRunner.Outcome.NotReady }
        c.onStart()
        runCurrent()
        assertTrue(c.screen.value is Screen.Welcome)
    }

    /**
     * Unlinked from another device, as the server really does it (API.md: DELETE /api/devices/{id} ends its session,
     * the token gets 401): the next sync is signed out, signing in again finds the device gone, and everything on the
     * phone is wiped, back to Welcome.
     */
    @Test fun anUnlinkedPhoneIsWipedWhenThePersonSignsInAgain() = runTest {
        st.access = true
        var gone = 0
        val c = controller(onAccountGone = { gone++ })
        onHomeAfterSkipping(c)
        val id = secrets.getString(Secrets.DEVICE_ID)!!
        server.devices.removeAll { it.id == id } // unlinked from the browser
        server.sessions.remove(secrets.getString(Secrets.TOKEN))
        st.onSync = { SyncRunner.Outcome.SignedOut }
        c.onStart()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).again)
        assertNotNull(secrets.get(Secrets.ROOT)) // a 401 alone wipes nothing
        c.browserSignIn()
        runCurrent()
        assertEquals(Screen.Welcome("This phone was removed from your account. Sign in again to add it back."), c.screen.value)
        assertTrue(gone > 0)
        assertTrue(secrets.values.isEmpty())
    }

    /**
     * PR #43 review, Important 1: a running app whose sync is answered signed out because this phone was unlinked
     * (the token holder kept `Secrets.UNLINKED`) says so on "Sign in again", and keeps saying it through a cancelled
     * sign-in and a sign-in with another account.
     */
    @Test fun signedOutByAnUnlinkTheSignInScreenKeepsSayingWhy() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        st.onSync = {
            secrets.remove(Secrets.TOKEN)
            secrets.putAll(mapOf(Secrets.UNLINKED to byteArrayOf(1)))
            SyncRunner.Outcome.SignedOut
        }
        c.onStart()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).again)
        assertTrue("says the phone was removed", (c.screen.value as Screen.SignIn).unlinked)

        browser.answer = com.onelifestack.android.FakeBrowser.declined
        c.browserSignIn()
        runCurrent()
        val cancelled = c.screen.value as Screen.SignIn
        assertEquals(AppController.SIGN_IN_CANCELLED, cancelled.error)
        assertTrue("still unlinked after a cancel", cancelled.unlinked)

        browser.answer = null
        browser.email = "someone@else.org"
        c.browserSignIn()
        runCurrent()
        val other = c.screen.value as Screen.SignIn
        assertEquals("That's a different account from the one on this phone.", other.error)
        assertTrue("still unlinked after another account", other.unlinked)
    }

    /**
     * PR #43 re-review, Important: the reason must outlive a sign-in with another account (whose discard clears the
     * holder's `Secrets.UNLINKED`) and the app's restart, or "Sign in again" stops warning before the wipe.
     */
    @Test fun theRemovedReasonOutlivesAnotherAccountAndARestart() = runTest {
        st.access = true
        val process1 = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val c = controller(scope = process1)
        onHomeAfterSkipping(c)
        st.onSync = {
            secrets.remove(Secrets.TOKEN)
            secrets.putAll(mapOf(Secrets.UNLINKED to byteArrayOf(1)))
            SyncRunner.Outcome.SignedOut
        }
        c.onStart()
        runCurrent()
        browser.email = "someone@else.org"
        c.browserSignIn()
        runCurrent()
        assertNull("the other account's discard cleared the holder's reason", secrets.get(Secrets.UNLINKED))
        assertTrue((c.screen.value as Screen.SignIn).unlinked)
        process1.coroutineContext[kotlinx.coroutines.Job]!!.cancel()

        val c2 = controller() // the app opened again
        val s = c2.screen.value as Screen.SignIn
        assertTrue(s.again)
        assertTrue("still says the phone was removed", s.unlinked)
    }

    /** PR #43 re-review: a late plain 401 after the other account's discard keeps the reason. */
    @Test fun aLatePlain401KeepsTheRemovedReason() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        val late = kotlinx.coroutines.CompletableDeferred<Unit>()
        st.gate = late
        st.onSync = { SyncRunner.Outcome.SignedOut } // the late round: a plain 401
        c.onStart()
        runCurrent()
        st.onSync = {
            secrets.remove(Secrets.TOKEN)
            secrets.putAll(mapOf(Secrets.UNLINKED to byteArrayOf(1)))
            SyncRunner.Outcome.SignedOut
        }
        c.onStart()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).unlinked)
        browser.email = "someone@else.org"
        c.browserSignIn()
        runCurrent()
        late.complete(Unit)
        runCurrent()
        assertTrue("still says the phone was removed", (c.screen.value as Screen.SignIn).unlinked)
    }

    /** Signing in again to the same account (the phone still listed) ends the warning for good. */
    @Test fun signingBackInClearsTheRemovedReason() = runTest {
        st.access = true
        val process1 = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val c = controller(scope = process1)
        onHomeAfterSkipping(c)
        st.onSync = {
            secrets.remove(Secrets.TOKEN)
            secrets.putAll(mapOf(Secrets.UNLINKED to byteArrayOf(1)))
            SyncRunner.Outcome.SignedOut
        }
        c.onStart()
        runCurrent()
        st.onSync = { SyncRunner.Outcome.Done(RoundResult()) }
        c.browserSignIn() // the same account; the server still lists this phone here
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        process1.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        secrets.remove(Secrets.TOKEN) // a later plain sign-out
        val c2 = controller()
        assertTrue(!(c2.screen.value as Screen.SignIn).unlinked)
    }

    /**
     * PR #43 re-review 3, Important 1: the wipe that follows signing in again on a removed phone ends the warning in
     * the running app too; a fresh account then signed out plainly is not told it was removed.
     */
    @Test fun aFreshAccountAfterTheWipeIsNotToldItWasRemoved() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        val id = secrets.getString(Secrets.DEVICE_ID)!!
        server.devices.removeAll { it.id == id } // removed from the account in the browser
        server.sessions.remove(secrets.getString(Secrets.TOKEN))
        st.onSync = {
            secrets.remove(Secrets.TOKEN)
            secrets.putAll(mapOf(Secrets.UNLINKED to byteArrayOf(1)))
            SyncRunner.Outcome.SignedOut
        }
        c.onStart()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).unlinked)
        st.onSync = { SyncRunner.Outcome.Done(RoundResult()) }
        c.browserSignIn() // finds the device gone: everything here is wiped, back to Welcome
        runCurrent()
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Welcome)

        browser.email = "fresh@example.com"
        onHomeAfterSkipping(c) // a new account, same process
        assertTrue("was ${c.screen.value}", c.screen.value is Screen.Home)
        st.onSync = { SyncRunner.Outcome.SignedOut } // a plain 401 later
        c.onStart()
        runCurrent()
        assertTrue("a fresh account is not told it was removed", !(c.screen.value as Screen.SignIn).unlinked)
    }

    @Test fun aPlainSignedOutSyncDoesNotSayUnlinked() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        st.onSync = { SyncRunner.Outcome.SignedOut }
        c.onStart()
        runCurrent()
        assertTrue(!(c.screen.value as Screen.SignIn).unlinked)
    }

    @Test fun aSyncSignedOutAsksForThePasswordAndKeepsTheRoot() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        st.onSync = { SyncRunner.Outcome.SignedOut }
        c.onStart()
        runCurrent()
        assertTrue((c.screen.value as Screen.SignIn).again)
        assertNotNull(secrets.get(Secrets.ROOT))
    }

    /**
     * p2b Task 4: once My Digital Well Being has imported, Home points there, reads no screen time, the bar has no
     * Screen time or Reminders tab, and a stale tap on either lands on Home. The account's sync still runs.
     */
    @Test fun afterTheHandoverHomePointsToWellbeingAndTheTwoTabsAreGone() = runTest {
        st.access = true
        st.today = Today(LocalDate.parse("2026-12-01"), listOf(AppToday("com.a", "A", "Other", 900)), 900, 2, 0, Tracking.OK, 2)
        val c = controller()
        onHomeAfterSkipping(c)
        assertTrue((c.screen.value as Screen.Home).today != null)
        assertEquals(Tab.entries, Tab.shown(c.handedOver))
        st.handed = true
        val reads = st.reads
        val syncs = st.syncs
        c.onStart()
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertTrue(home.handedOver)
        assertNull("no screen time on Home", home.today)
        assertNull(home.summary)
        assertEquals("no usage read", reads, st.reads)
        assertTrue("the account still syncs", st.syncs > syncs)
        assertEquals(listOf(Tab.HOME, Tab.DEVICES, Tab.SETTINGS), Tab.shown(c.handedOver))
        c.goTab(Tab.TIME)
        assertTrue((c.screen.value as Screen.Home).handedOver)
        c.goTab(Tab.REMINDERS)
        assertTrue((c.screen.value as Screen.Home).handedOver)
    }

    /**
     * Review #2: handed over while this app synced, with My Digital Well Being's sync declined: the "moved" block says
     * this phone's screen time no longer reaches the account; once sync is on there, it no longer says so.
     */
    @Test fun theMovedBlockSaysPlainlyWhenScreenTimeNoLongerReachesTheAccount() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        st.handed = true
        st.gap = true
        c.onStart()
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertTrue(home.handedOver && home.syncGap)
        st.gap = false // turned on in My Digital Well Being
        c.onStart()
        runCurrent()
        assertTrue(!(c.screen.value as Screen.Home).syncGap)
    }

    /** Review of the fixes, finding 6: the handover lands while Home is up: the gap is said at once, not on the next read. */
    @Test fun aHandoverWatchedWhileHomeIsUpSaysTheGapAtOnce() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        st.handed = true
        st.gap = true
        st.handedFlow.value = true
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertTrue(home.handedOver)
        assertTrue("the gap is read with the flip", home.syncGap)
    }

    /** The tabs' reads and writes, in memory: enough for Reminders and its editor. */
    private class Data : TabsData {
        val saved = ArrayList<com.onelifestack.android.onboarding.Reminder>()
        override fun now() = 1_764_583_200_000L
        override fun phoneZone() = "UTC"
        override fun selfId() = "me"
        override fun usage(from: Long, to: Long) = UsageRows()
        override fun snapshot() = com.onelifestack.android.reminders.ReminderRunner.Snapshot(saved.toList(), emptyList(), com.onelifestack.android.sync.AccountSettings())
        override fun upcoming() = emptyMap<String, Long>()
        override fun saveReminder(before: com.onelifestack.android.onboarding.Reminder?, after: com.onelifestack.android.onboarding.Reminder): Boolean {
            saved += after
            return true
        }
        override fun deleteReminder(id: String) { saved.removeAll { it.id == id } }
        override fun saveSettings(patch: Map<String, com.onelifestack.core.contract.JsonValue>) = Unit
        override fun syncOn() = true
        override fun setSyncOn(on: Boolean) = Unit
        override fun appLock() = false
        override fun setAppLock(on: Boolean) = Unit
        override fun deviceName(): String? = "Phone"
        override fun setDeviceName(name: String) = Unit
        override fun newId() = "new-1"
        override val version = "0.1.0"
        override fun allEvents() = emptyList<com.onelifestack.core.sync.EventRec>()
    }

    /**
     * Review #4: the handover happens while Reminders (or Screen time) is open, not only on a Home read. The screen
     * leaves for Home at once, the two tabs go, Back never returns to them, and a save from an editor opened before
     * is refused: those reminders no longer run here.
     */
    @Test fun aHandoverWhileRemindersIsOpenLeavesForHomeAndRefusesTheSave() = runTest {
        st.access = true
        val data = Data()
        val c = controller(tabsData = data)
        onHomeAfterSkipping(c)
        c.goTab(Tab.REMINDERS)
        runCurrent()
        assertTrue(c.screen.value is Screen.Reminders)
        c.tabs!!.edit(null)
        runCurrent()
        val editor = c.screen.value as Screen.EditReminder
        c.goTab(Tab.REMINDERS)
        runCurrent()
        assertTrue(c.screen.value is Screen.Reminders)

        st.handed = true
        st.handedFlow.value = true // My Digital Well Being imported, through the provider
        runCurrent()
        assertTrue("left for Home at once", (c.screen.value as Screen.Home).handedOver)
        assertTrue(c.handedOverState.value)
        assertEquals(listOf(Tab.HOME, Tab.DEVICES, Tab.SETTINGS), Tab.shown(c.handedOverState.value))

        c.back()
        runCurrent()
        assertTrue("Back doesn't bring Reminders back", c.screen.value !is Screen.Reminders && c.screen.value !is Screen.EditReminder)

        c.tabs!!.saveReminder(editor, ReminderForm(title = "Stretch", screen = true))
        runCurrent()
        assertTrue("nothing saved: these reminders no longer run here", data.saved.isEmpty())
        assertTrue((c.screen.value as Screen.Home).handedOver)
    }

    /** Review #4: a Screen time read started before the handover never lands on its screen after it. */
    @Test fun aScreenTimeReadStartedBeforeTheHandoverLandsOnHome() = runTest {
        st.access = true
        val c = controller(tabsData = Data())
        onHomeAfterSkipping(c)
        c.goTab(Tab.TIME) // shows Screen time, its read queued
        assertTrue(c.screen.value is Screen.Time)
        st.handed = true
        st.handedFlow.value = true
        runCurrent()
        assertTrue((c.screen.value as Screen.Home).handedOver)
        c.tabs!!.goTime() // a stale tap or a read that answers late
        runCurrent()
        assertTrue((c.screen.value as Screen.Home).handedOver)
    }

    /** Review follow-up 5 (PR #13): an older read that answers last never replaces a newer one on Home. */
    @Test fun aStaleReadNeverReplacesANewerOne() = runTest {
        st.access = true
        val c = controller()
        onHomeAfterSkipping(c)
        st.holding = true
        c.onStart() // the app comes to the front: a read
        runCurrent()
        c.goDevices()
        c.back() // back to Home: another read, while the first is still out
        runCurrent()
        assertEquals(2, st.held.size)
        val newer = Today(LocalDate.parse("2026-12-01"), listOf(AppToday("com.a", "A", "Other", 900)), 900, 2, 0, Tracking.OK, 2)
        val older = Today(LocalDate.parse("2026-12-01"), listOf(AppToday("com.a", "A", "Other", 600)), 600, 1, 0, Tracking.OK, 1)
        st.held[1].complete(newer)
        runCurrent()
        st.held[0].complete(older) // the first read answers last
        runCurrent()
        assertEquals(newer, (c.screen.value as Screen.Home).today)
    }

    /**
     * #16 review minor 5: the database (KeyedOpener.get under LocalDb.get, reached through the reminder store and the
     * screen-time read and sync) is never touched on the main thread. Every controller call below is made "on the main
     * thread" (the caller's); with the test dispatcher, work it hands to `io` runs only on runCurrent(), so any store or
     * screen-time call made while a controller call is still on the stack ran inline on the caller's thread.
     */
    @Test fun noDatabaseCallRunsOnTheCallersThread() = runTest {
        var onCaller = false
        val inline = mutableListOf<String>()
        fun seen(what: String) { if (onCaller) inline += what }
        val store = object : com.onelifestack.android.onboarding.ReminderStore {
            override fun put(reminders: List<com.onelifestack.android.onboarding.Reminder>) { seen("reminders.put"); this@OnboardingFlowTest.reminders.put(reminders) }
            override fun all(): List<com.onelifestack.android.onboarding.Reminder> { seen("reminders.all"); return this@OnboardingFlowTest.reminders.all() }
        }
        val watched = object : AppController.ScreenTime {
            override fun hasAccess() = st.hasAccess()
            override suspend fun refresh(): Today? { seen("refresh"); return st.refresh() }
            override suspend fun sync(): SyncRunner.Outcome { seen("sync"); return st.sync() }
        }
        fun main(block: () -> Unit) { onCaller = true; try { block() } finally { onCaller = false }; runCurrent() }
        st.access = true
        val c = AppController(
            server, secrets, "Pixel 8", { testScheduler.currentTime }, backgroundScope, StandardTestDispatcher(testScheduler),
            flows = AccountFlows(server, secrets, "Pixel 8", { 0 }, { root.copyOf() }),
            onboarding = Onboarding(secrets, 34, store), screenTime = watched, browser = browser,
        )
        main { c.retryStart() }
        main { c.browserSignIn() }
        main { c.recoveryKept(c.screen.value as Screen.ShowRecovery) }
        main { c.confirmTyped(c.screen.value as Screen.ConfirmRecovery, code.takeLast(4)) }
        main { c.onboardName("Phone") }
        main { c.back() } // Back reads what was entered (name; for the starters, the database) off the main thread
        main { c.onboardName("Phone") }
        main { c.usageCheck() }
        main { c.notificationsAnswered() }
        main { c.startersChosen(setOf("starter-water")) }
        main { c.back() }
        assertEquals(setOf("starter-water"), (c.screen.value as Screen.Onboard).picked)
        main { c.startersChosen(setOf("starter-water")) }
        main { c.syncChosen(on = true) }
        assertTrue(c.screen.value is Screen.Home)
        main { c.onStart() }
        main { c.goDevices() }
        main { c.back() }
        assertEquals(setOf("starter-water"), reminders.all().filter { it.on }.map { it.id }.toSet())
        assertTrue(st.reads > 0 && st.syncs > 0)
        assertEquals(emptyList<String>(), inline)
    }

    // ---- Back on every onboarding step (owner, 2026-12-01) ----

    /**
     * Back on every step after the first, entries kept, and never a second root: the account's root is made once
     * (newRoot called once) however often the person goes back, the code shown again is the same one, and the
     * account is claimed (check written, device registered) once.
     */
    @Test fun backOnEveryStepKeepsEntriesAndNeverMakesASecondRoot() = runTest {
        var roots = 0
        val c = AppController(
            server, secrets, "Pixel 8", { testScheduler.currentTime }, backgroundScope, StandardTestDispatcher(testScheduler),
            flows = AccountFlows(server, secrets, "Pixel 8", { 0 }, { roots++; root.copyOf() }),
            onboarding = Onboarding(secrets, 34, reminders), screenTime = st, browser = browser,
        ).also { it.retryStart(); runCurrent() }
        c.browserSignIn()
        runCurrent()
        val shown = c.screen.value as Screen.ShowRecovery
        assertEquals(code, shown.code)
        // the code step is the first: Back leaves the app rather than make a second account
        assertEquals(Nav.Back.Exit, Nav.back(shown, "a@b.c"))
        c.recoveryKept(shown)
        val confirm = c.screen.value as Screen.ConfirmRecovery
        c.back() // confirm → the same code
        assertEquals(code, (c.screen.value as Screen.ShowRecovery).code)
        c.recoveryKept(c.screen.value as Screen.ShowRecovery)
        c.confirmTyped(c.screen.value as Screen.ConfirmRecovery, code.takeLast(4))
        runCurrent()
        assertEquals(Step.NAME, c.onboard.step)
        assertTrue("the name step of a new account has Back (to its code)", c.onboard.canGoBack)

        c.onboardName("Om's phone")
        runCurrent()
        assertEquals(Step.USAGE, c.onboard.step)
        c.back()
        runCurrent()
        assertEquals(Step.NAME, c.onboard.step)
        assertEquals("Om's phone", c.onboard.name) // kept
        c.back() // the name step → the same code again, already confirmed
        runCurrent()
        val again = c.screen.value as Screen.ShowRecovery
        assertEquals(code, again.code)
        assertTrue(again.confirmed)
        c.recoveryKept(again) // Continue: straight back to the name, no second confirm or claim
        assertEquals(Step.NAME, c.onboard.step)
        assertEquals("Om's phone", c.onboard.name)

        c.onboardName("Om's phone")
        runCurrent()
        c.skipStep() // usage
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c.onboard.step)
        c.back()
        runCurrent()
        assertEquals(Step.USAGE, c.onboard.step)
        c.skipStep()
        runCurrent()
        c.notificationsAnswered()
        runCurrent()
        assertEquals(Step.STARTERS, c.onboard.step)
        assertNull("nothing picked yet: the defaults", c.onboard.picked)
        c.startersChosen(setOf("starter-walk"))
        runCurrent()
        assertEquals(Step.SYNC, c.onboard.step)
        c.back()
        runCurrent()
        assertEquals(Step.STARTERS, c.onboard.step)
        assertEquals(setOf("starter-walk"), c.onboard.picked) // kept
        c.back()
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c.onboard.step)
        c.notificationsAnswered()
        runCurrent()
        assertEquals(setOf("starter-walk"), c.onboard.picked) // still kept going forward again
        c.startersChosen(setOf("starter-walk", "starter-eyes"))
        runCurrent()
        c.syncChosen(on = true)
        runCurrent()
        assertTrue(c.screen.value is Screen.Home)

        assertEquals("newRoot called once", 1, roots)
        assertEquals("claimed once", 1, server.putChecks)
        assertEquals(1, server.devices.size)
        assertEquals(setOf("starter-walk", "starter-eyes"), reminders.all().filter { it.on }.map { it.id }.toSet())
        assertEquals("Om's phone", server.names[secrets.getString(Secrets.DEVICE_ID)])
    }

    /** Back is stored: a process that dies after going back resumes on the step it went back to. */
    @Test fun aStepGoneBackToIsWhereARestartResumes() = runTest {
        val c = controller()
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        c.skipStep()
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c.onboard.step)
        c.back()
        runCurrent()
        assertEquals(Step.USAGE, Onboarding(secrets, 34, reminders).step())
        assertEquals(Step.USAGE, controller().onboard.step)
    }

    /**
     * Back onto Usage Access with access already on: the step is shown (with a note), not skipped forward again, and
     * "I turned it on" goes on.
     */
    @Test fun backOntoUsageWithAccessOnStaysThereAndSaysSo() = runTest {
        st.access = true
        val c = controller()
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        c.usageCheck()
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c.onboard.step)
        c.back()
        runCurrent()
        assertEquals(Step.USAGE, c.onboard.step)
        assertEquals("Usage Access is already on for OneLifeStack. Tap \"I turned it on\" to go on.", c.onboard.note)
        c.usageCheck()
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c.onboard.step)
    }

    /** A code sign-in joins an existing account: its name step is the first (no Back); the steps after it have Back. */
    @Test fun aJoinsNameStepIsTheFirstAndTheNextGoesBackToIt() = runTest {
        val acc = server.addAccount("a@b.c")
        acc.check = com.onelifestack.android.account.AccountCheck.seal(root)
        server.devices += FakeServerApi.Device("web-1", acc.user.id, "", "", "web-session")
        val c = controller()
        c.browserSignIn()
        runCurrent()
        c.enterCode(c.screen.value as Screen.EnterRecovery, code)
        runCurrent()
        assertEquals(Step.NAME, c.onboard.step)
        assertTrue(!c.onboard.canGoBack)
        assertEquals(Nav.Back.Exit, Nav.back(c.onboard, "a@b.c"))
        c.onboardName("Tablet")
        runCurrent()
        assertTrue(c.onboard.canGoBack)
        c.back()
        runCurrent()
        assertEquals(Step.NAME, c.onboard.step)
        assertEquals("Tablet", c.onboard.name)
    }

    private fun TestScope.onHomeAfterSkipping(c: AppController) {
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        repeat(4) { c.skipStep(); runCurrent() }
    }

    /** Review M3: with Usage Access off, Home presents no "0 min" and no "0 pickups" as if they were real. */
    @Test fun withUsageAccessOffHomeShowsNoZeroTotal() = runTest {
        st.today = Today(LocalDate.parse("2026-12-01"), emptyList(), 0, 0, 0, Tracking.NO_ACCESS, null)
        val c = controller()
        onHomeAfterSkipping(c)
        val home = c.screen.value as Screen.Home
        assertTrue(home.usageOff)
        assertNull(home.today)
        // time counted before access went off is still shown, but no pickups count (unknown since)
        st.today = Today(LocalDate.parse("2026-12-01"), listOf(AppToday("com.a", "A", "Other", 600)), 600, 4, 0, Tracking.NO_ACCESS, 1)
        c.onStart()
        runCurrent()
        val later = (c.screen.value as Screen.Home).today!!
        assertEquals(600L, later.totalSeconds)
        assertNull(later.pickups)
    }

    /** Re-review 1: access on, but nothing read yet (no device id): "not counted yet", never "0 min · 0 pickups". */
    @Test fun beforeTheFirstReadHomeShowsNoZeroTotal() = runTest {
        st.access = true
        st.today = Today(LocalDate.parse("2026-12-01"), emptyList(), 0, 0, 0, Tracking.OK, usageUntil = null)
        val c = controller()
        onHomeAfterSkipping(c)
        val home = c.screen.value as Screen.Home
        assertNull(home.today)
        assertTrue(home.notCountedYet)
    }

    /** Re-review 3: a read that fails after an earlier good one still says so (the old numbers stay, flagged). */
    @Test fun aFailedReadAfterAGoodOneIsShownToo() = runTest {
        st.access = true
        st.today = Today(LocalDate.parse("2026-12-01"), listOf(AppToday("com.a", "A", "Other", 600)), 600, 1, 0, Tracking.OK, 1)
        val c = controller()
        onHomeAfterSkipping(c)
        assertTrue(!(c.screen.value as Screen.Home).readFailed)
        st.fails = true
        c.onStart()
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertTrue(home.readFailed)
        assertEquals(600L, home.today!!.totalSeconds)
    }

    /** Review L12: a failed read says so instead of a spinner that never stops. */
    @Test fun aFailedReadSaysSo() = runTest {
        st.access = true
        st.fails = true
        val c = controller()
        onHomeAfterSkipping(c)
        assertTrue((c.screen.value as Screen.Home).readFailed)
    }

    private val st = FakeScreenTime()

    /** Issue #20: skipping every step still leaves the reminders on this phone's zone (they fired on UTC hours). */
    @Test fun skippingEveryStepLeavesRemindersOnThePhonesZone() = runTest {
        val c = controller(zone = { "Asia/Kolkata" })
        onHomeAfterSkipping(c)
        assertTrue(c.screen.value is Screen.Home)
        assertTrue(reminders.rows.isEmpty()) // no starters
        assertEquals("Asia/Kolkata", reminders.zone)
    }

    /** Issue #20: a phone onboarded before the fix (starters skipped, no zone) gets the phone's zone at the next start. */
    @Test fun anExistingInstallGetsThePhonesZoneAtTheNextStart() = runTest {
        val process1 = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        onHomeAfterSkipping(controller(scope = process1)) // the old build: no zone known
        assertNull(reminders.zone)
        process1.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        val c2 = controller(zone = { "Asia/Kolkata" })
        assertTrue(c2.screen.value is Screen.Home)
        assertEquals("Asia/Kolkata", reminders.zone)
    }

    /** Issue #20: the start's zone guess failing still opens Home, and the failure is logged with its cause. */
    @Test fun aFailedZoneWriteAtStartStillOpensHomeAndIsLogged() = runTest {
        val process1 = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        onHomeAfterSkipping(controller(scope = process1))
        process1.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        val broken = object : com.onelifestack.android.onboarding.ReminderStore by reminders {
            override fun zoneIfUnset(zone: String) = throw IllegalStateException("database closed")
        }
        val logged = ArrayList<Pair<String, Throwable?>>()
        val c2 = controller(zone = { "Asia/Kolkata" }, store = broken, log = { m, e -> logged += m to e })
        assertTrue(c2.screen.value is Screen.Home)
        val (_, cause) = logged.single { it.first == "zone not set" }
        assertEquals("database closed", cause?.message)
    }

    private fun TestScope.controller(
        sdk: Int = 34,
        scope: CoroutineScope = backgroundScope,
        onAccountGone: () -> Unit = {},
        tabsData: TabsData? = null,
        zone: () -> String? = { null },
        store: com.onelifestack.android.onboarding.ReminderStore = reminders,
        log: (String, Throwable?) -> Unit = { _, _ -> },
    ) = AppController(
        tabsData = tabsData,
        api = server,
        secrets = secrets,
        name = "Pixel 8",
        elapsedMs = { testScheduler.currentTime },
        scope = scope,
        dispatcher = StandardTestDispatcher(testScheduler),
        flows = AccountFlows(server, secrets, "Pixel 8", { 0 }, { root.copyOf() }),
        onboarding = Onboarding(secrets, sdk, store, zone),
        screenTime = st,
        onAccountGone = onAccountGone,
        browser = browser,
        log = log,
    ).also { it.retryStart(); runCurrent() }

    private fun TestScope.createdAccount(c: AppController) {
        c.browserSignIn() // a new account, made on the sign-in page
        runCurrent()
        c.recoveryKept(c.screen.value as Screen.ShowRecovery)
        c.confirmTyped(c.screen.value as Screen.ConfirmRecovery, code.takeLast(4))
        runCurrent()
    }

    private val AppController.onboard get() = screen.value as Screen.Onboard

    @Test fun aNewAccountIsOnboardedStepByStepThenLandsOnHomeWithTodaysMinutes() = runTest {
        val c = controller()
        createdAccount(c)
        // a new account's name step has Back, to its recovery code (owner, 2026-12-01)
        assertEquals(Screen.Onboard(Step.NAME, name = "Pixel 8", canGoBack = true), c.screen.value)

        c.onboardName("Om's phone")
        runCurrent()
        assertEquals(Step.USAGE, c.onboard.step)
        assertEquals("Om's phone", server.names[secrets.getString(Secrets.DEVICE_ID)]) // PATCH /api/devices/{id}

        c.usageCheck() // back from settings without turning it on
        runCurrent()
        assertEquals(Step.USAGE, c.onboard.step)
        assertNotNull(c.onboard.note)
        st.access = true
        c.onStart() // back from settings, turned on: noticed on return
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c.onboard.step)

        c.notificationsAnswered()
        runCurrent()
        assertEquals(Step.STARTERS, c.onboard.step)
        c.startersChosen(setOf("starter-water", "starter-break"))
        runCurrent()
        assertEquals(setOf("starter-water", "starter-break"), reminders.all().filter { it.on }.map { it.id }.toSet())

        st.today = Today(LocalDate.parse("2026-12-01"), listOf(AppToday("com.a", "App A", "Other", 600)), 600, 3, 600_000, Tracking.OK, 1)
        c.syncChosen(on = true)
        runCurrent()
        val home = c.screen.value as Screen.Home
        assertEquals(600L, home.today!!.totalSeconds)
        assertEquals(false, home.usageOff)
    }

    @Test fun everyStepButTheNameCanBeSkipped() = runTest {
        val c = controller()
        createdAccount(c)
        c.skipStep() // the name can't be skipped
        runCurrent()
        assertEquals(Step.NAME, c.onboard.step)
        c.onboardName("")
        assertNotNull(c.onboard.note)
        c.onboardName("Phone")
        runCurrent()
        repeat(4) { c.skipStep(); runCurrent() }
        val home = c.screen.value as Screen.Home
        assertTrue("Usage Access never turned on: Home says so", home.usageOff)
        assertTrue(reminders.rows.isEmpty())
        assertNull(Onboarding(secrets, 34, reminders).syncOn())
    }

    @Test fun onboardingResumesAfterTheProcessDies() = runTest {
        val process1 = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val c = controller(scope = process1)
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        assertEquals(Step.USAGE, c.onboard.step)
        process1.coroutineContext[kotlinx.coroutines.Job]!!.cancel() // killed while in system settings
        val c2 = controller()
        assertEquals(Step.USAGE, c2.onboard.step) // where it stopped, not Home and not the name again
        st.access = true
        c2.onStart()
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c2.onboard.step)
    }

    /** Review M2: killed while in settings, the cold start's onStart comes while the screen is still Loading. */
    @Test fun aGrantMadeWhileTheProcessWasDeadIsNoticedOnTheColdStart() = runTest {
        val process1 = CoroutineScope(backgroundScope.coroutineContext + kotlinx.coroutines.Job())
        val c = controller(scope = process1)
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        process1.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        st.access = true
        val c2 = AppController(
            server, secrets, "Pixel 8", { testScheduler.currentTime }, backgroundScope,
            StandardTestDispatcher(testScheduler), flows = AccountFlows(server, secrets, "Pixel 8", { 0 }, { root.copyOf() }),
            onboarding = Onboarding(secrets, 34, reminders), screenTime = st, browser = browser,
        )
        c2.retryStart()
        c2.onStart() // MainActivity.onStart, before start() has read anything
        runCurrent()
        assertEquals(Step.NOTIFICATIONS, c2.onboard.step)
    }

    @Test fun backFromDevicesDuringOnboardingReturnsToTheStep() = runTest {
        val c = controller()
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        c.goDevices()
        c.back()
        assertEquals(Step.USAGE, c.onboard.step)
    }

    @Test fun usageAccessRevokedLaterShowsTheWarningOnHome() = runTest {
        st.access = true
        val c = controller()
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        repeat(4) { c.skipStep(); runCurrent() }
        assertEquals(false, (c.screen.value as Screen.Home).usageOff)
        st.access = false // turned off in settings (or by the maker's cleanup)
        c.onStart()
        runCurrent()
        assertEquals(true, (c.screen.value as Screen.Home).usageOff)
    }

    @Test fun anUnfinishedOnboardingResumesAfterSignInAgain() = runTest {
        val c = controller()
        createdAccount(c)
        c.onboardName("Phone")
        runCurrent()
        server.sessions.clear()
        secrets.remove(Secrets.TOKEN) // signed out by the server; the next start asks for the password
        val c2 = controller()
        assertTrue((c2.screen.value as Screen.SignIn).again)
        c2.browserSignIn()
        runCurrent()
        assertEquals(Step.USAGE, c2.onboard.step)
    }

    @Test fun signingOutForgetsTheOnboardingOfThatAccount() = runTest {
        val c = controller()
        createdAccount(c)
        server.sessions.clear()
        c.onboardName("Phone") // the rename answers 401: Sign in again
        runCurrent()
        val again = c.screen.value as Screen.SignIn
        assertTrue(again.again)
        c.forgetAccount()
        runCurrent()
        assertNull(Onboarding(secrets, 34, reminders).step())
    }

    @Test fun homeWritesDurationsInWholeMinutesAndStartersInPlainWords() {
        assertEquals("0 min", TimeText.duration(59))
        assertEquals("45 min", TimeText.duration(45 * 60 + 59))
        assertEquals("1 h", TimeText.duration(3600))
        assertEquals("2 h 05 min", TimeText.duration(2 * 3600 + 5 * 60))
        val s = com.onelifestack.android.onboarding.Starters.ALL.associateBy { it.id }
        assertEquals("Every 60 min, 09:00–19:00", describe(s.getValue("starter-water")))
        assertEquals("After 50 min of screen use", describe(s.getValue("starter-break")))
        assertEquals("At 15:00 on weekdays", describe(s.getValue("starter-walk")))
        assertEquals("After 20 min of screen use (off to start with)", describe(s.getValue("starter-eyes")))
    }

    @Test fun theNameIsSentLaterWhenTheDeviceRegistersLate() = runTest {
        val c = controller()
        createdAccount(c)
        val id = secrets.getString(Secrets.DEVICE_ID)!!
        secrets.remove(Secrets.DEVICE_ID) // as if registration had not finished yet
        c.onboardName("Phone")
        runCurrent()
        assertTrue(Onboarding(secrets, 34, reminders).namePending())
        secrets.putAll(mapOf(Secrets.DEVICE_ID to id.encodeToByteArray()))
        controller() // next start: resume sends it
        runCurrent()
        assertEquals("Phone", server.names[id])
        assertTrue(!Onboarding(secrets, 34, reminders).namePending())
    }
}
