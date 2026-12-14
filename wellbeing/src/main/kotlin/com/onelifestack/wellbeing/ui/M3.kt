package com.onelifestack.wellbeing.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.onelifestack.wellbeing.usage.ScreenTimeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The Material 3 pieces of the redesign (the design's Main board: cards 16 dp, chips 8 dp, pill buttons, tonal tiles).

/** A card's colours, from the scheme's roles. */
internal enum class Tone { PRIMARY, LOW, OUTLINED, TERTIARY, ERROR }

@Composable
internal fun Panel(
    tone: Tone = Tone.LOW,
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val (bg, fg) = when (tone) {
        Tone.PRIMARY -> c.primaryContainer to c.onPrimaryContainer
        Tone.LOW -> c.surfaceContainerLow to c.onSurface
        Tone.OUTLINED -> c.surfaceContainerLowest to c.onSurface
        Tone.TERTIARY -> c.tertiaryContainer to c.onTertiaryContainer
        Tone.ERROR -> c.errorContainer to c.onErrorContainer
    }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides fg) {
        Column(
            modifier.fillMaxWidth().clip(shape).background(bg)
                .let { if (tone == Tone.OUTLINED) it.border(1.dp, c.outlineVariant, shape) else it }
                .padding(padding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** The screen's title (title-large, 22 sp) with an optional trailing action. */
@Composable
internal fun ScreenTitle(text: String, trailing: @Composable (() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
    trailing?.invoke()
}

/** A group's heading in primary (label-large). */
@Composable
internal fun SubHead(text: String) =
    Text(text, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

/** A round tile holding an icon, a letter or an emoji. */
@Composable
internal fun Tile(
    container: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    corner: Dp = size / 2,
    content: @Composable () -> Unit,
) = Box(modifier.size(size).clip(RoundedCornerShape(corner)).background(container), contentAlignment = Alignment.Center) { content() }

@Composable
internal fun IconTile(icon: ImageVector, container: Color, tint: Color, size: Dp = 40.dp, corner: Dp = size / 2) =
    Tile(container, size = size, corner = corner) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.6f)) }

/**
 * An app's icon on a rounded tile, read off the main thread (PackageManager and drawing are slow); an app that isn't on
 * this phone (another device's) gets its first letter.
 */
@Composable
internal fun AppTile(appId: String, name: String, size: Dp = 40.dp) {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    val icon by produceState<ImageBitmap?>(null, appId, px) {
        value = withContext(Dispatchers.IO) {
            try {
                ScreenTimeService.get(context).appInfo.icon(appId, px)?.asImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
    }
    val shown = icon
    if (shown != null) {
        Image(shown, contentDescription = null, modifier = Modifier.size(size).clip(RoundedCornerShape(size / 3)))
    } else {
        Tile(MaterialTheme.colorScheme.secondaryContainer, size = size, corner = size / 3) {
            Text(
                name.firstOrNull()?.uppercase() ?: "?",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/** Usage as a thin bar: [fraction] of the width in primary on the highest surface. */
@Composable
internal fun UsageBar(fraction: Float, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(c.surfaceContainerHighest)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0.02f, 1f)).clip(RoundedCornerShape(4.dp)).background(c.primary))
    }
}

/**
 * One app (or other item) with its bar: [lead], then name over bar, then the time with an optional small line under
 * it ([note]). [onClick] makes the whole row one 48 dp-plus target.
 */
@Composable
internal fun UsageRow(
    name: String,
    time: String,
    fraction: Float,
    note: String? = null,
    onClick: (() -> Unit)? = null,
    lead: @Composable () -> Unit,
) = Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    lead()
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        UsageBar(fraction)
    }
    Column(horizontalAlignment = Alignment.End) {
        Text(time, style = MaterialTheme.typography.bodyMedium)
        note?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** A list row: lead tile, title over supporting text, a trailing slot. [onClick] null: not tappable. */
@Composable
internal fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    support: String? = null,
    titleColor: Color = Color.Unspecified,
    onClick: (() -> Unit)? = null,
    lead: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) = Row(
    modifier.fillMaxWidth().heightIn(min = 56.dp)
        .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
        .padding(horizontal = 8.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    lead?.invoke()
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor)
        support?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    trailing?.invoke()
}

/** Day / Week, Light / Dark / Same as phone: one choice of a few, the selected one carrying a check. */
@Composable
internal fun <T> Segmented(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onPick: (T) -> Unit) =
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(
                selected = value == selected,
                onClick = { onPick(value) },
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp),
            ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge) }
        }
    }

/** A small count or label badge ("Done 3", "×3 water"). */
@Composable
internal fun Badge(text: String) = Text(
    text,
    Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 10.dp, vertical = 4.dp),
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurface,
)

/**
 * Columns for [values] (the last days, today last): today in primary, the others in a soft tone of it. [soft] is the
 * colour of the others (on a primaryContainer card the scheme's primary at a lower alpha).
 */
@Composable
internal fun MiniColumns(values: List<Double>, soft: Color, strong: Color, modifier: Modifier = Modifier, height: Dp = 48.dp, description: String) {
    val max = values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    Row(
        modifier.fillMaxWidth().height(height).semantics { contentDescription = description },
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        values.forEachIndexed { i, v ->
            Box(
                Modifier.weight(1f).height((height * (v / max).toFloat()).coerceAtLeast(6.dp))
                    .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                    .background(if (i == values.lastIndex) strong else soft),
            )
        }
    }
}

internal val CardGap = 12.dp
internal val Circle = CircleShape
