package com.onelifestack.wellbeing.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** What the app runs on, and what it calls it: "phone", "tablet" (from Android's own 600 dp line) or "TV". */
object Device {
    const val TABLET_DP = 600

    /** Set by the activity before its first frame, and again when the configuration changes (a foldable opening). */
    @Volatile
    var word: String = "phone"
        private set

    /**
     * A TV: driven with a remote, shows no notifications (so no reminders here) and has no browser to sign in with.
     */
    val tv: Boolean get() = word == TV

    fun measure(smallestWidthDp: Int, tv: Boolean = false) {
        word = wordFor(smallestWidthDp, tv)
    }

    fun wordFor(smallestWidthDp: Int, tv: Boolean = false) = if (tv) TV else if (smallestWidthDp >= TABLET_DP) "tablet" else "phone"

    fun isTv(context: Context) = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    private const val TV = "TV"
}

/**
 * How a window is laid out. A phone, upright or on its side, keeps the bottom bar and one column; a window with room
 * gets its tabs on a rail at the side, and two columns where each is still about as wide as a phone.
 */
data class Frame(val rail: Boolean, val twoPane: Boolean) {
    companion object {
        const val RAIL_WIDTH = 80
        private const val RAIL_FROM = 600
        /** A phone on its side is wide but this short: its bottom bar stays. */
        private const val RAIL_HEIGHT_FROM = 480
        private const val TWO_PANE_FROM = 760

        fun of(widthDp: Float, heightDp: Float): Frame {
            val rail = widthDp >= RAIL_FROM && heightDp >= RAIL_HEIGHT_FROM
            return Frame(rail, rail && widthDp - RAIL_WIDTH >= TWO_PANE_FROM)
        }
    }
}

/** True where [TwoPane] puts its parts side by side. */
internal val LocalTwoPane = compositionLocalOf { false }

/** Two parts of a [Page]: side by side where there is room, else one under the other (as on a phone). */
@Composable
internal fun ColumnScope.TwoPane(first: @Composable ColumnScope.() -> Unit, second: @Composable ColumnScope.() -> Unit) {
    if (!LocalTwoPane.current) {
        first()
        second()
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp), content = first)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp), content = second)
    }
}
