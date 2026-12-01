package com.onelifestack.android.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** The app's colours: the sprout's greens on warm neutrals, light and dark (text on each pair is AA or better). */
object Theme {
    private val light = lightColorScheme(
        primary = Color(0xFF2E6B4F),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFCDEBD9),
        onPrimaryContainer = Color(0xFF0B2E1E),
        secondary = Color(0xFF55624F),
        secondaryContainer = Color(0xFFF3E6CF),
        onSecondaryContainer = Color(0xFF3A2E12),
        background = Color(0xFFFBF8F3),
        onBackground = Color(0xFF1D1B18),
        surface = Color(0xFFFBF8F3),
        onSurface = Color(0xFF1D1B18),
        surfaceVariant = Color(0xFFE9E3D9),
        onSurfaceVariant = Color(0xFF4A453D),
        surfaceContainerLow = Color(0xFFF4EFE7),
        surfaceContainer = Color(0xFFEFE9E0),
        surfaceContainerHigh = Color(0xFFE9E3D9),
        surfaceContainerHighest = Color(0xFFE3DDD3),
        outline = Color(0xFF7B756B),
        error = Color(0xFFB3261E),
    )

    private val dark = darkColorScheme(
        primary = Color(0xFF8FD6B0),
        onPrimary = Color(0xFF00381F),
        primaryContainer = Color(0xFF1E5139),
        onPrimaryContainer = Color(0xFFCDEBD9),
        secondary = Color(0xFFBCCBB3),
        secondaryContainer = Color(0xFF4A3F26),
        onSecondaryContainer = Color(0xFFF3E6CF),
        background = Color(0xFF151412),
        onBackground = Color(0xFFE8E2D9),
        surface = Color(0xFF151412),
        onSurface = Color(0xFFE8E2D9),
        surfaceVariant = Color(0xFF3A362F),
        onSurfaceVariant = Color(0xFFCDC6BB),
        surfaceContainerLow = Color(0xFF1E1C19),
        surfaceContainer = Color(0xFF23211D),
        surfaceContainerHigh = Color(0xFF2D2A25),
        surfaceContainerHighest = Color(0xFF38342E),
        outline = Color(0xFF969085),
        error = Color(0xFFF2B8B5),
    )

    fun colors(darkTheme: Boolean): ColorScheme = if (darkTheme) dark else light
}
