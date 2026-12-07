package com.onelifestack.android.handover

import com.onelifestack.android.sync.Own
import com.onelifestack.android.usage.LocalStore
import com.onelifestack.android.usage.MemoryLocalStore
import com.onelifestack.core.handover.Handover
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the main app answers the wellbeing app ([HandoverAnswers]), before and after the handover. */
class HandoverAnswersTest {
    private val me = "main-phone"
    private val t = 1_764_583_200_000L
    private val db = MemoryLocalStore().also { d -> d.tx { Own.hour(d, me, "com.a", t, 600, t) } }
    private var opened = 0
    private var handed = false
    private var marks = 0

    private var sync = true
    private val told = ArrayList<Boolean>()

    private fun answers(self: String? = me) = HandoverAnswers(
        handedOver = { handed },
        self = { self },
        onboarded = { true },
        store = { opened++; db as LocalStore },
        mark = { marks++; handed = true },
        syncOn = { sync },
        wellbeingSync = { told += it },
    )

    /** Review #2: the wellbeing app learns this app syncs this phone's screen time; this app learns whether it does. */
    @Test fun itSaysWhetherItSyncsAndKeepsWhatTheWellbeingAppSaysOfItsOwn() {
        val a = answers()
        assertTrue(a.state(wellbeingSyncOn = false).syncOn)
        sync = false
        assertFalse(a.state().syncOn)
        a.imported(wellbeingSyncOn = true)
        assertTrue("handed over, still said", answers().also { sync = true }.state().syncOn)
        assertEquals("only what it said: nothing for an ask without it", listOf(false, true), told)
    }

    @Test fun beforeTheHandoverItHasDataAndShowsItsReminders() {
        val s = answers().state()
        assertTrue(s.hasData)
        assertTrue(s.remindersOn)
        assertFalse(s.handedOver)
    }

    /**
     * Review #5: the wellbeing app's data cleared after the handover. It can only import again if the main app still
     * says it has data; asked on every reminder check, so no database is opened for it.
     */
    @Test fun afterTheHandoverItStillSaysItHasDataWithoutOpeningTheDatabase() {
        val a = answers()
        a.imported()
        assertEquals(1, marks)
        opened = 0
        val s = a.state()
        assertTrue("handed over", s.handedOver)
        assertTrue("its rows are still here: a wellbeing app that lost its own can import again", s.hasData)
        assertFalse(s.remindersOn)
        assertEquals(emptySet<String>(), s.reminderIds)
        assertEquals("no database read once handed over", 0, opened)
    }

    @Test fun signedOutThereIsNothingToHandOver() {
        handed = true
        val s = answers(self = null).state()
        assertFalse(s.hasData)
        assertTrue(s.handedOver)
        assertEquals(0, opened)
    }
}
