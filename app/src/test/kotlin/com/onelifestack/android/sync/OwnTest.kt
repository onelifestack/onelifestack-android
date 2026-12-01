package com.onelifestack.android.sync

import com.onelifestack.android.usage.MemoryLocalStore
import org.junit.Assert.assertEquals
import org.junit.Test

/** This phone's own writes that have no other home. */
class OwnTest {
    private val a = "aaaaaaaa-0000-4000-8000-000000000001"

    /**
     * #16 review minor 3: a made-up `app_meta` that gets a label stays at the lowest stamp
     * `0000000000000-0000-<deviceId>`, exactly as the web writes every made-up record (desktopIntake.ts), so a rename of
     * a made-up record stays made up and never needs a counter the web doesn't use.
     */
    @Test fun aLabelForAMadeUpAppKeepsTheLowestStamp() {
        val db = MemoryLocalStore()
        db.tx { Own.madeUpApp(db, a, "com.a", "com.a") } // no label yet: stored under its package name
        db.tx { Own.appLabel(db, a, "com.a", "App A") }
        val r = db.app("com.a")!!
        assertEquals("App A", r.name)
        assertEquals("0000000000000-0000-$a", r.hlc)
        assertEquals("0000000000000-0000-$a", db.outboxRows.values.last().hlc)
    }
}
