package com.onelifestack.android.handover

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.onelifestack.core.handover.Handover
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The main app's "handed over" mark: kept in its own SharedPreferences (not the account's secrets, which a sign-out clears). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HandedOverTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    private fun installWellbeing() = shadowOf(app.packageManager).installPackage(
        PackageInfo().apply {
            packageName = Handover.WELLBEING_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = Handover.WELLBEING_PACKAGE }
        },
    )

    @Test fun nothingIsHandedOverOnAFreshInstall() {
        installWellbeing()
        assertFalse(HandedOver.of(app).active())
    }

    @Test fun theImportMarkSurvivesANewProcessAndCountsWhileWellbeingIsInstalled() {
        installWellbeing()
        HandedOver.of(app).mark()
        // a new instance reads the file again, as after a process restart
        assertTrue(HandedOver.of(app).active())
        assertTrue(app.getSharedPreferences(HandedOver.FILE, Context.MODE_PRIVATE).getBoolean(HandedOver.KEY, false))
    }

    /** Review #2: what the wellbeing app last said of its sync; nothing said yet counts as on (no false alarm). */
    @Test fun theWellbeingAppsSyncIsKept() {
        val h = HandedOver.of(app)
        assertFalse(h.wellbeingSyncOff())
        h.wellbeingSync(false)
        assertTrue(HandedOver.of(app).wellbeingSyncOff())
        h.wellbeingSync(true)
        assertFalse(HandedOver.of(app).wellbeingSyncOff())
    }

    /** Review #4: the mark is watched; it lands while a screen is up. */
    @Test fun theMarkIsWatched() = kotlinx.coroutines.runBlocking {
        installWellbeing()
        val h = HandedOver.of(app)
        val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val job = launch(kotlinx.coroutines.Dispatchers.IO) { h.changes().collect { seen += it } }
        withTimeout(5_000) { while (seen.isEmpty()) kotlinx.coroutines.delay(10) }
        h.mark()
        org.robolectric.shadows.ShadowLooper.idleMainLooper() // the listener runs on the main thread
        withTimeout(5_000) { while (seen.size < 2) kotlinx.coroutines.delay(10) }
        job.cancel()
        assertTrue(seen.toList() == listOf(false, true))
    }

    @Test fun wellbeingUninstalledBringsScreenTimeAndRemindersBack() {
        installWellbeing()
        HandedOver.of(app).mark()
        shadowOf(app.packageManager).deletePackage(Handover.WELLBEING_PACKAGE)
        assertFalse(HandedOver.of(app).active())
        assertTrue("the mark itself is kept", HandedOver.of(app).marked())
    }
}
