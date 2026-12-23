package net.ramadas.aiglances.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.providers.ProviderInfo
import net.ramadas.aiglances.widget.WidgetPalette

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = 4.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/** The shape of item [index] in a list of [count] cards that reads as one group. */
fun groupShape(index: Int, count: Int): RoundedCornerShape {
    val top = if (index == 0) 20.dp else 4.dp
    val bottom = if (index == count - 1) 20.dp else 4.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
fun Monogram(info: ProviderInfo, enabled: Boolean = true, size: Dp = 40.dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(size)
            .background(if (enabled) colors.primaryContainer else colors.surfaceContainerHighest, CircleShape)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            info.monogram,
            style = MaterialTheme.typography.titleSmall,
            color = if (enabled) colors.onPrimaryContainer else colors.onSurfaceVariant,
        )
    }
}

@Composable
fun ServerGlyph(connected: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(40.dp).background(if (connected) colors.primaryContainer else colors.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_server),
            contentDescription = null,
            tint = if (connected) colors.onPrimaryContainer else colors.onPrimary,
        )
    }
}

/** One limit in the app: its name, how much is used, a bar, and when it resets. */
@Composable
fun MeterRow(meter: Meter, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val formats = remember(meter) { Formats(context) }
    val reset = formats.reset(meter)
    val summary = listOfNotNull(formats.label(meter), formats.value(meter), reset).joinToString(", ")
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(formats.label(meter), style = MaterialTheme.typography.bodyMedium)
            Text(
                reset.orEmpty(),
                Modifier.weight(1f),
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(formats.value(meter), style = MaterialTheme.typography.titleSmall)
        }
        meter.percent?.let { percent ->
            LinearProgressIndicator(
                progress = { (percent / 100).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = levelColor(percent),
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }
}

@Composable
private fun levelColor(percent: Double): Color = when {
    percent >= WidgetPalette.CRITICAL -> colorResource(R.color.usage_critical)
    percent >= WidgetPalette.HIGH -> colorResource(R.color.usage_high)
    else -> MaterialTheme.colorScheme.primary
}

/** A small drawing of what a kind of widget looks like. */
@Composable
fun KindGlyph(kind: WidgetKind, modifier: Modifier = Modifier) {
    val fill = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val pane = MaterialTheme.colorScheme.surface
    Canvas(modifier.size(56.dp, 40.dp)) {
        val unit = size.height / 40f
        val radius = CornerRadius(8 * unit)
        fun pane(width: Float, height: Float): Offset {
            val origin = Offset((size.width - width) / 2, (size.height - height) / 2)
            drawRoundRect(pane, origin, Size(width, height), radius)
            return origin
        }

        fun bar(x: Float, y: Float, width: Float, share: Float) {
            val height = 5 * unit
            val round = CornerRadius(height / 2)
            val at = Offset(x, y)
            drawRoundRect(track, at, Size(width, height), round)
            drawRoundRect(fill, at, Size(width * share, height), round)
        }
        when (kind) {
            WidgetKind.SQUARE -> {
                val origin = pane(40 * unit, 40 * unit)
                val at = origin + Offset(9 * unit, 9 * unit)
                val circle = Size(22 * unit, 22 * unit)
                drawArc(track, 0f, 360f, true, at, circle)
                drawArc(fill, -90f, 245f, true, at, circle)
            }
            WidgetKind.BAR -> {
                val origin = pane(size.width, 22 * unit)
                bar(origin.x + 8 * unit, origin.y + 8.5f * unit, size.width - 16 * unit, 0.68f)
            }
            WidgetKind.LIST -> {
                val origin = pane(size.width, 40 * unit)
                listOf(0.4f, 0.85f, 0.6f).forEachIndexed { i, share ->
                    bar(origin.x + 8 * unit, origin.y + (8 + i * 9.5f) * unit, size.width - 16 * unit, share)
                }
            }
        }
    }
}

/** Why a provider can't be refreshed, or null. The server's own words come first: it knows what has to be fixed there. */
@Composable
fun problem(record: UsageRecord?, fromServer: Boolean): String? = record?.error?.let { error ->
    record.message ?: stringResource(if (fromServer) serverErrorText(error) else errorText(error))
}

/** Why the companion server itself gave no answer. */
fun serverErrorText(error: UsageError): Int = when (error) {
    UsageError.SIGN_IN -> R.string.server_error_sign_in
    UsageError.OFFLINE -> R.string.error_offline
    UsageError.INSECURE -> R.string.server_error_insecure
    UsageError.NO_ACCESS, UsageError.UNREADABLE -> R.string.server_error_unreadable
    UsageError.RATE_LIMITED, UsageError.UNAVAILABLE, UsageError.ON_SERVER -> R.string.server_error_unavailable
}

fun errorText(error: UsageError): Int = when (error) {
    UsageError.SIGN_IN -> R.string.error_sign_in
    UsageError.NO_ACCESS -> R.string.error_no_access
    UsageError.RATE_LIMITED -> R.string.error_rate_limited
    UsageError.OFFLINE -> R.string.error_offline
    UsageError.UNAVAILABLE, UsageError.ON_SERVER, UsageError.INSECURE -> R.string.error_unavailable
    UsageError.UNREADABLE -> R.string.error_unreadable
}

fun kindName(kind: WidgetKind): Int = when (kind) {
    WidgetKind.SQUARE -> R.string.widget_square
    WidgetKind.BAR -> R.string.widget_bar
    WidgetKind.LIST -> R.string.widget_list
}
