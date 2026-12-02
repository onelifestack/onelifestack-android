package com.onelifestack.android.reminders

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.onelifestack.android.account.SecretStore
import com.onelifestack.android.account.Secrets
import com.onelifestack.android.account.ServerCheck
import com.onelifestack.android.contract.DataKey
import com.onelifestack.android.contract.Envelope
import com.onelifestack.android.contract.Presence
import com.onelifestack.android.data.LocalDb
import com.onelifestack.android.data.RoomLocalStore
import com.onelifestack.android.net.ClaimerPoll
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.net.PairClaimed
import com.onelifestack.android.net.PairCreated
import com.onelifestack.android.net.PairPoll
import com.onelifestack.android.net.PresenceItem
import com.onelifestack.android.net.RebindBody
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.net.TokenReply
import com.onelifestack.android.net.User
import com.onelifestack.android.sync.RelayPage
import com.onelifestack.android.onboarding.Reminder
import com.onelifestack.android.sync.DeviceRec
import com.onelifestack.android.sync.EventRec
import com.onelifestack.android.sync.Own
import com.onelifestack.android.sync.SyncedReminders
import com.onelifestack.android.usage.ScreenTimeService
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyStore
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections

/**
 * The reminder proof on a device: a clock reminder due now goes through the real runner ([ReminderRunner] inside
 * [ScreenTimeService]), the real notification is posted, its action is sent through the real [ReminderActionReceiver],
 * and the encrypted local store then holds the synced `reminder_event`, queued for sync. The server is a fake (no
 * network); the secrets are a throwaway file and Keystore alias. The local database, the reminder alarm and the
 * background jobs are the app's own (one per process): the test replaces them, so it refuses to run where the app's
 * real secrets hold an account (a signed-in debug build run from the IDE); on CI the app is fresh.
 */
