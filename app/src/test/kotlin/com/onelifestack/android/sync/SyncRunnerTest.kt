package com.onelifestack.android.sync

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import com.onelifestack.core.contract.DeviceKeys
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.onboarding.MemoryReminders
import com.onelifestack.android.onboarding.Onboarding
import com.onelifestack.android.usage.MemoryLocalStore
import com.onelifestack.android.usage.ScreenTimeStore
import com.onelifestack.android.usage.UsageEvent
import com.onelifestack.android.usage.UsageReader
import com.onelifestack.android.usage.UsageSource
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Plan 4 phase 4 on this phone: the runner the app and the 15-minute job call, with the real reader and store, two
 * fake devices on the fake relay.
 */
class SyncRunnerTest {
    private fun t(iso: String) = Instant.parse(iso).toEpochMilli()

    // (the contract's own `Rand` is internal to :core)
    private fun randomBytes(n: Int) = ByteArray(n).also { java.security.SecureRandom().nextBytes(it) }

    private val relay = FakeRelay(5, bearer = true)
    private val server = FakeServerApi()
    private val root = ByteArray(16) { 3 }
    private var now = t("2026-12-01T08:00:00Z")

    /** The system's usage history on the phone. */
    class Source : UsageSource {
        val history = mutableListOf<UsageEvent>()
        var access = true
        override fun hasAccess() = access
        override val screenEvents = true
        override fun events(from: Long, to: Long) = history.filter { it.time in from until to }.sortedBy { it.time }
    }

    /** One device of the account: its secrets, store, reader and runner. */
    inner class Phone(val id: String) {
        val secrets = MemorySecrets()
        var db = MemoryLocalStore()
        val source = Source()
        var wiped = 0
        val keys: DeviceKeys
        var choice: Boolean? = null
        var onboarded = { true }
        var transport: Transport = relay.transportFor(id)

        init {
            val box = randomBytes(32)
            val sign = randomBytes(32)
            keys = DeviceKeys.fromSeeds(box, sign)
            secrets.putAll(
                mapOf(
                    Secrets.ROOT to root, Secrets.TOKEN to "tok-$id".encodeToByteArray(), Secrets.DEVICE_ID to id.encodeToByteArray(),
                    Secrets.USER_ID to "u1".encodeToByteArray(), Secrets.BOX_SEED to box, Secrets.SIGN_SEED to sign,
                ),
            )
            relay.addDevice(id, keys.signPub)
        }

        val reader get() = UsageReader(source, ScreenTimeStore(db), { secrets.getString(Secrets.DEVICE_ID) }, { now }, { 0 }, { "UTC" }, { "App $it" })

        val runner = SyncRunner(
            secrets = secrets,
            api = object : ServerApi by server {
                override suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView {
                    relay.setSync(id, sync)
                    return relay.devices.getValue(id)
                }
                override suspend fun listDevices(token: String) = relay.transportFor(id).listDevices()
            },
            store = { db },
            now = { now },
            zone = { "UTC" },
            deviceName = { "Phone $id" },
            onboarded = { onboarded() },
            pendingChoice = { choice },
            choiceSent = { choice = null },
            wipe = {
                secrets.clear()
                db = MemoryLocalStore()
                wiped++
            },
            transport = { transport },
        )

        fun ev(iso: String, type: UsageEvent.Type, pkg: String = "") { source.history += UsageEvent(t(iso), type, pkg) }
        fun readAndSync(iso: String): SyncRunner.Outcome {
            now = t(iso)
            runBlocking { reader.read() }
            return runBlocking { runner.round() }
        }
    }

    private val a = "aaaaaaaa-0000-4000-8000-000000000001"
    private val b = "bbbbbbbb-0000-4000-8000-000000000002"

