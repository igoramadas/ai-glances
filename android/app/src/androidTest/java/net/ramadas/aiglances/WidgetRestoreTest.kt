package net.ramadas.aiglances

import android.os.Parcelable
import android.util.SizeF
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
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
}
