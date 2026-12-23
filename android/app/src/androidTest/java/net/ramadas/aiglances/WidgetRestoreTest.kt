package net.ramadas.aiglances

import android.os.Parcelable
import android.util.SizeF
import android.util.SparseArray
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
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
}