    @Test fun thePhonesUsageAndDeviceMetaReachTheOtherDeviceAndHomeCountsOnlyThePhone() {
        val phone = Phone(a)
        val other = Phone(b)
        phone.ev("2026-12-01T09:00:00Z", UsageEvent.Type.SCREEN_ON)
        phone.ev("2026-12-01T09:00:01Z", UsageEvent.Type.RESUMED, "com.a")
        phone.ev("2026-12-01T09:20:01Z", UsageEvent.Type.PAUSED, "com.a")
        other.ev("2026-12-01T09:30:00Z", UsageEvent.Type.RESUMED, "com.b")
        other.ev("2026-12-01T09:40:00Z", UsageEvent.Type.PAUSED, "com.b")
        phone.readAndSync("2026-12-01T10:00:00Z")
        other.readAndSync("2026-12-01T10:00:00Z")
        phone.readAndSync("2026-12-01T10:01:00Z")

        assertEquals(1200, other.db.hour(a, "com.a", t("2026-12-01T09:00:00Z"))!!.seconds)
        assertEquals(600, phone.db.hour(b, "com.b", t("2026-12-01T09:00:00Z"))!!.seconds)
        val meta = other.db.device(a)!!
        // the other device last pulled after the phone's 10:00 round: usageUntil is that read's watermark
        assertEquals(listOf("Phone $a", "android", "ok", t("2026-12-01T10:00:00Z")), listOf(meta.name, meta.kind, meta.tracking, meta.usageUntil))
        assertEquals(mapOf("2026-12-01" to 1L), meta.pickups)
        // a made-up app_meta for an app the phone never saw a record of: the lowest stamp
        assertEquals("0000000000000-0000-$a", phone.db.app("com.a")!!.hlc)
        assertEquals("App com.a", other.db.app("com.a")!!.name)
        // Home: only this phone's sessions, though the other device's are stored here too
        now = t("2026-12-01T10:02:00Z")
        val today = phone.reader.today()
        assertEquals(listOf("com.a"), today.apps.map { it.appId })
        assertEquals(1200L, today.totalSeconds)
    }

    @Test fun usageAccessRevokedIsToldAsNoAccessAndUsageUntilStaysAtTheLastGoodRead() {
        val phone = Phone(a)
        val other = Phone(b)
        phone.readAndSync("2026-12-01T09:00:00Z")
        phone.source.access = false
        phone.readAndSync("2026-12-01T09:15:00Z")
        other.readAndSync("2026-12-01T09:16:00Z")
        val meta = other.db.device(a)!!
        assertEquals("no_access", meta.tracking)
        assertEquals(t("2026-12-01T09:00:00Z"), meta.usageUntil)
    }

    /**
     * Unlinked from another device, as the server really answers (phase 4 review, medium 3): the phone's token is now
     * 401 everywhere, the device list included, which looks exactly like an expired sign-in. So the round asks for
     * the password and wipes nothing; signing in again then finds the device gone and wipes there
     * (`AccountFlows.ensureRegistered`, tested in AccountFlowsTest).
     */
    @Test fun anUnlinkedPhonesTokenIsSignedOutNotWiped() {
        val phone = Phone(a)
        Phone(b)
        phone.readAndSync("2026-12-01T10:00:00Z")
        relay.remove(a)
        assertEquals(SyncRunner.Outcome.SignedOut, phone.readAndSync("2026-12-01T10:15:00Z"))
        assertEquals(0, phone.wiped)
        assertTrue(phone.secrets.get(Secrets.ROOT) != null)
    }

    /** A device list that answers without this phone (the engine's "unlinked"): wiped at once. */
    @Test fun aListWithoutThisPhoneWipesItsDataAndKeystoreEntries() {
        val phone = Phone(a)
        Phone(b)
        phone.ev("2026-12-01T09:00:01Z", UsageEvent.Type.RESUMED, "com.a")
        phone.ev("2026-12-01T09:20:01Z", UsageEvent.Type.PAUSED, "com.a")
        phone.readAndSync("2026-12-01T10:00:00Z")
        val t = relay.transportFor(a)
        phone.transport = object : Transport by t {
            override suspend fun listDevices() = relay.devices.values.filter { it.id != a }
        }
        assertEquals(SyncRunner.Outcome.Unlinked, phone.readAndSync("2026-12-01T10:15:00Z"))
        assertEquals(1, phone.wiped)
        assertTrue(phone.secrets.values.isEmpty())
        assertTrue(phone.db.hours.isEmpty())
        assertEquals(SyncRunner.Outcome.NotReady, runBlocking { phone.runner.round() }) // nothing left to sync
    }

