package net.ramadas.aiglances.widget

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.luminance
import androidx.core.graphics.ColorUtils
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.BarColorMode
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.Providers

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
    private val low: WidgetColor,
    private val medium: WidgetColor,
    val track: WidgetColor,
    val onTrack: WidgetColor,
    val high: WidgetColor,
    val critical: WidgetColor,
) {
    fun barColor(percent: Double, provider: ProviderId, config: WidgetConfig): WidgetColor = when {
        config.barColorMode == BarColorMode.PROVIDER -> {
            val color = (config.providerColors[provider] ?: Providers[provider].defaultColor) or 0xFF000000.toInt()
            val minimum = if (config.kind == WidgetKind.SQUARE && config.style == SquareStyle.NUMBER) 4.5 else 3.0
            if (fill is WidgetColor.Fixed && opaqueContrast(color, fill.value) < minimum) text else WidgetColor.Fixed(color)
        }
        percent >= 90 -> critical
        percent >= 75 -> high
        percent >= 50 -> medium
        else -> low
    }

    companion object {
        const val HIGH = 80.0
        const val CRITICAL = 95.0

        private fun opaqueContrast(first: Int, second: Int): Double {
            val a = ComposeColor(first).luminance().toDouble()
            val b = ComposeColor(second).luminance().toDouble()
            return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
        }

        fun of(config: WidgetConfig): WidgetPalette {
            config.background?.let { return custom(it) }
            fun color(@ColorRes id: Int) = WidgetColor.Resource(id)
            return when (config.theme) {
                WidgetTheme.MATERIAL -> WidgetPalette(
                    color(R.color.material_fill), color(R.color.material_text), color(R.color.material_text_secondary),
                    color(R.color.usage_low), color(R.color.usage_medium),
                    color(R.color.material_track), color(R.color.material_on_track),
                    color(R.color.usage_high), color(R.color.usage_critical),
                )
                WidgetTheme.GLASS -> WidgetPalette(
                    color(R.color.glass_fill), color(R.color.glass_text), color(R.color.glass_text_secondary),
                    color(R.color.usage_low), color(R.color.usage_medium),
                    color(R.color.glass_track), color(R.color.glass_text),
                    color(R.color.usage_high), color(R.color.usage_critical),
                )
            }
        }

        /** Labels in black or white, whichever reads better on the chosen background. */
        private fun custom(background: Int): WidgetPalette {
            val fill = ColorUtils.setAlphaComponent(background, 255)
            val dark = opaqueContrast(Color.WHITE, fill) >= opaqueContrast(Color.BLACK, fill)
            val text = if (dark) Color.WHITE else Color.BLACK
            fun color(value: Int) = WidgetColor.Fixed(value)
            fun readable(rgb: Int): WidgetColor {
                val base = rgb or 0xFF000000.toInt()
                var candidate = base
                for (step in 1..10) {
                    if (opaqueContrast(candidate, fill) >= 4.5) break
                    candidate = ColorUtils.blendARGB(base, text, step / 10f)
                }
                return color(candidate)
            }
            return WidgetPalette(
                fill = color(fill),
                text = color(text),
                textSecondary = color(ColorUtils.setAlphaComponent(text, 217)),
                low = readable(if (dark) 0x91D9A2 else 0x237244),
                medium = readable(if (dark) 0xEBD16F else 0x775B00),
                track = color(ColorUtils.setAlphaComponent(text, 56)),
                onTrack = color(text),
                high = readable(if (dark) 0xFFC285 else 0x8A4600),
                critical = readable(if (dark) 0xFFB4AB else 0xB3151C),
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
