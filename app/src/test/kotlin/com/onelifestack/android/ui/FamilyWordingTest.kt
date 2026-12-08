package com.onelifestack.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The main app's Welcome and Settings say what it is for, in the family's words (docs/NAMES.md rules). */
class FamilyWordingTest {
    private val all = listOf(
        WELCOME_TITLE, WELCOME_BODY, WELCOME_OPTIONAL, WELCOME_SIGN_IN, WELCOME_BROWSER, WELCOME_FAMILY,
        LENDING_TITLE, LENDING_BODY, LENDING_LIMITS, FAMILY_LINK, ACCOUNT_SIGNED_IN_AS,
    )

    @Test fun welcomeNamesTheAccountAndTheFamilyNotScreenTime() {
        assertEquals("OneLifeStack account", WELCOME_TITLE)
        assertTrue(WELCOME_BODY.contains("other OneLifeStack apps"))
        assertTrue(WELCOME_OPTIONAL.contains("optional"))
        assertFalse(all.any { it.contains("screen time", ignoreCase = true) })
    }

    @Test fun noCopyComparesOrOverpromises() {
        val banned = Regex("\\b(better|alternative|instead of|unlike|guarantee|always|never goes)\\b", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), all.filter { banned.containsMatchIn(it) })
    }

    @Test fun lendingSaysWhoCanAskAndWhatTheyCannotSee() {
        assertTrue(LENDING_BODY.contains("password"))
        assertTrue(LENDING_BODY.contains("recovery code"))
        assertTrue(LENDING_LIMITS.contains("Signing out"))
    }
}
