package com.onelifestack.android.family

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * This repo keeps its own copy of onelifestack-ui's family list (it doesn't depend on that library). The names,
 * packages and one-liners must match the checked-in copy (family.tsv, taken from the library's OlsFamily and
 * docs/NAMES.md), and every family app must be visible to the manifest (`<queries>`; no QUERY_ALL_PACKAGES).
 */
class FamilyCopyTest {
    private fun checkedIn(): List<OlsFamilyApp> =
        File("src/test/resources/family/family.tsv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map {
            val c = it.split('\t')
            OlsFamilyApp(c[0], c[1], c[2], c[3], OlsDataKind.valueOf(c[4]))
        }

    @Test fun theListMatchesTheCheckedInCopy() {
        assertEquals(checkedIn(), OlsFamily.all)
    }

    @Test fun theNamesAreTheLauncherLabelsAndAreUnique() {
        assertEquals(10, OlsFamily.all.size)
        assertEquals(OlsFamily.all.size, OlsFamily.all.map { it.id }.toSet().size)
        assertEquals(OlsFamily.all.size, OlsFamily.all.map { it.packageName }.toSet().size)
        assertEquals("OneLifeStack", OlsFamily.Main.name)
        assertEquals("com.onelifestack.app", OlsFamily.Main.packageName)
        assertEquals("My Digital Well Being", OlsFamily.Wellbeing.name)
        assertEquals(OlsFamily.Main, OlsFamily.all.first())
    }

    @Test fun aDebugSuffixStillFindsTheApp() {
        assertEquals(OlsFamily.Routines, OlsFamily.byPackage("com.onelifestack.routines.dev"))
        assertEquals(OlsFamily.Main, OlsFamily.byPackage("com.onelifestack.app.debug"))
        assertNull(OlsFamily.byPackage("com.example.other"))
    }

    @Test fun theManifestQueriesNameEveryOtherFamilyApp() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (a in OlsFamily.all.filter { it != OlsFamily.Main }) {
            assertTrue("${a.packageName} is in <queries>", manifest.contains("<package android:name=\"${a.packageName}\" />"))
        }
        assertTrue(!manifest.contains("android.permission.QUERY_ALL_PACKAGES"))
    }

    @Test fun theFamilyScreenLinesAreTheLibrarys() {
        assertEquals("More from OneLifeStack", FamilyText.HEADING)
        assertEquals("One optional OneLifeStack account works in all of them.", FamilyText.INTRO)
        assertEquals("Open", FamilyText.OPEN)
        assertEquals("Get on Google Play", FamilyText.GET)
        assertEquals("This app", FamilyText.THIS_APP)
        assertNotNull(OlsFamily.byPackage(OlsFamily.Wellbeing.packageName))
    }
}
