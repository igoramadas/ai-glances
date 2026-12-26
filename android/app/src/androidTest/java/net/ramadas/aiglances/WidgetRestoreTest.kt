package net.ramadas.aiglances

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Parcelable
import android.util.SizeF
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.ui.Formats
import net.ramadas.aiglances.widget.ProviderContent
import net.ramadas.aiglances.widget.Status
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
            assertEquals(listOf(formats.reset(meter), formats.value(balance), formats.status(content.last())), details)
            for (status in listOf(Status.STALE, Status.OFFLINE, Status.FAILED)) {
                val cached = content[1].copy(status = status)
                val detail = render(listOf(cached)).findViewById<TextView>(R.id.row_detail)
                assertEquals("${formats.value(balance)} · ${formats.status(cached)}", detail.text.toString())
            }
            assertEquals(View.VISIBLE, rows.getChildAt(0).findViewById<View>(R.id.badge_logo).visibility)
            assertEquals(View.GONE, rows.getChildAt(0).findViewById<View>(R.id.badge_monogram).visibility)
            assertEquals(
                View.GONE,
                render(content, config.copy(showReset = false)).getChildAt(0).findViewById<View>(R.id.row_detail).visibility,
            )
            val empty = render(emptyList())
            assertEquals(app.getString(R.string.choose_providers), empty.findViewById<TextView>(R.id.row_name).text.toString())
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
    fun compactResetUsesTheFullOrShortLabelWithoutEliding() {
        val now = System.currentTimeMillis()
        val meter = Meter(UsageWindow.WEEKLY, 68.0, resetsAt = now + 2 * 24 * 60 * 60_000L)
        val content = listOf(ProviderContent(ProviderId.OPENCODE_GO, Status.OK, listOf(meter), now))
        val config = WidgetConfig(WidgetKind.LIST, listOf(ProviderId.OPENCODE_GO), listStyle = ListStyle.COMPACT)
        val formats = Formats(app, now)
        val full = requireNotNull(formats.reset(meter))
        val short = requireNotNull(formats.resetDay(meter))
        val renderer = WidgetRenderer(app, now)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            fun label(width: Float): TextView {
                val parent = FrameLayout(app)
                val widget = renderer.render(config, content, SizeF(width, 160f)).apply(app, parent)
                val w = px(width)
                val h = px(160f)
                widget.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                widget.layout(0, 0, w, h)
                return widget.findViewById(R.id.row_detail)
            }
            val wide = label(330f)
            assertEquals(full, wide.text.toString())
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, wide.layoutParams.width)
            assertEquals(0, wide.layout.getEllipsisCount(0))
            val textRoom = (wide.paint.measureText(full) + wide.paint.measureText(short)) / 2 / app.resources.displayMetrics.density
            val narrow = label(116f + textRoom)
            assertEquals(short, narrow.text.toString())
            assertEquals(0, narrow.layout.getEllipsisCount(0))
            assertEquals(View.GONE, label(116f).visibility)
        }
    }

    private fun px(dp: Float): Int = (dp * app.resources.displayMetrics.density).toInt()
}
