package net.ramadas.aiglances.widget

import android.app.PendingIntent
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextPaint
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.AvatarStyle
import net.ramadas.aiglances.data.BorderStyle
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.ui.Formats
import kotlin.math.min
import kotlin.math.roundToInt

/** What taps do. The preview in the app has none. */
class WidgetActions(val open: PendingIntent, val refresh: PendingIntent)

/**
 * Draws a widget for one exact size as native views. The app's previews apply the same views, so what the editor shows
 * is what the launcher gets.
 */
class WidgetRenderer(private val context: Context, now: Long = System.currentTimeMillis()) {
    private val formats = Formats(context, now)
    private val paint = TextPaint()
    private val mediumFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun render(
        config: WidgetConfig,
        content: List<ProviderContent>,
        size: SizeF,
        refreshing: Boolean = false,
        actions: WidgetActions? = null,
        /** False when the launcher may stretch the result, as in its dialog for a new widget. */
        exactSize: Boolean = true,
    ): RemoteViews {
        val palette = WidgetPalette.of(config)
        val layout = when (config.kind) {
            WidgetKind.SQUARE -> R.layout.widget_square
            WidgetKind.BAR -> R.layout.widget_bar
            WidgetKind.LIST -> R.layout.widget_list
        }
        val views = RemoteViews(context.packageName, layout)
        views.background(config, palette, size, exactSize)
        views.refreshButton(palette, refreshing, visible = content.isNotEmpty())
        when (config.kind) {
            WidgetKind.SQUARE -> views.square(config, content.firstOrNull(), palette, size)
            WidgetKind.BAR -> views.bar(config, content.firstOrNull(), palette, size)
            WidgetKind.LIST -> views.list(config, content, palette, size)
        }
        actions?.let {
            views.setOnClickPendingIntent(android.R.id.background, it.open)
            views.setOnClickPendingIntent(R.id.refresh, it.refresh)
        }
        return views
    }

    private fun RemoteViews.background(config: WidgetConfig, palette: WidgetPalette, size: SizeF, exactSize: Boolean) {
        palette.fill.set(this, R.id.fill, "setColorFilter")
        setInt(R.id.fill, "setImageAlpha", 255 * (100 - config.effectiveTransparency) / 100)
        if (config.theme == WidgetTheme.GLASS) {
            val rim = config.borderStyle == BorderStyle.DEFAULT
            if (exactSize) {
                setImageViewBitmap(R.id.glass, glassOverlay(context.resources, size, rim))
                setInt(R.id.glass, "setColorFilter", Color.WHITE)
            } else {
                setImageViewResource(R.id.glass, if (rim) R.drawable.widget_glass else R.drawable.widget_glass_sheen)
            }
        }
        show(R.id.glass, config.theme == WidgetTheme.GLASS)
        show(R.id.border, config.borderStyle == BorderStyle.BLACK)
    }

    private fun RemoteViews.refreshButton(palette: WidgetPalette, refreshing: Boolean, visible: Boolean) {
        show(R.id.refresh, visible)
        show(R.id.refresh_icon, !refreshing)
        show(R.id.refresh_spinner, refreshing)
        palette.textSecondary.set(this, R.id.refresh_icon, "setColorFilter")
        palette.textSecondary.setList(this, R.id.refresh_spinner, "setIndeterminateTintList")
    }