    /** Phase 4 review (medium 4): nothing leaves the phone before the person answers "Sync your devices". */
    @Test fun nothingIsSentBeforeOnboardingIsOverAndKeepSyncOffSendsNothingEver() {
        val phone = Phone(a)
        val other = Phone(b)
        val onboarding = Onboarding(phone.secrets, 34, MemoryReminders())
        onboarding.begin(Onboarding.Path.ACCOUNT)
        phone.onboarded = { Onboarding.finished(phone.secrets) }
        phone.ev("2026-12-01T09:00:01Z", UsageEvent.Type.RESUMED, "com.a")
        phone.ev("2026-12-01T09:20:01Z", UsageEvent.Type.PAUSED, "com.a")
        assertEquals(SyncRunner.Outcome.NotReady, phone.readAndSync("2026-12-01T10:00:00Z")) // on the name step
        assertTrue(relay.sends.none { it.from == a })
        onboarding.named("Phone")
        onboarding.usageDone()
        onboarding.notificationsDone()
        onboarding.startersChosen(null)
        assertEquals(SyncRunner.Outcome.NotReady, phone.readAndSync("2026-12-01T10:05:00Z")) // on the sync step
        onboarding.syncChosen(false)
        phone.choice = Onboarding.pendingSyncChoice(phone.secrets)
        assertEquals(SyncRunner.Outcome.Paused, phone.readAndSync("2026-12-01T10:10:00Z"))
        other.readAndSync("2026-12-01T10:11:00Z")
        assertTrue(relay.sends.none { it.from == a })
        assertNull(other.db.hour(a, "com.a", t("2026-12-01T09:00:00Z")))
        assertNull(other.db.device(a))
    }

    /**
     * One round at a time (the app and the job share the runner). Unlike the web, where a second call gets the round
     * in flight, a second call here waits and then runs its own, so it also sends what changed meanwhile.
     */
    @Test fun twoCallsAtOnceRunOneRoundAtATime() = runBlocking {
        val phone = Phone(a)
        Phone(b)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var inside = 0
        var most = 0
        var lists = 0
        val t = relay.transportFor(a)
        phone.transport = object : Transport by t {
            override suspend fun listDevices(): List<DeviceView> {
                inside++
                most = maxOf(most, inside)
                lists++
                if (lists == 1) gate.await()
                return t.listDevices().also { inside-- }
            }
        }
        runBlocking { phone.reader.read() }
        val first = kotlinx.coroutines.GlobalScope.async(kotlinx.coroutines.Dispatchers.Default) { phone.runner.round() }
        val second = kotlinx.coroutines.GlobalScope.async(kotlinx.coroutines.Dispatchers.Default) { phone.runner.round() }
        kotlinx.coroutines.delay(200)
        assertEquals("the second waits while the first is out", 1, lists)
        gate.complete(Unit)
        first.await()
        second.await()
        assertEquals(2, lists)
        assertEquals(1, most)
    }

