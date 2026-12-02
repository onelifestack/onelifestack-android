package com.onelifestack.android.ui

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue #17, PR #18 review follow-up 3: the copied recovery code leaves the clipboard after 60 s. */
class ClipboardGuardTest {
    private class FakeClip(var value: String?) : ClipboardGuard.Clip {
        var clears = 0
        override fun text() = value
        override fun clear() { clears++; value = null }
    }

    @Test fun theCodeIsClearedSixtySecondsAfterTheCopy() {
        val scope = TestScope()
        val clip = FakeClip("AAAA-BBBB")
        ClipboardGuard(clip, scope).copied("AAAA-BBBB")
        scope.advanceTimeBy(59_999)
        scope.runCurrent()
        assertEquals("AAAA-BBBB", clip.value)
        scope.advanceTimeBy(2)
        scope.runCurrent()
        assertEquals(null, clip.value)
        assertEquals(1, clip.clears)
    }

    @Test fun somethingElseCopiedSinceIsLeftAlone() {
        val scope = TestScope()
        val clip = FakeClip("AAAA-BBBB")
        ClipboardGuard(clip, scope).copied("AAAA-BBBB")
        clip.value = "a shopping list"
        scope.advanceTimeBy(61_000)
        scope.runCurrent()
        assertEquals("a shopping list", clip.value)
        assertEquals(0, clip.clears)
    }

    @Test fun theNoteSaysItIsClearedAndBelowAndroid13ThatOtherAppsMaySeeIt() {
        val new = ClipboardGuard.note(33)
        val old = ClipboardGuard.note(32)
        assertTrue(new, new.contains("cleared from the clipboard in 60 seconds"))
        assertFalse(new, new.contains("other apps"))
        assertTrue(old, old.contains("cleared from the clipboard in 60 seconds"))
        assertTrue(old, old.contains("other apps"))
    }
}
