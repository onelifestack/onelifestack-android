package com.onelifestack.android.handover

import android.app.Application
import android.content.Context
import android.os.Bundle
import com.onelifestack.core.handover.Handover
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The wellbeing app's sync switch reaches this app at once ([Handover.SYNC]), so the "no longer reaches your account"
 * block clears when sync is turned on there, not at the next reminder check (~15 min).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HandoverSyncTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val mark = HandedOver(app.getSharedPreferences(HandedOver.FILE, Context.MODE_PRIVATE)) { true }
    private lateinit var provider: HandoverProvider

    @Before fun setUp() {
        HandoverProvider.sourceForTest = HandoverAnswers(
            handedOver = mark::active,
            self = { "phone-1" },
            onboarded = { true },
            store = { error("the database is not opened for a sync change") },
            mark = mark::mark,
            syncOn = { true },
            wellbeingSync = mark::wellbeingSync,
        )
        provider = Robolectric.setupContentProvider(HandoverProvider::class.java, Handover.AUTHORITY)
    }

    @After fun tearDown() {
        HandoverProvider.sourceForTest = null
    }

    private fun said(on: Boolean): Bundle? = provider.call(Handover.SYNC, null, Bundle().apply { putBoolean(Handover.WELLBEING_SYNC, on) })

    @Test fun turningSyncOnInWellbeingClearsTheGapAtOnce() {
        mark.mark()
        mark.wellbeingSync(false) // as the import said
        assertTrue(mark.syncGap { true })
        assertEquals(true, said(true)?.getBoolean(Handover.OK))
        assertFalse("cleared without waiting for the next STATE", mark.syncGap { true })
        said(false)
        assertTrue("and back when it is turned off again", mark.syncGap { true })
    }

    @Test fun aSyncCallWithoutTheValueChangesNothing() {
        mark.wellbeingSync(false)
        provider.call(Handover.SYNC, null, null)
        assertTrue(mark.syncGap { true })
    }

    @Test fun noGapWhileThisAppIsNotSyncing() {
        mark.wellbeingSync(false)
        assertFalse(mark.syncGap { false })
    }
}
