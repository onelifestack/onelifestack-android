package com.onelifestack.wellbeing.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AppNamesTest {
    @Test fun `the app's own old name reads as the new one, every other name as it is`() {
        assertEquals("My Digital Wellbeing", AppNames.current("My Digital Well" + " Being"))
        for (n in listOf("My Digital Wellbeing", "Digital Wellbeing", "Well" + " Being", "Chrome", "")) assertEquals(n, AppNames.current(n))
    }
}