    private fun RemoteViews.square(config: WidgetConfig, item: ProviderContent?, palette: WidgetPalette, size: SizeF) {
        val meter = item?.main
        val status = item?.let(formats::status)
        val small = size.height < SMALL_SQUARE || size.width < SMALL_SQUARE
        show(R.id.header, item != null && !small)
        if (small) show(R.id.refresh, false)
        if (item != null) {
            badge(item, palette, config)
            text(R.id.name, Providers[item.provider].name, palette.text)
            // Give the full name priority on narrow widgets.
            val room = size.width - 2 * PADDING - 19
            show(R.id.badge, BADGE + textWidth(Providers[item.provider].name, 14f, bold = true) <= room)
        }

        // Only a percentage can be drawn as a pie; a balance is always a number.
        val percent = meter?.percent
        val pie = percent != null && config.style == SquareStyle.PIE
        show(R.id.pie, pie)
        show(R.id.pie_track, pie)
        show(R.id.value, pie && !small)
        show(R.id.number, !pie)
        if (pie) {
            // What is left after the padding, the header with its margins, and the lines of text below the pie.
            val scale = context.resources.configuration.fontScale
            val used = 2 * PADDING + 8 + if (small) 18 * scale else 24 + (26 + 2 * 17) * scale
            val diameter = min(size.width - 2 * PADDING, size.height - used).coerceIn(24f, 220f)
            for (id in listOf(R.id.pie_track, R.id.pie)) {
                setViewLayoutWidth(id, diameter, TypedValue.COMPLEX_UNIT_DIP)
                setViewLayoutHeight(id, diameter, TypedValue.COMPLEX_UNIT_DIP)
            }
            setImageViewBitmap(R.id.pie, pieMask(context.resources, percent, diameter))
            palette.barColor(percent, item!!.provider, config).set(this, R.id.pie, "setColorFilter")
            palette.track.setList(this, R.id.pie_track, "setImageTintList")
            text(R.id.value, formats.value(meter), palette.text)
        } else {
            val number = meter?.let(formats::value) ?: if (item == null) "+" else "–"
            text(R.id.number, number, if (percent != null) palette.barColor(percent, item!!.provider, config) else palette.text)
        }

        val detail = when {
            item == null -> context.getString(R.string.choose_provider)
            status != null -> if (item.isDemo) context.getString(R.string.demo_and, status) else status
            pie && small -> label(item, meter, size.width - 2 * PADDING - 4, before = "${formats.value(meter)} ")
            else -> listOfNotNull(
                label(item, meter!!, size.width - 2 * PADDING - 4),
                listOfNotNull(formats.reset(meter), formats.resetDay(meter)).takeIf { config.showReset && !small }
                    ?.let { fitting(it, size.width - 2 * PADDING - 4) },
            ).joinToString("\n")
        }
        text(R.id.detail, detail, if (item?.needsAttention == true) palette.high else palette.textSecondary)
        setContentDescription(android.R.id.background, describe(item, detail))
    }

    private fun RemoteViews.bar(config: WidgetConfig, item: ProviderContent?, palette: WidgetPalette, size: SizeF) {
        removeAllViews(R.id.rows)
        if (item == null) {
            addView(R.id.rows, messageRow(context.getString(R.string.choose_provider), palette))
            return
        }
        val width = size.width - PADDING - TOUCH_TARGET
        // Room for a header and at least two limits; otherwise only the main one.
        val fits = ((size.height - 2 * BAR_PADDING - HEADER_HEIGHT) / rowHeight(hasBar = true)).toInt()
        val expanded = fits >= 2 && item.meters.size >= 2
        show(R.id.header, expanded)
        if (expanded) {
            badge(item, palette, config)
            val name = Providers[item.provider].name
            val title = if (item.isDemo) context.getString(R.string.name_demo, name) else name
            text(R.id.name, if (textWidth(title, 14f, bold = true) <= width - BADGE) title else name, palette.text)
            item.meters.take(fits).sortedBy { it.window }.forEach { meter ->
                addView(R.id.rows, meterRow(config, item, meter, palette, width, Row.LIMIT))
            }
        } else {
            val tall = size.height >= TALL_BAR * context.resources.configuration.fontScale
            addView(R.id.rows, meterRow(config, item, item.main, palette, width, if (tall) Row.TALL else Row.PROVIDER))
        }
        setContentDescription(android.R.id.background, describe(item, null))
    }

    private fun RemoteViews.list(
        config: WidgetConfig,
        content: List<ProviderContent>,
        palette: WidgetPalette,
        size: SizeF,
    ) {
        removeAllViews(R.id.rows)
        val compact = config.listStyle == ListStyle.COMPACT
        val width = size.width - 2 * PADDING
        var height = PADDING + FOOTER_HEIGHT
        val fits = content.takeWhile {
            height += if (compact) maxOf(COMPACT_BADGE_SIZE, 18f * context.resources.configuration.fontScale) + 4
                else rowHeight(hasBar = it.main?.percent != null)
            height <= size.height
        }.size.coerceAtLeast(1)
        content.take(fits).forEach {
            val row = if (compact) compactRow(config, it, palette, width)
                else meterRow(config, it, it.main, palette, width, Row.PROVIDER)
            addView(R.id.rows, row)
        }
        if (content.isEmpty()) addView(R.id.rows, messageRow(context.getString(R.string.choose_providers), palette))

        // The oldest reading, so that the time holds for every row.
        val updated = content.filter { it.status == Status.OK }.minOfOrNull { it.fetchedAt }?.let(formats::updated)
        val hidden = (content.size - fits).takeIf { it > 0 }?.let { context.getString(R.string.more_providers, it) }
        val demo = when {
            content.none { it.isDemo } -> null
            content.all { it.isDemo } -> R.string.demo
            else -> R.string.demo_partly
        }
        text(R.id.footer, listOfNotNull(demo?.let(context::getString), updated, hidden).joinToString(" · "), palette.textSecondary)
    }

    private enum class Row {
        /** The provider and its limit on one line over the bar. */
        PROVIDER,

