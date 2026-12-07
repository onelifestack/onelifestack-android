package com.onelifestack.wellbeing.handover

import com.onelifestack.wellbeing.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turning sync on (or off) here reaches a main app that was handed over at once, not at the next reminder check. */
class MainAppSyncTest {
    private val db = MemoryLocalStore()
    private val main = FakeMainApp()
    private var sync = false
    private val logged = ArrayList<String>()
    private val tell = MainAppSync(store = { db }, main = main, syncOn = { sync }, log = { m, _ -> logged += m })

    private fun handedOver() = db.tx { db.setKv(ImportFromMainApp.TOLD, "1") }

    @Test fun afterTheHandoverTheMainAppHearsTheSwitchAtOnce() {
        handedOver()
        sync = true
        tell.tell()
        sync = false
        tell.tell()
        assertEquals(listOf(true, false), main.syncSaid)
    }

    @Test fun beforeTheHandoverNothingIsSaid() {
        sync = true
        tell.tell()
        assertTrue(main.syncSaid.isEmpty())
    }

    @Test fun aMainAppThatCantBeReachedIsLoggedNotThrown() {
        handedOver()
        main.syncFails = true
        tell.tell()
        assertEquals(listOf("main app not told of the sync change"), logged)
    }
}
