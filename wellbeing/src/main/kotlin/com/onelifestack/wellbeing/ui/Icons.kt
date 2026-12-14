package com.onelifestack.wellbeing.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The few icons Material Symbols Rounded has that the icon library already in the build (material-icons-core) doesn't.
 * Hand-drawn on the 24 dp grid, so there is no new dependency (material-icons-extended would add several MB; this app
 * isn't minified).
 */
internal object OlsIcons {
    private fun icon(name: String, block: androidx.compose.ui.graphics.vector.ImageVector.Builder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    private val ink = SolidColor(Color.Black)

    val BarChart: ImageVector by lazy {
        icon("BarChart") {
            path(fill = ink) { moveTo(6.5f, 10f); lineTo(6.5f, 19f); arcTo(1f, 1f, 0f, false, false, 7.5f, 20f); lineTo(8.5f, 20f); arcTo(1f, 1f, 0f, false, false, 9.5f, 19f); lineTo(9.5f, 10f); arcTo(1f, 1f, 0f, false, false, 8.5f, 9f); lineTo(7.5f, 9f); arcTo(1f, 1f, 0f, false, false, 6.5f, 10f); close() }
            path(fill = ink) { moveTo(10.5f, 5f); lineTo(10.5f, 19f); arcTo(1f, 1f, 0f, false, false, 11.5f, 20f); lineTo(12.5f, 20f); arcTo(1f, 1f, 0f, false, false, 13.5f, 19f); lineTo(13.5f, 5f); arcTo(1f, 1f, 0f, false, false, 12.5f, 4f); lineTo(11.5f, 4f); arcTo(1f, 1f, 0f, false, false, 10.5f, 5f); close() }
            path(fill = ink) { moveTo(14.5f, 13f); lineTo(14.5f, 19f); arcTo(1f, 1f, 0f, false, false, 15.5f, 20f); lineTo(16.5f, 20f); arcTo(1f, 1f, 0f, false, false, 17.5f, 19f); lineTo(17.5f, 13f); arcTo(1f, 1f, 0f, false, false, 16.5f, 12f); lineTo(15.5f, 12f); arcTo(1f, 1f, 0f, false, false, 14.5f, 13f); close() }
        }
    }

    val Hourglass: ImageVector by lazy {
        icon("Hourglass") {
            path(fill = ink) {
                moveTo(6f, 3f); lineTo(18f, 3f); lineTo(18f, 7f); lineTo(14f, 12f); lineTo(18f, 17f); lineTo(18f, 21f)
                lineTo(6f, 21f); lineTo(6f, 17f); lineTo(10f, 12f); lineTo(6f, 7f); close()
            }
        }
    }

    val Moon: ImageVector by lazy {
        icon("Moon") {
            path(fill = ink) {
                moveTo(12f, 3f); curveToRelative(-4.97f, 0f, -9f, 4.03f, -9f, 9f); reflectiveCurveToRelative(4.03f, 9f, 9f, 9f)
                reflectiveCurveToRelative(9f, -4.03f, 9f, -9f); curveToRelative(0f, -0.46f, -0.04f, -0.92f, -0.1f, -1.36f)
                curveToRelative(-0.98f, 1.37f, -2.58f, 2.26f, -4.4f, 2.26f); curveToRelative(-2.98f, 0f, -5.4f, -2.42f, -5.4f, -5.4f)
                curveToRelative(0f, -1.81f, 0.89f, -3.42f, 2.26f, -4.4f); curveToRelative(-0.44f, -0.06f, -0.9f, -0.1f, -1.36f, -0.1f); close()
            }
        }
    }

    val Globe: ImageVector by lazy {
        icon("Globe") {
            path(stroke = ink, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(21f, 12f); arcTo(9f, 9f, 0f, true, true, 3f, 12f); arcTo(9f, 9f, 0f, true, true, 21f, 12f); close()
                moveTo(3.5f, 9f); lineTo(20.5f, 9f)
                moveTo(3.5f, 15f); lineTo(20.5f, 15f)
                moveTo(12f, 3f); curveTo(8f, 7f, 8f, 17f, 12f, 21f)
                moveTo(12f, 3f); curveTo(16f, 7f, 16f, 17f, 12f, 21f)
            }
        }
    }

    val Drop: ImageVector by lazy {
        icon("Drop") {
            path(stroke = ink, strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3f); curveTo(8.5f, 7.2f, 6f, 10.3f, 6f, 13.6f); arcTo(6f, 6f, 0f, false, false, 18f, 13.6f)
                curveTo(18f, 10.3f, 15.5f, 7.2f, 12f, 3f); close()
            }
        }
    }

    val Bolt: ImageVector by lazy {
        icon("Bolt") {
            path(stroke = ink, strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(13f, 2.5f); lineTo(5f, 13.5f); lineTo(11f, 13.5f); lineTo(10f, 21.5f); lineTo(19f, 10f); lineTo(12.5f, 10f); close()
            }
        }
    }

    val TrendDown: ImageVector by lazy {
        icon("TrendDown") {
            path(fill = ink) {
                moveTo(16f, 18f); lineToRelative(2.29f, -2.29f); lineToRelative(-4.88f, -4.88f); lineToRelative(-4f, 4f); lineTo(2f, 7.41f)
                lineTo(3.41f, 6f); lineToRelative(6f, 6f); lineToRelative(4f, -4f); lineToRelative(6.3f, 6.29f); lineTo(22f, 12f); verticalLineToRelative(6f); close()
            }
        }
    }

    val TrendUp: ImageVector by lazy {
        icon("TrendUp") {
            path(fill = ink) {
                moveTo(16f, 6f); lineToRelative(2.29f, 2.29f); lineToRelative(-4.88f, 4.88f); lineToRelative(-4f, -4f); lineTo(2f, 16.59f)
                lineTo(3.41f, 18f); lineToRelative(6f, -6f); lineToRelative(4f, 4f); lineToRelative(6.3f, -6.29f); lineTo(22f, 12f); verticalLineTo(6f); close()
            }
        }
    }

    val OpenInNew: ImageVector by lazy {
        icon("OpenInNew") {
            path(stroke = ink, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f)
                moveTo(20f, 4f); lineTo(11f, 13f)
                moveTo(18f, 14f); lineTo(18f, 18f); arcTo(2f, 2f, 0f, false, true, 16f, 20f); lineTo(6f, 20f); arcTo(2f, 2f, 0f, false, true, 4f, 18f)
                lineTo(4f, 8f); arcTo(2f, 2f, 0f, false, true, 6f, 6f); lineTo(10f, 6f)
            }
        }
    }

    val Eye: ImageVector by lazy {
        icon("Eye") {
            path(stroke = ink, strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(2f, 12f); curveTo(5f, 6.5f, 19f, 6.5f, 22f, 12f); curveTo(19f, 17.5f, 5f, 17.5f, 2f, 12f); close()
                moveTo(15f, 12f); arcTo(3f, 3f, 0f, true, true, 9f, 12f); arcTo(3f, 3f, 0f, true, true, 15f, 12f); close()
            }
        }
    }
}
