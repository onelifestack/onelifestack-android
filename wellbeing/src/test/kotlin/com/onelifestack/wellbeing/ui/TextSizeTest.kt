package com.onelifestack.wellbeing.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No text below 12 sp (house rule). Material 3's `labelSmall` is 11 sp, so no screen uses it, and a label too long for
 * its place ellipsizes rather than being cut off mid-letter (`TextOverflow.Clip`). The main app's test, this app's paths.
 */
class TextSizeTest {
    private val screens = File("src/main/kotlin/com/onelifestack/wellbeing/ui").listFiles { f -> f.name.endsWith(".kt") }!!.toList() +
        File("src/main/kotlin/com/onelifestack/wellbeing/MainActivity.kt")

    @Test fun theScreensAreFound() = assertTrue(screens.size > 3 && screens.all { it.exists() })

    @Test fun noScreenUsesTheElevenSpStyle() {
        val found = screens.filter { it.readText().contains("typography.labelSmall") }.map { it.name }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun noTextIsClipped() {
        val found = screens.filter { it.readText().contains("TextOverflow.Clip") }.map { it.name }
        assertEquals(emptyList<String>(), found)
    }
}
