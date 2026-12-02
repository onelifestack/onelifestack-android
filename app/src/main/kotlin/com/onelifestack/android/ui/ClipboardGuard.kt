package com.onelifestack.android.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The recovery code on the clipboard (PR #18 review follow-up 3): [CLEAR_AFTER_MS] after a copy, the clipboard is
 * cleared if it still holds that code. Something copied since is left alone. If the app may not read the clipboard
 * then (Android 10+ allows it only while the app is in front), nothing is cleared: the note said to clear it.
 */
class ClipboardGuard(private val clip: Clip, private val scope: CoroutineScope) {
    interface Clip {
        /** The clipboard's text, or null when it holds none or this app may not read it now. */
        fun text(): String?
        fun clear()
    }

    private var pending: Job? = null

    /** [code] was just copied: a newer copy restarts the 60 seconds. */
    fun copied(code: String) {
        pending?.cancel()
        pending = scope.launch {
            delay(CLEAR_AFTER_MS)
            if (runCatching { clip.text() }.getOrNull() == code) runCatching { clip.clear() }
        }
    }

    companion object {
        const val CLEAR_AFTER_MS = 60_000L

        /** Below Android 13 a copy can't be marked sensitive, so its preview and other apps may see it. */
        fun note(sdk: Int): String =
            "Copied. Paste it somewhere safe; it's cleared from the clipboard in 60 seconds." +
                if (sdk < 33) " Until then, other apps may be able to see it." else ""
    }
}
