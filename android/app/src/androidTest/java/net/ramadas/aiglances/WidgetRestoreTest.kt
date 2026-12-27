package net.ramadas.aiglances

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.os.Parcelable
import android.util.SizeF
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.AvatarStyle
import net.ramadas.aiglances.data.BarColorMode
import net.ramadas.aiglances.data.BorderStyle
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.ui.Formats
import net.ramadas.aiglances.widget.ProviderContent
import net.ramadas.aiglances.widget.Status
import net.ramadas.aiglances.widget.WidgetPalette
import net.ramadas.aiglances.widget.WidgetRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetRestoreTest {
    private val app = ApplicationProvider.getApplicationContext<App>()

    /** Launchers save and restore the state of their views, for example when the colors change. */
    @Test
    fun everyBarKeepsItsOwnValueWhenTheLauncherRestarts() {
        val percents = mapOf(ProviderId.OPENCODE_GO to 68.0, ProviderId.ZAI to 87.0, ProviderId.COMMAND_CODE to 23.0)
        val content = percents.map { (id, percent) ->
            ProviderContent(id, Status.OK, listOf(Meter(UsageWindow.WEEKLY, percent)), System.currentTimeMillis())
        }
        val views = WidgetRenderer(app).render(
            WidgetConfig(WidgetKind.LIST, percents.keys.toList()), content, SizeF(330f, 220f),
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val saved = SparseArray<Parcelable>()
            FrameLayout(app).apply { addView(views.apply(app, this)) }.saveHierarchyState(saved)
            val restarted = FrameLayout(app).apply { addView(views.apply(app, this)) }
            restarted.restoreHierarchyState(saved)
            assertEquals(listOf(680, 870, 230), restarted.bars().map { it.progress })
        }
    }

    private fun View.bars(): List<ProgressBar> = when {
        this is ProgressBar && id == R.id.row_bar -> listOf(this)
        this is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).bars() }
        else -> emptyList()
    }

    /** The launcher applies the same views again when dark mode changes, without an update from the app. */
    @Test
    fun providerColorsStayReadableWhenDarkModeChanges() {
        val providers = ProviderId.entries
        val now = System.currentTimeMillis()
        val content = providers.map { ProviderContent(it, Status.OK, listOf(Meter(UsageWindow.WEEKLY, 68.0)), now) }
        val renderer = WidgetRenderer(app, now)
        val modes = listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES).map { night ->
            app.createConfigurationContext(Configuration(app.resources.configuration).apply {
                uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or night
            })
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for ((theme, fill) in listOf(WidgetTheme.MATERIAL to R.color.material_fill, WidgetTheme.GLASS to R.color.glass_fill)) {
                fun check(color: Int, context: Context, minimum: Double, name: String) {
                    val contrast = ColorUtils.calculateContrast(color, context.getColor(fill))
                    assertTrue("$name in $theme, night ${context.resources.configuration.isNightModeActive}: $contrast", contrast >= minimum)
                }
                for (style in ListStyle.entries) {
                    val list = renderer.render(
                        WidgetConfig(WidgetKind.LIST, providers, theme = theme, listStyle = style, barColorMode = BarColorMode.PROVIDER),
                        content, SizeF(330f, 900f),
                    )
                    for (context in modes) {
                        val bars = list.apply(context, FrameLayout(context)).bars()
                        assertEquals(providers.size, bars.size)
                        bars.forEachIndexed { index, bar ->
                            check(bar.progressTintList!!.defaultColor, context, 3.0, "${providers[index]} $style")
                        }
                    }
                }
                for (item in content) {
                    val config = WidgetConfig(WidgetKind.SQUARE, listOf(item.provider), theme = theme, barColorMode = BarColorMode.PROVIDER)
                    val number = renderer.render(config.copy(style = SquareStyle.NUMBER), listOf(item), SizeF(160f, 160f))
                    val pie = renderer.render(config, listOf(item), SizeF(160f, 160f))
                    val pieColor = WidgetPalette.of(config).barColor(68.0, item.provider, config)
                    for (context in modes) {
                        val text = number.apply(context, FrameLayout(context)).findViewById<TextView>(R.id.number)
                        check(text.currentTextColor, context, 4.5, "${item.provider} number")
                        val slice = pie.apply(context, FrameLayout(context)).findViewById<ImageView>(R.id.pie)
                        assertEquals(PorterDuffColorFilter(pieColor.resolve(context), PorterDuff.Mode.SRC_ATOP), slice.colorFilter)
                        check(pieColor.resolve(context), context, 3.0, "${item.provider} pie")
                    }
                }
            }
        }
    }

    @Test
    fun compactRowsShowAResetABalanceOrAnError() {
        val now = System.currentTimeMillis()
        val meter = Meter(UsageWindow.WEEKLY, 68.0, resetsAt = now + 60 * 60_000)
        val balance = Meter(UsageWindow.BALANCE, amount = Amount(12.4, "USD"))
        val content = listOf(
            ProviderContent(ProviderId.OPENCODE_GO, Status.OK, listOf(meter), now),
            ProviderContent(ProviderId.DEEPSEEK, Status.OK, listOf(balance), now),
            ProviderContent(ProviderId.CLAUDE, Status.FAILED, emptyList(), now),
        )
        val config = WidgetConfig(WidgetKind.LIST, content.map { it.provider }, listStyle = ListStyle.COMPACT)
        val renderer = WidgetRenderer(app, now)
        val formats = Formats(app, now)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            fun render(items: List<ProviderContent>, settings: WidgetConfig = config): ViewGroup {
                val parent = FrameLayout(app)
                return renderer.render(settings, items, SizeF(330f, 180f)).apply(app, parent).findViewById(R.id.rows)
            }
            val rows = render(content)
            assertEquals(3, rows.childCount)
            assertEquals(listOf(View.VISIBLE, View.INVISIBLE, View.INVISIBLE), rows.bars().map { it.visibility })
            assertEquals(680, rows.bars().first().progress)
            val details = (0 until rows.childCount).map { rows.getChildAt(it).findViewById<TextView>(R.id.row_detail).text.toString() }
            assertEquals(listOf(formats.resetDuration(meter), formats.value(balance), formats.status(content.last())), details)
            val windows = (0 until rows.childCount).map { rows.getChildAt(it).findViewById<TextView>(R.id.row_window) }
            assertEquals("wk", windows.first().text.toString())
            assertEquals(listOf(View.VISIBLE, View.GONE, View.GONE), windows.map { it.visibility })
            for (status in listOf(Status.STALE, Status.OFFLINE, Status.FAILED)) {
                val cached = content[1].copy(status = status)
                val detail = render(listOf(cached)).findViewById<TextView>(R.id.row_detail)
                assertEquals("${formats.value(balance)} · ${formats.status(cached)}", detail.text.toString())
            }
            assertEquals(View.VISIBLE, rows.getChildAt(0).findViewById<View>(R.id.badge_logo).visibility)
            assertEquals(View.GONE, rows.getChildAt(0).findViewById<View>(R.id.badge_monogram).visibility)
            val stale = render(listOf(content[0].copy(status = Status.STALE))).getChildAt(0)
            assertEquals("wk", stale.findViewById<TextView>(R.id.row_window).text.toString())
            assertEquals(formats.status(content[0].copy(status = Status.STALE)), stale.findViewById<TextView>(R.id.row_detail).text.toString())
            val empty = render(emptyList())
            assertEquals(app.getString(R.string.choose_providers), empty.findViewById<TextView>(R.id.row_name).text.toString())
        }
    }

    @Test
    fun widgetBadgesUseTheSelectedAvatarStyleInEveryLayout() {
        val provider = ProviderId.OPENCODE_GO
        val meters = listOf(Meter(UsageWindow.WEEKLY, 20.0), Meter(UsageWindow.FIVE_HOUR, 40.0))
        val content = listOf(ProviderContent(provider, Status.OK, meters, 0L))
        val configs = WidgetKind.entries.map { WidgetConfig(it, listOf(provider)) } +
            WidgetConfig(WidgetKind.LIST, listOf(provider), listStyle = ListStyle.COMPACT)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val parent = FrameLayout(app)
            val renderer = WidgetRenderer(app)
            for (config in configs) {
                fun render(style: AvatarStyle, height: Float): View {
                    val widget = renderer.render(config.copy(avatarStyle = style), content, SizeF(330f, height)).apply(app, parent)
                    return if (config.kind == WidgetKind.BAR && height < 180f) widget.findViewById(R.id.rows) else widget
                }
                val logos = render(AvatarStyle.LOGO, 180f)
                assertEquals(View.VISIBLE, logos.findViewById<View>(R.id.badge_logo).visibility)
                assertEquals(View.GONE, logos.findViewById<View>(R.id.badge_monogram).visibility)
                val initials = render(AvatarStyle.INITIALS, 180f)
                assertEquals(View.GONE, initials.findViewById<View>(R.id.badge_logo).visibility)
                val monogram = initials.findViewById<TextView>(R.id.badge_monogram)
                assertEquals(View.VISIBLE, monogram.visibility)
                assertEquals(Providers[provider].monogram, monogram.text.toString())
                if (config.kind == WidgetKind.BAR) {
                    val shortBar = render(AvatarStyle.INITIALS, 64f)
                    assertEquals(View.VISIBLE, shortBar.findViewById<View>(R.id.badge_monogram).visibility)
                    assertEquals(View.GONE, shortBar.findViewById<View>(R.id.badge_logo).visibility)
                }
            }
        }
    }

    @Test
    fun widgetBordersReplaceOrRemoveOnlyTheRim() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val parent = FrameLayout(app)
            val renderer = WidgetRenderer(app)
            val size = SizeF(160f, 160f)
            val side = px(size.width)
            fun draw(view: View): Bitmap {
                val exact = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY)
                view.measure(exact, exact)
                view.layout(0, 0, side, side)
                return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            }
            for (theme in WidgetTheme.entries) {
                for (exactSize in listOf(true, false)) {
                    fun render(style: BorderStyle): View {
                        val config = WidgetConfig(WidgetKind.SQUARE, theme = theme, borderStyle = style)
                        return renderer.render(config, emptyList(), size, exactSize = exactSize).apply(app, parent)
                    }
                    val standard = render(BorderStyle.DEFAULT)
                    val none = render(BorderStyle.NONE)
                    val black = render(BorderStyle.BLACK)
                    assertEquals(View.GONE, standard.findViewById<View>(R.id.border).visibility)
                    assertEquals(View.GONE, none.findViewById<View>(R.id.border).visibility)
                    val border = black.findViewById<View>(R.id.border)
                    assertEquals(View.VISIBLE, border.visibility)
                    val pixels = draw(border)
                    assertEquals(Color.BLACK, pixels.getPixel(side / 2, 0))
                    assertEquals(Color.TRANSPARENT, pixels.getPixel(0, 0))
                    assertEquals(Color.TRANSPARENT, pixels.getPixel(side / 2, side / 2))
                    val sheenView = none.findViewById<View>(R.id.glass)
                    if (theme == WidgetTheme.GLASS) {
                        val rim = draw(standard.findViewById(R.id.glass))
                        val sheen = draw(sheenView)
                        assertTrue(Color.alpha(rim.getPixel(side / 2, 0)) > Color.alpha(sheen.getPixel(side / 2, 0)))
                        assertTrue(Color.alpha(sheen.getPixel(side / 2, side / 4)) > 0)
                        assertTrue(sheen.sameAs(draw(black.findViewById(R.id.glass))))
                    } else {
                        assertEquals(View.GONE, sheenView.visibility)
                    }
                }
            }
            val reapplied = renderer.render(WidgetConfig(WidgetKind.SQUARE, theme = WidgetTheme.GLASS), emptyList(), size)
                .apply(app, parent)
            renderer.render(
                WidgetConfig(WidgetKind.SQUARE, theme = WidgetTheme.MATERIAL, borderStyle = BorderStyle.NONE),
                emptyList(),
                size,
            ).reapply(app, reapplied)
            assertEquals(View.GONE, reapplied.findViewById<View>(R.id.glass).visibility)
        }
    }

    @Test
    fun everyProviderLogoDrawsInAWidgetBadge() {
        val content = ProviderId.entries.map { id -> ProviderContent(id, Status.LOADING, emptyList(), 0L) }
        val config = WidgetConfig(WidgetKind.LIST, ProviderId.entries, listStyle = ListStyle.COMPACT)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val parent = FrameLayout(app)
            val rows = WidgetRenderer(app).render(config, content, SizeF(330f, 500f)).apply(app, parent)
                .findViewById<ViewGroup>(R.id.rows)
            assertEquals(content.size, rows.childCount)
            content.forEachIndexed { index, item ->
                val logo = rows.getChildAt(index).findViewById<ImageView>(R.id.badge_logo)
                assertTrue("${item.provider} logo failed to inflate", logo.drawable != null)
                val size = px(24f)
                logo.layout(0, 0, size, size)
                val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                logo.draw(Canvas(bitmap))
                assertTrue("${item.provider} logo drew no pixels", (0 until size).any { y ->
                    (0 until size).any { x -> bitmap.getPixel(x, y) != 0 }
                })
            }
        }
    }

    @Test
    fun compactResetFormatsMinutesHoursOrDays() {
        val now = 100_000L
        val formats = Formats(app, now)
        fun reset(millis: Long) = formats.resetDuration(Meter(UsageWindow.WEEKLY, resetsAt = now + millis))

        assertEquals("6d", reset(144 * 60 * 60_000L))
        assertEquals("1h", reset(60 * 60_000L))
        assertEquals("33m", reset(32 * 60_000L + 1))
        assertEquals("1m", reset(1))
        assertEquals(null, reset(0))
        assertEquals(null, reset(-1))
        assertEquals(null, formats.resetDuration(Meter(UsageWindow.WEEKLY)))
    }

    @Test
    fun quotaWindowsHaveShortLabels() {
        val formats = Formats(app)
        assertEquals(listOf("5h", "day", "wk", "mo", "bal"), UsageWindow.entries.map(formats::windowShort))
    }

    @Test
    fun compactRowsAlignTheBarThenTheRangeThenTheReset() {
        val now = System.currentTimeMillis()
        val providers = listOf(ProviderId.OPENCODE_GO, ProviderId.CLAUDE, ProviderId.CHATGPT, ProviderId.ZAI)
        val windows = listOf(UsageWindow.WEEKLY, UsageWindow.FIVE_HOUR, UsageWindow.DAILY, UsageWindow.MONTHLY)
        val resets = listOf(now + 144 * 60 * 60_000L, now + 60 * 60_000L, now + 33 * 60_000L, null)
        val content = providers.indices.map { i ->
            ProviderContent(providers[i], Status.OK, listOf(Meter(windows[i], 68.0, resetsAt = resets[i])), now)
        }
        val config = WidgetConfig(WidgetKind.LIST, providers, listStyle = ListStyle.COMPACT)
        val renderer = WidgetRenderer(app, now)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            for (width in listOf(190f, 330f)) for (rtl in listOf(false, true)) for (showReset in listOf(true, false)) {
                val widget = renderer.render(config.copy(showReset = showReset), content, SizeF(width, 148f)).apply(app, FrameLayout(app))
                if (rtl) widget.layoutDirection = View.LAYOUT_DIRECTION_RTL
                val w = px(width)
                val h = px(148f)
                widget.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                widget.layout(0, 0, w, h)
                val rows = widget.findViewById<ViewGroup>(R.id.rows)
                assertEquals(4, rows.childCount)

                /** From where the row starts, so that it reads the same in both directions. */
                fun places(id: Int) = (0 until rows.childCount).map { rows.getChildAt(it) }
                    .map { row -> row.findViewById<View>(id).let { if (rtl) row.width - it.right to row.width - it.left else it.left to it.right } }
                    .distinct().single()
                fun texts(id: Int) = (0 until rows.childCount).map { rows.getChildAt(it).findViewById<TextView>(id) }

                val bar = places(R.id.row_bar)
                val range = places(R.id.row_window)
                assertTrue(bar.second > bar.first)
                assertTrue(places(R.id.badge).second < bar.first)
                assertTrue(bar.second < range.first)
                assertEquals(listOf("wk", "5h", "day", "mo"), texts(R.id.row_window).map { it.text.toString() })
                val details = texts(R.id.row_detail)
                if (showReset) {
                    val reset = places(R.id.row_detail)
                    assertTrue(range.second < reset.first)
                    assertEquals(rows.width, reset.second)
                    assertEquals(listOf("6d", "1h", "33m", ""), details.map { it.text.toString() })
                    assertEquals(View.INVISIBLE, details.last().visibility)
                } else {
                    assertEquals(rows.width, range.second)
                    assertTrue(details.all { it.visibility == View.GONE })
                }
                for (text in texts(R.id.row_window) + if (showReset) details.dropLast(1) else emptyList()) {
                    assertEquals(0, text.layout.getEllipsisCount(0))
                    val edge = if (rtl) text.layout.getLineLeft(0) else text.width - text.layout.getLineRight(0)
                    assertEquals("${text.text} is not at the end of its column", 0f, edge, 1f)
                }
            }
        }
    }

    private fun px(dp: Float): Int = (dp * app.resources.displayMetrics.density).toInt()
}
