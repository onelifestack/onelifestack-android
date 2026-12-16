package com.onelifestack.wellbeing.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What a tablet changes: the word for the device, the rail and the two columns. A phone keeps what it had. */
class DeviceTest {
    @After fun phoneAgain() = Device.measure(360)

    @Test fun phonesKeepTheBarAndOneColumn() {
        // upright, large, and on their side (wide but short)
        for ((w, h) in listOf(360f to 800f, 412f to 915f, 800f to 360f, 932f to 430f)) assertEquals(Frame(rail = false, twoPane = false), Frame.of(w, h))
    }

    @Test fun aTabletGetsTheRailAndTwoColumns() {
        assertEquals(Frame(rail = true, twoPane = true), Frame.of(1440f, 850f)) // 11 inch, on its side
        assertEquals(Frame(rail = true, twoPane = true), Frame.of(900f, 1390f)) // and upright
    }

    @Test fun aSmallTabletOrSplitWindowGetsTheRailOnly() = assertEquals(Frame(rail = true, twoPane = false), Frame.of(700f, 900f))

    @Test fun halfATabletIsAPhoneAgain() = assertEquals(Frame(rail = false, twoPane = false), Frame.of(450f, 1390f))

    @Test fun theCopyNamesTheDevice() {
        assertEquals("This phone", HomeModel.THIS_PHONE)
        Device.measure(900)
        assertEquals("This tablet", HomeModel.THIS_PHONE)
        assertEquals("Same as tablet", ThemeMode.SYSTEM.label)
        assertFalse(Everyday.DELETE_ASK.contains("phone"))
        assertTrue(Everyday.DELETE_ASK.contains("from this tablet"))
    }

    /** No screen text says "this phone" by hand (it would be wrong on a tablet); the frozen legacy notices may. */
    @Test fun noTextSaysThisPhoneByHand() {
        val quoted = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
        val found = File("src/main/kotlin").walk().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("/") || "LEGACY_" in it }
                .filter { l -> quoted.findAll(l).any { "his phone" in it.value || "the phone" in it.value } }.map { "${f.name}: ${it.trim()}" }
        }.toList()
        assertEquals(emptyList<String>(), found)
    }
}
