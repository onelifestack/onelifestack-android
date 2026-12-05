package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.AppRec
import com.onelifestack.wellbeing.usage.MemoryLocalStore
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

    /** One app, one row (web fix/st-small-three): a category picked for it goes to every id with the same name. */
    @Test fun aPickedCategoryGoesToEveryIdOfTheSameApp() {
        val db = MemoryLocalStore()
        db.putApp(AppRec("ols.exe", "OneLifeStack", "Other", null))
        db.putApp(AppRec("ols-setup.exe", " onelifestack ", "Other", null))
        db.putApp(AppRec("com.onelifestack.app", "OneLifeStack", "Other", null))
        db.putApp(AppRec("yt", "YouTube", "Video", null))
        db.tx { Own.setCategory(db, a, "ols.exe", "Work", 1_000) }
        assertEquals(mapOf("com.onelifestack.app" to "Work", "ols-setup.exe" to "Work", "ols.exe" to "Work", "yt" to "Video"), db.allApps().associate { it.appId to it.category })
        assertEquals(" onelifestack ", db.app("ols-setup.exe")!!.name) // each keeps its own name
        assertEquals(setOf("ols.exe", "ols-setup.exe", "com.onelifestack.app"), db.outboxRows.values.map { it.id }.toSet())
        val stamps = db.outboxRows.values.map { it.hlc }
        assertEquals(stamps.sorted().distinct(), stamps) // each its own, increasing
        // an app this phone has no record of: just that id
        db.tx { Own.setCategory(db, a, "new.app", "Games", 2_000) }
        assertEquals("Games", db.app("new.app")!!.category)
    }
}