        /** The provider over the bar, the limit below it. */
        TALL,

        /** Only the limit, for a widget that names the provider in its header. */
        LIMIT,
    }

    private fun meterRow(
        config: WidgetConfig,
        item: ProviderContent,
        meter: Meter?,
        palette: WidgetPalette,
        width: Float,
        style: Row,
    ) = RemoteViews(context.packageName, R.layout.widget_row).apply {
        val label = meter?.let(formats::label)
        val value = meter?.let(formats::value).orEmpty()
        val percent = meter?.percent
        val named = style != Row.LIMIT
        val below = style == Row.TALL && percent != null
        val title = if (named) Providers[item.provider].name else label.orEmpty()
        // What the line has left for the detail, next to the title, the value and the gaps.
        val space = width - textWidth(title, 14f, bold = true) - textWidth(value, 14f, bold = true) - GAPS
        val showBadge = named && space >= BADGE
        show(R.id.badge, showBadge)
        if (space < 0) {
            setViewLayoutWidth(
                R.id.row_name,
                (width - textWidth(value, 14f, bold = true) - GAPS).coerceAtLeast(0f),
                TypedValue.COMPLEX_UNIT_DIP,
            )
        }
        if (showBadge) badge(item, palette, config)
        text(R.id.row_name, title, palette.text)

        // A list says it once, in its footer.
        val demo = if (named && item.isDemo && config.kind == WidgetKind.BAR) context.getString(R.string.demo) else null
        val prefix = listOfNotNull(demo, label.takeIf { named }).joinToString(" · ").ifEmpty { null }
        val resets = if (config.showReset && meter != null) listOf(formats.reset(meter), formats.resetDay(meter)) else listOf()
        val details = formats.status(item)?.let { listOf(listOfNotNull(demo, it).joinToString(" · ")) }
            ?: ((resets + null).map { listOfNotNull(prefix, it).joinToString(" · ") } + listOfNotNull(demo))
        // The longest text that fits, so that nothing ends in dots halfway through a time.
        val room = if (below) width else space - if (showBadge) BADGE else 0f
        val detail = if (room > MIN_DETAIL) fitting(details, room).orEmpty() else ""
        val color = if (item.needsAttention) palette.high else palette.textSecondary
        text(R.id.row_detail, if (below) "" else detail, color)
        text(R.id.row_detail_below, detail, color)
        show(R.id.row_detail_below, below)
        text(R.id.row_value, value, palette.text)
        show(R.id.row_bar, percent != null)
        if (percent != null) progress(percent, palette.barColor(percent, item.provider, config), palette.track)
        setContentDescription(R.id.row, describe(item, details.first(), meter))
    }

    private fun compactRow(config: WidgetConfig, item: ProviderContent, palette: WidgetPalette, width: Float) =
        RemoteViews(context.packageName, R.layout.widget_row_compact).apply {
            badge(item, palette, config)
            val meter = item.main
            val percent = meter?.percent
            val status = formats.status(item)
            val value = meter?.takeIf { percent == null }?.let(formats::value)
            val statusOrValue = listOfNotNull(value, status).takeIf { it.isNotEmpty() }?.joinToString(" · ")
            val resetSlot = percent != null && statusOrValue == null && config.showReset
            val detail = if (resetSlot) meter?.let(formats::resetDuration) else statusOrValue
            if (resetSlot) {
                setViewLayoutWidth(R.id.row_detail, COMPACT_RESET_WIDTH, TypedValue.COMPLEX_UNIT_DIP)
                setViewVisibility(R.id.row_detail, if (detail == null) View.INVISIBLE else View.VISIBLE)
            } else {
                show(R.id.row_detail, detail != null)
                val barSpace = if (percent != null) COMPACT_WINDOW_WIDTH + 8f + 44f else 0f
                val room = (width - COMPACT_BADGE_SIZE - 16f - barSpace).coerceAtLeast(0f)
                if (detail != null && textWidth(detail, 12f) > room) {
                    setViewLayoutWidth(R.id.row_detail, room, TypedValue.COMPLEX_UNIT_DIP)
                }
            }
            if (detail != null) {
                text(R.id.row_detail, detail, if (item.needsAttention) palette.high else palette.textSecondary)
            }
            show(R.id.row_window, percent != null)
            setViewVisibility(R.id.row_bar, if (percent == null) View.INVISIBLE else View.VISIBLE)
            if (meter != null && percent != null) {
                text(R.id.row_window, formats.windowShort(meter.window), palette.textSecondary)
                progress(percent, palette.barColor(percent, item.provider, config), palette.track)
            }
            setContentDescription(R.id.row, describe(item, status, meter))
        }

