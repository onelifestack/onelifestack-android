package com.onelifestack.wellbeing.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Classic: white and blue, a blue accent; light and dark follow the system. Text on each pair is WCAG AA or better
 * (blue #1A56DB on white 6.0:1; #8AB4F8 on #0F1115 9.4:1).
 */
object Theme {
    private val light = lightColorScheme(
        primary = Color(0xFF1A56DB),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFDCE6FD),
        onPrimaryContainer = Color(0xFF0A2A6E),
        secondary = Color(0xFF4A5A78),
        secondaryContainer = Color(0xFFE6ECF8),
        onSecondaryContainer = Color(0xFF16233D),
        background = Color(0xFFFFFFFF),
        onBackground = Color(0xFF111827),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF111827),
        surfaceVariant = Color(0xFFE5EAF2),
        onSurfaceVariant = Color(0xFF3F4A5C),
        surfaceContainerLow = Color(0xFFF5F8FD),
        surfaceContainer = Color(0xFFEFF3FA),
        surfaceContainerHigh = Color(0xFFE8EEF8),
        surfaceContainerHighest = Color(0xFFE1E8F4),
        outline = Color(0xFF6B7588),
        error = Color(0xFFB3261E),
    )

    private val dark = darkColorScheme(
        primary = Color(0xFF8AB4F8),
        onPrimary = Color(0xFF062E6F),
        primaryContainer = Color(0xFF1C3F86),
        onPrimaryContainer = Color(0xFFDCE6FD),
        secondary = Color(0xFFB7C4DD),
        secondaryContainer = Color(0xFF2A3550),
        onSecondaryContainer = Color(0xFFDCE4F5),
        background = Color(0xFF0F1115),
        onBackground = Color(0xFFE4E8F0),
        surface = Color(0xFF0F1115),
        onSurface = Color(0xFFE4E8F0),
        surfaceVariant = Color(0xFF2C3341),
        onSurfaceVariant = Color(0xFFC3CAD8),
        surfaceContainerLow = Color(0xFF171A21),
        surfaceContainer = Color(0xFF1B1F27),
        surfaceContainerHigh = Color(0xFF232833),
        surfaceContainerHighest = Color(0xFF2C3240),
        outline = Color(0xFF8C95A6),
        error = Color(0xFFF2B8B5),
    )

    fun colors(darkTheme: Boolean): ColorScheme = if (darkTheme) dark else light
}