@RunWith(AndroidJUnit4::class)
class ReminderProofTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val secretsFile = "test_ols_reminder_proof"
    private val secretsAlias = "test-ols-reminder-proof"
    /** Built after [clean], so it never holds a deleted file's cached values. */
    private lateinit var secrets: SecretStore
    /** Sync rounds the runner planned (in the app: the sync-soon job; here only counted, so no job runs on). */
    private val planned = java.util.concurrent.atomic.AtomicInteger()
    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private val root = ByteArray(16) { it.toByte() }
    private val server = FakeServer()
    private val nm get() = context.getSystemService(NotificationManager::class.java)!!

    /** The account's zone is UTC (no settings record), so the slot is named in UTC. */
    private val now = System.currentTimeMillis()
    private val hhmm = DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(now))
    private val slot = "${DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(now))}@$hhmm"
    private val reminder = Reminder(
        "proof-drink", "Drink water", "Time for a glass of water.", "💧", Reminder.Trigger.Clock(null, listOf(hhmm)),
        List(7) { true }, "00:00", "00:00", null, markDone = true, on = true,
    )

    private fun store() = RoomLocalStore(LocalDb.get(context, secrets))

    @Before fun setUp() {
        // never over a signed-in app's data: skipped there (on CI the app is fresh, so a skip there is a failure to
        // read in the report). Secrets that no longer open fail the test rather than skip it.
        assumeTrue("the app holds an account here; this test would wipe its local data", SecretStore(context).get(Secrets.ROOT) == null)
        // no job left from another test (LaunchTest schedules the 15-minute one) may check reminders meanwhile
        androidx.work.WorkManager.getInstance(context).cancelAllWork().result.get()
        clean()
        secrets = SecretStore(context, secretsFile, secretsAlias)
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        nm.cancelAll()
        // signed in, onboarding done (no step stored), sync on (the default): presence goes to the fake server
        secrets.putAll(
            mapOf(
                Secrets.ROOT to root,
                Secrets.DEVICE_ID to me.encodeToByteArray(),
                Secrets.TOKEN to "test-token".encodeToByteArray(),
            ),
        )
        ScreenTimeService.installForTest(context, secrets, server, planSync = { planned.incrementAndGet() })
        val db = store()
        db.tx { Own.reminder(db, me, reminder.id, SyncedReminders.fieldsOf(reminder), now - 60_000) }
    }

    @After fun tearDown() {
        if (!::secrets.isInitialized) return
        nm.cancelAll()
        ScreenTimeService.uninstallForTest(context)
        clean()
    }

    private fun clean() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(secretsAlias)
        context.deleteSharedPreferences(secretsFile)
    }

    private fun tick(): List<Due> = runBlocking { ScreenTimeService.get(context).remindersNow(read = false) }

    private fun posted(): StatusBarNotification? =
        nm.activeNotifications.firstOrNull {
            it.tag == "reminder" && it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.contains("Drink water") == true
        }

    /** Waits (the receiver works off the main thread under goAsync) until [check] holds, or fails after 30 s. */
    private fun <T : Any> waitFor(what: String, check: () -> T?): T {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end) {
            check()?.let { return it }
            Thread.sleep(100)
        }
        throw AssertionError("timed out waiting for $what")
    }

    private fun events(action: String) = store().let { db -> db.tx { db.allEvents() } }.filter { it.action == action && it.slot == slot }

    private fun queuedEvent(id: String) = store().let { db -> db.tx { db.outbox(1_000) } }.any { (_, c) -> c.t == "reminder_event" && c.id == id }

    /** Posts the reminder through the real runner, then sends the named action through the real receiver. */
    private fun fireAndPress(action: String) {
        assertEquals(listOf(slot), tick().map { it.slot })
        val fired = events("fired").single()
        assertEquals(me, fired.deviceId)
        assertTrue("fired is queued for sync", queuedEvent(fired.id))
        assertEquals("a sync round is planned", 1, planned.get())
        assertEquals("the fired ping went to the server", listOf("${reminder.id}|$slot"), server.announced)
        val n = waitFor("the notification") { posted() }
        assertEquals(listOf("Done", "Snooze 10 min", "Skip"), n.notification.actions.map { it.title.toString() })
        n.notification.actions.first { it.title.toString() == action }.actionIntent.send()
    }

    @Test fun aClockReminderDueNowIsPostedAndDoneWritesADoneEventQueuedForSync() {
        fireAndPress("Done")
        val done = waitFor("the done event") { events("done").singleOrNull() }
        assertEquals(me, done.deviceId)
        assertEquals(reminder.id, done.reminderId)
        assertTrue("done is queued for sync", queuedEvent(done.id))
        waitFor("a sync round planned for it") { if (planned.get() == 2) Unit else null }
        waitFor("the notification to go") { if (posted() == null) Unit else null }
        // the slot is closed: another check shows nothing
        assertEquals(emptyList<Due>(), tick())
    }

    @Test fun skipWritesASkippedEvent() {
        fireAndPress("Skip")
        val skipped = waitFor("the skipped event") { events("skipped").singleOrNull() }
        assertEquals(me, skipped.deviceId)
        assertTrue("skipped is queued for sync", queuedEvent(skipped.id))
        assertTrue(events("done").isEmpty())
        waitFor("the notification to go") { if (posted() == null) Unit else null }
    }

    @Test fun aSlotAlreadyFiredOnAnotherDeviceSyncedHerePostsNothing() {
        val db = store()
        db.tx { db.addEvent(EventRec("${reminder.id}|$slot|desk-1|fired|$now", reminder.id, "desk-1", slot, "fired", now)) }
        assertEquals(emptyList<Due>(), tick())
        assertTrue("nothing fired here", events("fired").none { it.deviceId == me })
        Thread.sleep(500)
        assertNull("no notification", posted())
    }

    @Test fun aSlotAnotherDeviceJustAnnouncedPostsNothing() {
        val db = store()
        db.tx { db.putDevice(DeviceRec("desk-1", "Laptop", "desktop", null, "ok", null, "h")) }
        server.presence = listOf(
            PresenceItem("desk-1", Presence.seal(DataKey.derive(root), "desk-1", Presence("idle", null, now, Engine.firedKey(reminder.id, slot))), null),
        )
        assertEquals(emptyList<Due>(), tick())
        assertTrue("nothing fired here", events("fired").isEmpty())
        Thread.sleep(500)
        assertNull("no notification", posted())
    }

    @Test fun theReceiverIgnoresAnUnknownAction() {
        assertNotNull(tick().singleOrNull())
        val n = waitFor("the notification") { posted() }
        // a well-formed action still works after a bad one is dropped (no crash, nothing recorded)
        context.sendBroadcast(
            android.content.Intent(context, ReminderActionReceiver::class.java)
                .putExtra(ReminderActionReceiver.REMINDER, reminder.id)
                .putExtra(ReminderActionReceiver.SLOT, slot)
                .putExtra(ReminderActionReceiver.ACTION, "deleted"),
        )
        Thread.sleep(500)
        assertNotNull("still shown", posted())
        assertTrue(events("deleted").isEmpty())
        n.notification.actions.first { it.title.toString() == "Done" }.actionIntent.send()
        waitFor("the done event") { events("done").singleOrNull() }
        // the receiver's last step: nothing of it still runs when tearDown wipes the store
        waitFor("the notification to go") { if (posted() == null) Unit else null }
    }

    /** No network: presence is served from memory, the fired ping is recorded, anything else fails loudly. */
    private class FakeServer : ServerApi {
        @Volatile var presence: List<PresenceItem> = emptyList()
        val announced: MutableList<String> = Collections.synchronizedList(ArrayList())
        private val key = DataKey.derive(ByteArray(16) { it.toByte() })

        override suspend fun getPresence(token: String) = presence
        override suspend fun putPresence(token: String, sealed: String) {
            announced += Presence.open(key, "aaaaaaaa-0000-4000-8000-000000000001", sealed).fired ?: "none"
        }

        private fun no(): Nothing = throw IllegalStateException("no network in this test")
        override fun serverNowMs(): Long? = null
        override suspend fun register(email: String, password: String, displayName: String, inviteToken: String?) = no()
        override suspend fun token(email: String, password: String, deviceName: String): TokenReply = no()
        override suspend fun me(token: String): User = no()
        override suspend fun endSession(token: String) = no()
        override suspend fun getCheck(token: String): ServerCheck = no()
        override suspend fun putCheck(token: String, check: String): Boolean = no()
        override suspend fun listDevices(token: String): List<DeviceView> = no()
        override suspend fun registerDevice(token: String, name: String, boxPub: ByteArray, signPub: ByteArray, rebind: RebindBody?): DeviceView = no()
        override suspend fun renameDevice(token: String, id: String, name: String): DeviceView = no()
        override suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView = no()
        override suspend fun sendBatch(token: String, envelope: Envelope, to: List<String>?): List<String> = no()
        override suspend fun fetchBatches(token: String, after: Long): RelayPage = no()
        override suspend fun ack(token: String, upTo: Long) = no()
        override suspend fun pairCreate(newPub: ByteArray, name: String, replaces: Pair<String, String>?): PairCreated = no()
        override suspend fun pairPoll(id: String, secret: String): PairPoll = no()
        override suspend fun pairReady(id: String, secret: String, nonce: ByteArray) = no()
        override suspend fun pairClaim(token: String, code: String, claimerCommit: String): PairClaimed = no()
        override suspend fun pairClaimerView(token: String, id: String): ClaimerPoll = no()
        override suspend fun pairReveal(token: String, id: String, claimerPub: ByteArray) = no()
        override suspend fun pairApprove(token: String, id: String, sealedRoot: String) = no()
    }
}