    /** The name of the limit. In the demo it also says so, if need be without what the limit covers. */
    private fun label(item: ProviderContent, meter: Meter, room: Float, before: String = ""): String {
        val label = formats.label(meter)
        if (!item.isDemo) return before + label
        val texts = listOf(label, formats.window(meter.window)).map { before + context.getString(R.string.demo_and, it) }
        return fitting(texts, room, fallback = before + context.getString(R.string.demo))!!
    }

    /** The first of [texts], from long to short, that fits in [width]. */
    private fun fitting(texts: List<String>, width: Float, fallback: String? = texts.lastOrNull()): String? =
        texts.firstOrNull { textWidth(it, 12f) <= width } ?: fallback

    /** In dp, for text of [sp] in the system font. */
    private fun textWidth(text: String, sp: Float, bold: Boolean = false): Float {
        val metrics = context.resources.displayMetrics
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, metrics)
        paint.typeface = if (bold) mediumFont else Typeface.DEFAULT
        return paint.measureText(text) / metrics.density
    }

    private fun messageRow(message: String, palette: WidgetPalette) =
        RemoteViews(context.packageName, R.layout.widget_row).apply {
            show(R.id.badge, false)
            show(R.id.row_bar, false)
            text(R.id.row_name, message, palette.text)
            text(R.id.row_detail, "", palette.textSecondary)
            text(R.id.row_value, "", palette.text)
        }

    private fun RemoteViews.badge(item: ProviderContent, palette: WidgetPalette, config: WidgetConfig) {
        val info = Providers[item.provider]
        val logo = info.logo.takeIf { config.avatarStyle == AvatarStyle.LOGO }
        show(R.id.badge_logo, logo != null)
        show(R.id.badge_monogram, logo == null)
        if (logo != null) {
            val colors = palette.logoColors(item.provider, config)
            setImageViewResource(R.id.badge_logo, logo)
            colors.tint.set(this, R.id.badge_logo, "setColorFilter")
            colors.background.setList(this, R.id.badge, "setBackgroundTintList")
        } else {
            text(R.id.badge_monogram, info.monogram, palette.onTrack)
            palette.track.setList(this, R.id.badge, "setBackgroundTintList")
        }
    }

    private fun RemoteViews.progress(percent: Double, color: WidgetColor, track: WidgetColor) {
        setProgressBar(R.id.row_bar, SCALE, (percent * SCALE / 100).roundToInt().coerceIn(0, SCALE), false)
        color.setList(this, R.id.row_bar, "setProgressTintList")
        track.setList(this, R.id.row_bar, "setProgressBackgroundTintList")
    }

    private fun RemoteViews.text(id: Int, value: String, color: WidgetColor) {
        setTextViewText(id, value)
        color.set(this, id, "setTextColor")
    }

    private fun RemoteViews.show(id: Int, visible: Boolean) =
        setViewVisibility(id, if (visible) View.VISIBLE else View.GONE)

    private fun describe(item: ProviderContent?, detail: String?, meter: Meter? = item?.main): String = listOfNotNull(
        item?.let { Providers[it.provider].name },
        // Otherwise the detail says it.
        if (item?.isDemo == true && detail == null) context.getString(R.string.demo) else null,
        meter?.let(formats::label),
        meter?.let(formats::value),
        detail ?: item?.let(formats::status) ?: meter?.let(formats::reset),
    ).distinct().joinToString(", ")

    private val ProviderContent.needsAttention
        get() = status == Status.SIGN_IN || status == Status.FAILED || status == Status.NOT_CONNECTED

    /** Texts grow with the system font size; badges, bars and gaps don't. */
    private fun rowHeight(hasBar: Boolean): Float =
        maxOf(BADGE_SIZE, 19f * context.resources.configuration.fontScale) + 10 + if (hasBar) 14 else 0

    private companion object {
        const val SCALE = 1000
        const val PADDING = 14f
        const val BAR_PADDING = 4f
        const val BADGE_SIZE = 24f
        const val COMPACT_BADGE_SIZE = 22f

        /** The same as in the layout. "day" and "59m" fit up to a font size of 150%. */
        const val COMPACT_WINDOW_WIDTH = 27f
        const val COMPACT_RESET_WIDTH = 37f

        const val HEADER_HEIGHT = 24f
        const val FOOTER_HEIGHT = 28f
        const val SMALL_SQUARE = 120f
        const val TALL_BAR = 88f
        const val TOUCH_TARGET = 48f

        /** Around the detail, with a little spare because launchers round text widths up. */
        const val GAPS = 20f

        /** Less than this is only a few letters and dots. */
        const val MIN_DETAIL = 36f

        /** A badge and the gap after it. */
        const val BADGE = 32f
    }
}
