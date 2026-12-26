package net.ramadas.aiglances

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlinx.serialization.json.Json
import net.ramadas.aiglances.data.AvatarStyle
import net.ramadas.aiglances.data.BarColorMode
import net.ramadas.aiglances.data.BorderStyle
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.LogoColorMode
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.widget.WidgetColor
import net.ramadas.aiglances.widget.WidgetPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class WidgetPaletteTest {
    private val provider = ProviderId.CLAUDE
    private val config = WidgetConfig(WidgetKind.LIST)
    private val palette = WidgetPalette.of(config)

    @Test
    fun `widget appearance settings default to the existing border and logo`() {
        val saved = Json.decodeFromString<WidgetConfig>("""{"kind":"LIST"}""")
        assertEquals(BorderStyle.DEFAULT, saved.borderStyle)
        assertEquals(AvatarStyle.LOGO, saved.avatarStyle)
        assertEquals(LogoColorMode.MONOCHROME, saved.logoColorMode)
        for (border in listOf(BorderStyle.BLACK, BorderStyle.NONE)) {
            val edited = saved.copy(borderStyle = border, avatarStyle = AvatarStyle.INITIALS)
            assertEquals(edited, Json.decodeFromString<WidgetConfig>(Json.encodeToString(edited)))
        }
    }

    @Test
    fun `colored logos use the provider tint and preserve the setting when saved`() {
        val colored = config.copy(logoColorMode = LogoColorMode.COLORED)
        val custom = colored.copy(providerColors = mapOf(provider to 0x123456))
        assertEquals(colored, Json.decodeFromString<WidgetConfig>(Json.encodeToString(colored)))
        assertEquals(WidgetPalette.LogoColors(palette.onTrack, palette.track), palette.logoColors(provider, config))
        assertEquals(WidgetColor.Fixed(Providers[provider].defaultColor or 0xFF000000.toInt()), palette.logoColors(provider, colored).tint)
        assertEquals(WidgetColor.Fixed(0xFF123456.toInt()), palette.logoColors(provider, custom).tint)
    }

    @Test
    fun `colored logos contrast with their badge across widget backgrounds`() {
        for (theme in WidgetTheme.entries) for (background in listOf(null, 0x101014, 0xFFFFFF)) {
            val colored = config.copy(theme = theme, background = background, logoColorMode = LogoColorMode.COLORED)
            val colors = WidgetPalette.of(colored)
            for (id in ProviderId.entries) for (custom in listOf(null, 0x000000, 0xFFFFFF, 0xF2C14E)) {
                val settings = if (custom == null) colored else colored.copy(providerColors = mapOf(id to custom))
                val badge = colors.logoColors(id, settings)
                val tint = (badge.tint as WidgetColor.Fixed).value
                val behind = (badge.background as WidgetColor.Fixed).value
                assertTrue("$theme $background $id $custom", contrast(tint, Color(behind).luminance().toDouble()) >= 3.0)
            }
        }
    }

    @Test
    fun `usage colors change at each threshold`() {
        val colors = listOf(
            0.0 to R.color.usage_low,
            49.9 to R.color.usage_low,
            50.0 to R.color.usage_medium,
            74.9 to R.color.usage_medium,
            75.0 to R.color.usage_high,
            89.9 to R.color.usage_high,
            90.0 to R.color.usage_critical,
            120.0 to R.color.usage_critical,
        )
        colors.forEach { (percent, color) ->
            assertEquals(WidgetColor.Resource(color), palette.barColor(percent, provider, config))
        }
    }

    @Test
    fun `only provider mode uses the selected provider color`() {
        val custom = config.copy(providerColors = mapOf(provider to 0x2E7DD1))
        val static = custom.copy(barColorMode = BarColorMode.PROVIDER)
        val other = ProviderId.CHATGPT
        assertEquals(WidgetColor.Fixed(0xFF2E7DD1.toInt()), palette.barColor(0.0, provider, static))
        assertEquals(WidgetColor.Fixed(0xFF2E7DD1.toInt()), palette.barColor(100.0, provider, static))
        assertEquals(
            WidgetColor.Fixed(0xFF000000.toInt() or Providers[other].defaultColor),
            palette.barColor(100.0, other, static),
        )
        assertEquals(WidgetColor.Resource(R.color.usage_critical), palette.barColor(100.0, provider, custom))
    }

    @Test
    fun `older widgets keep default layout and usage colors`() {
        val saved = Json.decodeFromString<WidgetConfig>("""{"kind":"LIST"}""")
        assertEquals(ListStyle.DEFAULT, saved.listStyle)
        assertEquals(BarColorMode.USAGE, saved.barColorMode)
        assertEquals(emptyMap<ProviderId, Int>(), saved.providerColors)
        val edited = saved.copy(
            listStyle = ListStyle.COMPACT,
            barColorMode = BarColorMode.PROVIDER,
            providerColors = mapOf(provider to 0x123456),
        )
        assertEquals(edited, Json.decodeFromString<WidgetConfig>(Json.encodeToString(edited)))
    }

    @Test
    fun `matching provider colors fall back to readable text`() {
        val options = WidgetConfig(
            kind = WidgetKind.SQUARE,
            style = SquareStyle.NUMBER,
            background = 0x000000,
            barColorMode = BarColorMode.PROVIDER,
            providerColors = mapOf(provider to 0x000000, ProviderId.CHATGPT to 0xFFFF00),
        )
        val colors = WidgetPalette.of(options)
        assertEquals(WidgetColor.Fixed(0xFFFFFFFF.toInt()), colors.barColor(68.0, provider, options))
        assertEquals(WidgetColor.Fixed(0xFFFFFF00.toInt()), colors.barColor(68.0, ProviderId.CHATGPT, options))
    }

    @Test
    fun `square numbers require more contrast than the pie`() {
        val options = config.copy(
            kind = WidgetKind.SQUARE,
            background = 0x000000,
            barColorMode = BarColorMode.PROVIDER,
            providerColors = mapOf(provider to 0x666666),
        )
        val colors = WidgetPalette.of(options)
        assertEquals(WidgetColor.Fixed(0xFF666666.toInt()), colors.barColor(68.0, provider, options))
        assertEquals(
            WidgetColor.Fixed(0xFFFFFFFF.toInt()),
            colors.barColor(68.0, provider, options.copy(style = SquareStyle.NUMBER)),
        )
    }

    /** 3:1 is the accessibility minimum for shapes and 4.5:1 for text, for any wallpaper. */
    @Test
    fun `provider colors are readable by day and by night`() {
        // The lightness of Material's fill, 95 and 10, with the 0.2 it can be off. Glass always has the same fill.
        val fills = mapOf(
            WidgetTheme.MATERIAL to Pair(luminance(94.8), luminance(10.2)),
            WidgetTheme.GLASS to Pair(1.0, Color(0xFF101014).luminance().toDouble()),
        )
        val chosen = ProviderId.entries.map { it to Providers[it].defaultColor } +
            listOf(0xFFFFFF, 0x000000, 0x101014, 0xF2C14E, 0x8C2F4B).map { provider to it }
        for ((theme, fill) in fills) for (style in SquareStyle.entries) for ((id, rgb) in chosen) {
            val options = WidgetConfig(
                WidgetKind.SQUARE, style = style, theme = theme,
                barColorMode = BarColorMode.PROVIDER, providerColors = mapOf(id to rgb),
            )
            val minimum = if (style == SquareStyle.NUMBER) 4.5 else 3.0
            val name = "$theme $style $id ${rgb.toString(16)}"
            val own = 0xFF000000.toInt() or rgb
            val (day, night) = when (val color = WidgetPalette.of(options).barColor(68.0, id, options)) {
                is WidgetColor.Fixed -> color.value to color.value
                is WidgetColor.DayNight -> color.day to color.night
                // The theme's own text, when the provider's color reads well neither by day nor by night.
                is WidgetColor.Resource -> {
                    assertEquals(name, if (theme == WidgetTheme.GLASS) R.color.glass_text else R.color.material_text, color.id)
                    assertTrue(name, maxOf(contrast(own, fill.first), contrast(own, fill.second)) < minimum + 0.01)
                    continue
                }
            }
            assertTrue("$name by day", contrast(day, fill.first) >= minimum)
            assertTrue("$name by night", contrast(night, fill.second) >= minimum)
            // One side always keeps the provider's color.
            assertTrue(name, day == own || night == own)
        }
    }

    @Test
    fun `a dark provider color only gives way at night and a light one by day`() {
        fun color(theme: WidgetTheme, id: ProviderId, rgb: Int? = null): WidgetColor {
            val options = config.copy(
                theme = theme, barColorMode = BarColorMode.PROVIDER, providerColors = if (rgb == null) emptyMap() else mapOf(id to rgb),
            )
            return WidgetPalette.of(options).barColor(68.0, id, options)
        }
        fun dayNight(day: Long, night: Long) = WidgetColor.DayNight(day.toInt(), night.toInt())
        assertEquals(dayNight(0xFF544F5D, 0xFFFFFFFF), color(WidgetTheme.GLASS, ProviderId.OPENCODE_GO))
        assertEquals(dayNight(0xFF475065, 0xFFFFFFFF), color(WidgetTheme.GLASS, ProviderId.GROK))
        assertEquals(dayNight(0xFF475065, 0xFFF0F0F0), color(WidgetTheme.MATERIAL, ProviderId.GROK))
        assertEquals(dayNight(0xFF0B0B0F, 0xFFF2C14E), color(WidgetTheme.GLASS, provider, 0xF2C14E))
        assertEquals(dayNight(0xFF1C1C1C, 0xFFFFFFFF), color(WidgetTheme.MATERIAL, provider, 0xFFFFFF))
    }

    private fun luminance(lightness: Double) = ((lightness + 16) / 116).pow(3)

    private fun contrast(color: Int, luminance: Double): Double {
        val own = Color(color).luminance().toDouble()
        return (maxOf(own, luminance) + 0.05) / (minOf(own, luminance) + 0.05)
    }
}
