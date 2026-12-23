package net.ramadas.aiglances.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.core.graphics.ColorUtils
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetTheme

/**
 * A color for a remote view. A [Resource] is resolved by the launcher, so it follows dark mode and the wallpaper's
 * dynamic colors at once, without an update from the app.
 */
sealed interface WidgetColor {
    data class Resource(@param:ColorRes val id: Int) : WidgetColor
    data class Fixed(val value: Int) : WidgetColor

    /** Calls a remotable method that takes a color, such as setTextColor. */
    fun set(views: RemoteViews, viewId: Int, method: String) = when (this) {
        is Resource -> views.setColor(viewId, method, id)
        is Fixed -> views.setInt(viewId, method, value)
    }

    /** Calls a remotable method that takes a color list, such as setProgressTintList. */
    fun setList(views: RemoteViews, viewId: Int, method: String) = when (this) {
        is Resource -> views.setColorStateList(viewId, method, id)
        is Fixed -> views.setColorStateList(viewId, method, ColorStateList.valueOf(value))
    }

    fun resolve(context: Context): Int = when (this) {
        is Resource -> context.getColor(id)
        is Fixed -> value
    }
}

class WidgetPalette private constructor(
    val fill: WidgetColor,
    val text: WidgetColor,
    val textSecondary: WidgetColor,
    val accent: WidgetColor,
    val track: WidgetColor,
    val onTrack: WidgetColor,
    val high: WidgetColor,
    val critical: WidgetColor,
) {
    fun level(percent: Double): WidgetColor = when {
        percent >= CRITICAL -> critical
        percent >= HIGH -> high
        else -> accent
    }

    companion object {
        const val HIGH = 80.0
        const val CRITICAL = 95.0

        fun of(config: WidgetConfig): WidgetPalette {
            config.background?.let { return custom(it) }
            fun color(@ColorRes id: Int) = WidgetColor.Resource(id)
            return when (config.theme) {
                WidgetTheme.MATERIAL -> WidgetPalette(
                    color(R.color.material_fill), color(R.color.material_text), color(R.color.material_text_secondary),
                    color(R.color.material_accent), color(R.color.material_track), color(R.color.material_on_track),
                    color(R.color.usage_high), color(R.color.usage_critical),
                )
                WidgetTheme.GLASS -> WidgetPalette(
                    color(R.color.glass_fill), color(R.color.glass_text), color(R.color.glass_text_secondary),
                    color(R.color.glass_accent), color(R.color.glass_track), color(R.color.glass_text),
                    color(R.color.usage_high), color(R.color.usage_critical),
                )
            }
        }

        /** Labels in black or white, whichever reads better on the chosen background. */
        private fun custom(background: Int): WidgetPalette {
            val fill = ColorUtils.setAlphaComponent(background, 255)
            val dark = ColorUtils.calculateContrast(Color.WHITE, fill) >= ColorUtils.calculateContrast(Color.BLACK, fill)
            val text = if (dark) Color.WHITE else Color.BLACK
            fun color(value: Int) = WidgetColor.Fixed(value)
            return WidgetPalette(
                fill = color(fill),
                text = color(text),
                textSecondary = color(ColorUtils.setAlphaComponent(text, 217)),
                accent = color(text),
                track = color(ColorUtils.setAlphaComponent(text, 56)),
                onTrack = color(text),
                high = color(if (dark) 0xFFFFC285.toInt() else 0xFF6B3600.toInt()),
                critical = color(if (dark) 0xFFFFB4AB.toInt() else 0xFF8C0009.toInt()),
            )
        }

        /**
         * The lowest contrast the text can have over any wallpaper. The wallpaper shows through the background, so
         * black and white ones are the extremes.
         */
        fun worstContrast(context: Context, config: WidgetConfig): Double {
            val palette = of(config)
            val alpha = 255 * (100 - config.effectiveTransparency) / 100
            val fill = ColorUtils.setAlphaComponent(palette.fill.resolve(context), alpha)
            val text = palette.text.resolve(context)
            return listOf(Color.BLACK, Color.WHITE)
                .minOf { ColorUtils.calculateContrast(text, ColorUtils.compositeColors(fill, it)) }
        }
    }
}
