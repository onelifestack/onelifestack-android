package com.onelifestack.wellbeing.reminders

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Issue #20 (PR #27 brief, item 2): the background reminder check must go through [zoneThenTick] ("removing the call
 * must make a test fail"). [ExistingInstallZoneTest] pins what `zoneThenTick` does; `ScreenTimeService` itself needs a
 * Keystore-backed store to build, so its wiring is pinned from the source (as `PickerTypesTest` in the main app).
 */
class JobWiringTest {
    private val service = File("src/main/kotlin/com/onelifestack/wellbeing/usage/ScreenTimeService.kt").readText().replace("\r\n", "\n")

    /** `remindersNow`'s body, from its signature to the function's closing brace (4-space indent). */
    private fun remindersNow(): String {
        val start = service.indexOf("suspend fun remindersNow(")
        assertTrue("ScreenTimeService.remindersNow not found", start >= 0)
        val end = service.indexOf("\n    }\n", start)
        assertTrue("end of remindersNow not found", end > start)
        return service.substring(start, end)
    }

    @Test fun theJobsCheckReturnsThroughZoneThenTick() {
        assertTrue(remindersNow().contains("return zoneThenTick("))
    }

    /** No tick around the zone guess: `zoneThenTick` is the only caller of `ReminderRunner.tick` in the service. */
    @Test fun theServiceNeverTicksOnItsOwn() {
        assertFalse(Regex("""\.tick\(""").containsMatchIn(service))
    }
}
