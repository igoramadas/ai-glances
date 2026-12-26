package net.ramadas.aiglances

import kotlinx.serialization.json.Json
import net.ramadas.aiglances.data.AvatarStyle
import net.ramadas.aiglances.data.BarColorMode
import net.ramadas.aiglances.data.BorderStyle
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.widget.WidgetColor
import net.ramadas.aiglances.widget.WidgetPalette
import org.junit.Assert.assertEquals
import org.junit.Test

class WidgetPaletteTest {
    private val provider = ProviderId.CLAUDE
    private val config = WidgetConfig(WidgetKind.LIST)
    private val palette = WidgetPalette.of(config)

    @Test
    fun `widget appearance settings default to the existing border and logo`() {
        val saved = Json.decodeFromString<WidgetConfig>("""{"kind":"LIST"}""")
        assertEquals(BorderStyle.DEFAULT, saved.borderStyle)
        assertEquals(AvatarStyle.LOGO, saved.avatarStyle)
        for (border in listOf(BorderStyle.BLACK, BorderStyle.NONE)) {
            val edited = saved.copy(borderStyle = border, avatarStyle = AvatarStyle.INITIALS)
            assertEquals(edited, Json.decodeFromString<WidgetConfig>(Json.encodeToString(edited)))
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
        val custom = config.copy(providerColors = mapOf(provider to 0x123456))
        val static = custom.copy(barColorMode = BarColorMode.PROVIDER)
        val other = ProviderId.CHATGPT
        assertEquals(WidgetColor.Fixed(0xFF123456.toInt()), palette.barColor(0.0, provider, static))
        assertEquals(WidgetColor.Fixed(0xFF123456.toInt()), palette.barColor(100.0, provider, static))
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
}
