package net.ramadas.aiglances.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.SizeF
import android.widget.RemoteViews
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import net.ramadas.aiglances.App
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind

/** Runs [block] after onReceive returned, while the system keeps the process alive for it. */
private fun BroadcastReceiver.launch(context: Context, block: suspend (App) -> Unit) {
    val app = context.applicationContext as App
    val pending = goAsync()
    val work = app.scope.launch { block(app) }
    app.scope.launch {
        // Android gives a receiver 10 seconds. What takes longer goes on without it.
        withTimeoutOrNull(8_000) { work.join() }
        pending.finish()
    }
}

sealed class UsageWidget(private val kind: WidgetKind) : AppWidgetProvider() {

    /** After a restart, an app update, or when a widget is placed. */
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = launch(context) { app ->
        val state = app.store.updateData { state ->
            // A widget without settings gets the defaults, so that it is refreshed and listed like the others.
            val missing = ids.filterNot(state.widgets::containsKey)
            if (missing.isEmpty()) state else state.copy(widgets = state.widgets + missing.associateWith { state.defaultConfig(kind) })
        }
        app.updater.update(state, ids.toList())
        app.jobs.update(state)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        launch(context) { app -> app.updater.update(app.store.data.first(), listOf(id)) }

    override fun onDeleted(context: Context, ids: IntArray) = launch(context) { app -> app.removeWidgets(ids.toList()) }
}

class SquareWidget : UsageWidget(WidgetKind.SQUARE)
class BarWidget : UsageWidget(WidgetKind.BAR)
class ListWidget : UsageWidget(WidgetKind.LIST)

/** A tap on a widget's refresh button. */
class RefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)
        launch(context) { app ->
            val state = app.store.data.first()
            val providers = state.widgets[id]?.providers?.filter { it in state.accounts }.orEmpty()
            if (providers.isEmpty()) return@launch
            app.updater.update(state, listOf(id), refreshing = true)
            app.refreshNow(providers, force = true)
        }
    }
}

/** The launcher placed a widget that was set up in the app first. */
class PinnedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val config = intent.getStringExtra(EXTRA_CONFIG) ?: return
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        launch(context) { app -> app.saveWidget(id, Json.decodeFromString(WidgetConfig.serializer(), config)) }
    }

    companion object {
        private const val EXTRA_CONFIG = "config"

        /** Asks the launcher to place a widget with [config]. False when it doesn't support that. */
        fun requestPin(context: Context, config: WidgetConfig, preview: (SizeF) -> RemoteViews): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            if (!manager.isRequestPinAppWidgetSupported) return false
            val intent = Intent(context, PinnedReceiver::class.java)
                .putExtra(EXTRA_CONFIG, Json.encodeToString(WidgetConfig.serializer(), config))
            // Mutable, because the system adds the new widget's ID. The target is explicit and not exported.
            val callback = PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val extras = Bundle().apply {
                putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, preview(WidgetUpdater.pinPreviewSize(config.kind)))
            }
            return manager.requestPinAppWidget(WidgetUpdater.componentFor(context, config.kind), extras, callback)
        }
    }
}
