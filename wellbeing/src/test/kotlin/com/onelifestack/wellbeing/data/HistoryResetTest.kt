package com.onelifestack.wellbeing.data

import android.app.Application
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The "history reset" flag over the real SharedPreferences (Robolectric): marked, it is pending for every new instance
 * (a new process after the Keystore loss) until seen; seen, it is gone for every new instance too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HistoryResetTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test fun markPendingSeenAcrossNewInstances() {
        assertFalse("nothing to tell on a fresh install", HistoryReset(app).pending())

        HistoryReset(app).mark()
        assertTrue("told in a new instance", HistoryReset(app).pending())
        assertTrue("and again until seen", HistoryReset(app).pending())

        HistoryReset(app).seen()
        assertFalse("seen once: never again", HistoryReset(app).pending())
        assertFalse(HistoryReset(app).pending())

        HistoryReset(app).mark() // another reset later is told again
        assertTrue(HistoryReset(app).pending())
    }

    @Test fun itsFileIsApartFromTheKeystoreStore() {
        HistoryReset(app).mark()
        // the Keystore-wrapped store being cleared (what a lost key does) leaves the flag
        app.getSharedPreferences(com.onelifestack.wellbeing.usage.ScreenTimeService.SECRETS_FILE, android.content.Context.MODE_PRIVATE)
            .edit().clear().commit()
        assertTrue(HistoryReset(app).pending())
    }
}