    /**
     * #16 review minor 2: the 404 branch asks the device list whether this phone is gone. A cancel while that list is
     * out (the app closing, the job stopped) ends the round as cancelled and wipes nothing; it is never read as "not
     * gone" and turned back into the 404.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aCancelDuringTheListInThe404BranchWipesNothingAndEndsCancelled() = runBlocking {
        val phone = Phone(a)
        Phone(b)
        val listing = kotlinx.coroutines.CompletableDeferred<Unit>()
        val api = object : ServerApi by server {
            override suspend fun setSync(token: String, id: String, sync: Boolean): DeviceView =
                throw ApiError(404, "not_found", "No such device")
            override suspend fun listDevices(token: String): List<DeviceView> {
                listing.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val r = SyncRunner(
            phone.secrets, api, { phone.db }, { now }, { "UTC" }, { "P" },
            pendingChoice = { false }, wipe = { phone.wiped++ }, transport = { relay.transportFor(a) },
        )
        val job = kotlinx.coroutines.GlobalScope.async(kotlinx.coroutines.Dispatchers.Default) { r.round() }
        listing.await()
        job.cancel()
        kotlinx.coroutines.yield()
        while (!job.isCompleted) kotlinx.coroutines.delay(10)
        assertTrue("ended cancelled, not with the 404", job.getCompletionExceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(0, phone.wiped)
        assertTrue(phone.secrets.get(Secrets.ROOT) != null)
    }

    /**
     * PR #43 review, Important 2: the main app's own round answered 401 `device_unlinked` ends the sign-in through the
     * token holder with the refused token, which keeps the reason, so the app's next start says the phone was removed.
     */
    @Test fun aRoundAnsweredUnlinkedKeepsTheReasonForSignInAgain() {
        val phone = Phone(a)
        Phone(b)
        val holder = com.onelifestack.account.TokenHolder(phone.secrets, {
            object : com.onelifestack.account.TokenEndpoint {
                override suspend fun exchange(code: String, verifier: String, redirectUri: String) = throw java.io.IOException()
                override suspend fun refresh(refreshToken: String) = throw java.io.IOException()
            }
        })
        val refused = ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked", refusedBearer = "tok-$a")
        val r = SyncRunner(
            phone.secrets, server, { phone.db }, { now }, { "UTC" }, { "P" }, wipe = { phone.wiped++ },
            transport = { object : Transport by relay.transportFor(a) { override suspend fun listDevices(): List<DeviceView> = throw refused } },
            unlinked = { holder.signOutUnlinked(it) },
        )
        assertEquals(SyncRunner.Outcome.SignedOut, runBlocking { r.round() })
        assertEquals(0, phone.wiped)
        val again = com.onelifestack.android.account.Session.start(phone.secrets)
        assertEquals(com.onelifestack.android.account.Session.Start.SignInAgain(null, unlinked = true), again)
    }

    private fun unlinkedRound(phone: Phone, refusedBearer: String?): SyncRunner.Outcome {
        val holder = com.onelifestack.account.TokenHolder(phone.secrets, {
            object : com.onelifestack.account.TokenEndpoint {
                override suspend fun exchange(code: String, verifier: String, redirectUri: String) = throw java.io.IOException()
                override suspend fun refresh(refreshToken: String) = throw java.io.IOException()
            }
        })
        val refused = ApiError(401, ApiError.DEVICE_UNLINKED, "This device was unlinked", refusedBearer = refusedBearer)
        val r = SyncRunner(
            phone.secrets, server, { phone.db }, { now }, { "UTC" }, { "P" }, wipe = { phone.wiped++ },
            transport = { object : Transport by relay.transportFor(a) { override suspend fun listDevices(): List<DeviceView> = throw refused } },
            unlinked = { holder.signOutUnlinked(it) },
        )
        return runBlocking { r.round() }
    }

    /** PR #43 re-review: no refused token known, the round's own token is the one reported. */
    @Test fun anUnlinkedAnswerWithoutTheRefusedTokenReportsTheRoundsToken() {
        val phone = Phone(a)
        assertEquals(SyncRunner.Outcome.SignedOut, unlinkedRound(phone, refusedBearer = null))
        assertEquals(com.onelifestack.android.account.Session.Start.SignInAgain(null, unlinked = true), com.onelifestack.android.account.Session.start(phone.secrets))
    }

    /** PR #43 re-review: a refusal of an older token never ends the newer sign-in. */
    @Test fun anUnlinkedAnswerForAStaleTokenLeavesTheNewerSignIn() {
        val phone = Phone(a)
        assertEquals(SyncRunner.Outcome.SignedOut, unlinkedRound(phone, refusedBearer = "an-older-token"))
        assertEquals("tok-$a", phone.secrets.getString(Secrets.TOKEN))
        assertNull(phone.secrets.get(Secrets.UNLINKED))
        assertTrue(com.onelifestack.android.account.Session.start(phone.secrets) is com.onelifestack.android.account.Session.Start.SignedIn)
    }

