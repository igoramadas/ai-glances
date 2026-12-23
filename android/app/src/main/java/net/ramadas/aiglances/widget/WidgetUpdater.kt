package net.ramadas.aiglances.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import androidx.core.net.toUri
import androidx.core.os.BundleCompat
import net.ramadas.aiglances.App
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.ui.MainActivity
import net.ramadas.aiglances.ui.WidgetEditorActivity

/** Sends the drawn widgets to the launcher. */
class WidgetUpdater(private val app: App) {
    private val manager = AppWidgetManager.getInstance(app)

    fun update(state: AppState, ids: Collection<Int>, refreshing: Boolean = false) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        val renderer = WidgetRenderer(app, now)
        ids.forEach { id ->
            val kind = kindOf(id) ?: return@forEach
            val config = state.widgets[id] ?: state.defaultConfig(kind)
            val content = widgetContent(state, config, app.jobs.isBatterySaver, now)
            val actions = WidgetActions(openIntent(id, content, state), refreshIntent(id))
            // One layout for each size the launcher may use (portrait and landscape), so rotating needs no update.
            manager.updateAppWidget(
                id,
                RemoteViews(sizes(id, kind).associateWith { renderer.render(config, content, it, refreshing, actions) }),
            )
        }
    }

    /** IDs of the widgets on the home screen, by kind. */
    fun placed(): Map<Int, WidgetKind> = WidgetKind.entries.flatMap { kind ->
        manager.getAppWidgetIds(componentFor(app, kind)).map { it to kind }
    }.toMap()

    /** Null when [id] isn't one of this app's widgets. */
    fun kindOf(id: Int): WidgetKind? {
        val provider = manager.getAppWidgetInfo(id)?.provider ?: return null
        return WidgetKind.entries.firstOrNull { componentFor(app, it) == provider }
    }

    private fun sizes(id: Int, kind: WidgetKind): List<SizeF> {
        val options: Bundle = manager.getAppWidgetOptions(id)
        BundleCompat.getParcelableArrayList(options, AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
            ?.filter { it.width > 0 && it.height > 0 }
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it.distinct().take(MAX_SIZES) }
        fun option(name: String) = options.getInt(name).toFloat()
        return listOf(
            SizeF(
                option(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
                option(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            ),
            SizeF(
                option(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH),
                option(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
            ),
        ).filter { it.width > 0 && it.height > 0 }.distinct().ifEmpty { listOf(typicalSize(kind)) }
    }

    /** A tap opens what helps most: the sign-in when that is needed, the editor when nothing is chosen, else the app. */
    private fun openIntent(id: Int, content: List<ProviderContent>, state: AppState): PendingIntent {
        val broken = content.firstOrNull { it.status == Status.SIGN_IN || it.status == Status.NOT_CONNECTED }
        val intent = when {
            content.isEmpty() -> WidgetEditorActivity.edit(app, id)
            broken != null && state.accounts[broken.provider]?.fromServer == true -> MainActivity.serverIntent(app)
            broken != null -> MainActivity.intent(app, broken.provider)
            else -> MainActivity.intent(app)
        }
        return PendingIntent.getActivity(app, id, intent, FLAGS)
    }

    private fun refreshIntent(id: Int): PendingIntent {
        // The data makes each widget's intent distinct.
        val intent = Intent(app, RefreshReceiver::class.java).setData("aiglances://widget/$id".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        return PendingIntent.getBroadcast(app, id, intent, FLAGS)
    }

    companion object {
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        private const val MAX_SIZES = 4

        fun componentFor(context: Context, kind: WidgetKind) = ComponentName(
            context,
            when (kind) {
                WidgetKind.SQUARE -> SquareWidget::class.java
                WidgetKind.BAR -> BarWidget::class.java
                WidgetKind.LIST -> ListWidget::class.java
            },
        )

        /** Launchers scale the preview down to narrow cells instead of the size the widget gets. */
        fun pinPreviewSize(kind: WidgetKind) = when (kind) {
            WidgetKind.SQUARE -> SizeF(122f, 180f)
            else -> SizeF(280f, typicalSize(kind).height)
        }

        /** About the size of the default cells on a phone, for previews. */
        fun typicalSize(kind: WidgetKind) = when (kind) {
            WidgetKind.SQUARE -> SizeF(170f, 180f)
            WidgetKind.BAR -> SizeF(330f, 72f)
            WidgetKind.LIST -> SizeF(330f, 200f)
        }
    }
}
