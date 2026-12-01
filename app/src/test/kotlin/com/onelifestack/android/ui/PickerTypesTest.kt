package com.onelifestack.android.ui

import com.onelifestack.android.contract.RecoveryFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Issue #17, PR #18 review follow-up 2: a recovery file saved to a cloud folder may come back as
 * application/octet-stream (or with no type), so the picker offers that and any file; the 16 KB parse refuses the rest.
 */
class PickerTypesTest {
    @Test fun thePickerOffersTextOctetStreamAndAnyFile() {
        assertArrayEquals(arrayOf("text/plain", "application/octet-stream", "*/*"), RecoveryFile.PICK_TYPES)
    }

    @Test fun bothRecoveryFilePickersUseThatList() {
        val screens = File("src/main/kotlin/com/onelifestack/android/ui/Screens.kt").readText()
        assertEquals(0, Regex("""open\.launch\(arrayOf\(RecoveryFile\.MIME\)\)""").findAll(screens).count())
        assertEquals(2, Regex("""open\.launch\(RecoveryFile\.PICK_TYPES\)""").findAll(screens).count())
    }
}