    @Test fun aSignedOutPhoneKeepsEverything() {
        val phone = Phone(a)
        Phone(b)
        val broken = object : ServerApi by server {
            override suspend fun listDevices(token: String): List<DeviceView> = throw ApiError(401, "unauthorized", "signed out")
        }
        val r = SyncRunner(phone.secrets, broken, { phone.db }, { now }, { "UTC" }, { "P" }, wipe = { phone.wiped++ }, transport = {
            object : Transport by relay.transportFor(a) {
                override suspend fun listDevices(): List<DeviceView> = throw ApiError(401, "unauthorized", "signed out")
            }
        })
        assertEquals(SyncRunner.Outcome.SignedOut, runBlocking { r.round() })
        assertEquals(0, phone.wiped)
        assertTrue(phone.secrets.get(Secrets.ROOT) != null)
    }

    @Test fun syncOffInOnboardingPausesThisPhoneAndPauseStopsSendingAndReceiving() {
        val phone = Phone(a)
        val other = Phone(b)
        val onboarding = Onboarding(phone.secrets, 34, MemoryReminders())
        onboarding.begin(Onboarding.Path.ACCOUNT)
        onboarding.syncChosen(false)
        phone.choice = Onboarding.pendingSyncChoice(phone.secrets)
        assertEquals(false, phone.choice)
        phone.ev("2026-12-01T09:00:01Z", UsageEvent.Type.RESUMED, "com.a")
        phone.ev("2026-12-01T09:20:01Z", UsageEvent.Type.PAUSED, "com.a")
        other.ev("2026-12-01T09:30:00Z", UsageEvent.Type.RESUMED, "com.b")
        other.ev("2026-12-01T09:40:00Z", UsageEvent.Type.PAUSED, "com.b")
        other.readAndSync("2026-12-01T10:00:00Z")
        assertEquals(SyncRunner.Outcome.Paused, phone.readAndSync("2026-12-01T10:00:00Z"))
        assertNull("sent once", phone.choice)
        other.readAndSync("2026-12-01T10:05:00Z")
        assertNull("nothing sent", other.db.hour(a, "com.a", t("2026-12-01T09:00:00Z")))
        assertNull("nothing received", phone.db.hour(b, "com.b", t("2026-12-01T09:00:00Z")))
        assertFalse(phone.db.outboxRows.isEmpty())
        relay.setSync(a, true) // resumed (from another device's Devices screen, say)
        phone.readAndSync("2026-12-01T10:10:00Z")
        other.readAndSync("2026-12-01T10:11:00Z")
        assertEquals(1200, other.db.hour(a, "com.a", t("2026-12-01T09:00:00Z"))!!.seconds)
        assertEquals(600, phone.db.hour(b, "com.b", t("2026-12-01T09:00:00Z"))!!.seconds)
    }

    @Test fun aLateJobCatchesUpFromTheSystemsHistoryAndTheRelay() {
        val phone = Phone(a)
        val other = Phone(b)
        phone.readAndSync("2026-12-01T06:00:00Z")
        other.readAndSync("2026-12-01T06:00:00Z")
        // Doze: no job on the phone for nine hours, while both are used and the other device syncs every hour
        for (h in 6 until 15) {
            phone.ev("2026-12-01T%02d:10:00Z".format(h), UsageEvent.Type.RESUMED, "com.a")
            phone.ev("2026-12-01T%02d:20:00Z".format(h), UsageEvent.Type.PAUSED, "com.a")
            other.ev("2026-12-01T%02d:30:00Z".format(h), UsageEvent.Type.RESUMED, "com.b")
            other.ev("2026-12-01T%02d:35:00Z".format(h), UsageEvent.Type.PAUSED, "com.b")
            other.readAndSync("2026-12-01T%02d:50:00Z".format(h))
        }
        phone.readAndSync("2026-12-01T15:00:00Z") // the late job
        other.readAndSync("2026-12-01T15:01:00Z")
        for (h in 6 until 15) {
            val hour = t("2026-12-01T%02d:00:00Z".format(h))
            assertEquals(600, other.db.hour(a, "com.a", hour)!!.seconds)
            assertEquals(300, phone.db.hour(b, "com.b", hour)!!.seconds)
        }
        assertEquals(t("2026-12-01T15:00:00Z"), other.db.device(a)!!.usageUntil)
    }
}
