package com.onelifestack.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * PR #19 review, minor 6: no text below 12 sp (house rule). Material 3's `labelSmall` is 11 sp, so no screen uses it,
 * and a label too long for its place ellipsizes rather than being cut off mid-letter (`TextOverflow.Clip`).
 */
class TextSizeTest {
    private val screens = File("src/main/kotlin/com/onelifestack/android/ui").listFiles { f -> f.name.endsWith(".kt") }!!.toList() +
        File("src/main/kotlin/com/onelifestack/android/MainActivity.kt")

    @Test fun noScreenUsesTheElevenSpStyle() {
        val found = screens.filter { it.readText().contains("typography.labelSmall") }.map { it.name }
        assertEquals(emptyList<String>(), found)
    }

    /** PR #19 review, minor 8: Settings asks the system for the screen lock once, not on every recomposition. */
    @Test fun settingsRemembersWhetherThePhoneHasAScreenLock() {
        val tabs = File("src/main/kotlin/com/onelifestack/android/ui/TabScreens.kt").readText()
        assertEquals(0, Regex("""if \(screenLockIntent\(""").findAll(tabs).count())
        assertEquals(1, Regex("""remember\([^)]*\) \{ hasScreenLock\(context\) \}""").findAll(tabs).count())
    }

    @Test fun noTextIsClipped() {
        val found = screens.filter { it.readText().contains("TextOverflow.Clip") }.map { it.name }
        assertEquals(emptyList<String>(), found)
    }
}
