package com.onelifestack.wellbeing.sync

import com.onelifestack.wellbeing.usage.MemoryLocalStore
import com.onelifestack.wellbeing.usage.TrackerState
import com.onelifestack.wellbeing.usage.Tracking
import com.onelifestack.wellbeing.usage.ZoneLog
import com.onelifestack.wellbeing.ui.statuses
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * Device run finding: the wellbeing app listed this phone by its model ("Google sdk_gphone64_x86_64"), not the name
 * the person chose in the main app. The account's name for this phone's device (the server's device list) is kept and
 * written into this phone's `device_meta`; the model only while no name is known.
 */
class AccountDeviceNameTest {
    private val now = Instant.parse("2026-12-07T10:00:00Z").toEpochMilli()
    private val server = FakeEverydayServer { now }
    private val api = server.client("s1")
    private val db = MemoryLocalStore()
    private val store = NoOutbox(db)
    private val model = "Google sdk_gphone64_x86_64"

    @Test fun beforeAnyAccountTheModelNamesThePhone() {
        assertEquals(model, LocalDevice.name(store, model))
    }

    @Test fun theNameChosenInTheMainAppNamesThePhoneOnceJoined() = runBlocking {
        server.addDevice("s1", name = "Om's phone") // the main app's device, same sign-in
        db.setKv(Everyday.SYNC, "on")
        val id = Everyday.ensureDevice(store, api, model, { now }, ZoneId.of("UTC"))
        assertEquals("Om's phone", LocalDevice.name(store, model))

        db.putTracker(TrackerState(eventsFrom = 0, readUntil = now, tracking = Tracking.OK, zones = ZoneLog(listOf(0L to "UTC"))))
        LocalDevice.meta(store, id, LocalDevice.name(store, model), "UTC", now)
        assertEquals(listOf("Om's phone"), statuses(db.allDevices(), id).map { it.name })
    }

    @Test fun aRenameInTheAccountReachesThePhoneOnTheNextRound() = runBlocking {
        val id = server.addDevice("s1", name = "Om's phone")
        db.setKv(Everyday.SYNC, "on")
        Everyday.ensureDevice(store, api, model, { now }, ZoneId.of("UTC"))
        server.dev(id).name = "Work phone"
        EverydaySync(store, api, id, { now }, { ZoneId.of("UTC") }).round()
        assertEquals("Work phone", LocalDevice.name(store, model))
    }

    @Test fun anUnlinkEraseForgetsTheName() = runBlocking {
        server.addDevice("s1", name = "Om's phone")
        db.setKv(Everyday.SYNC, "on")
        Everyday.ensureDevice(store, api, model, { now }, ZoneId.of("UTC"))
        Everyday.eraseUnlinked(store, "UTC")
        assertEquals(model, LocalDevice.name(store, model))
    }

    /**
     * #40 item 3: the first push named the phone by its model, and Home showed the model until the next read (~14 s).
     * The `device_meta` written before the join takes the account's name at the join, before anything is queued.
     */
    @Test fun theFirstPushAlreadyCarriesTheAccountsName() = runBlocking {
        val local = LocalDevice.id(store)
        db.putTracker(TrackerState(eventsFrom = 0, readUntil = now, tracking = Tracking.OK, zones = ZoneLog(listOf(0L to "UTC"))))
        LocalDevice.meta(store, local, LocalDevice.name(store, model), "UTC", now) // a read before any account
        server.addDevice("s1", name = "Om's phone")
        db.setKv(Everyday.SYNC, "on")
        val id = Everyday.ensureDevice(store, api, model, { now }, ZoneId.of("UTC"))

        assertEquals(listOf("Om's phone"), statuses(db.allDevices(), id).map { it.name })
        val queued = db.outbox(100).map { it.second }.filter { it.t == "device_meta" }
        assertEquals(1, queued.size)
        assertEquals(com.onelifestack.core.contract.JsonString("Om's phone"), (queued[0].body as com.onelifestack.core.contract.JsonObject)["name"])
    }
}
