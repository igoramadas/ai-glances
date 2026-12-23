package net.ramadas.aiglances.ui

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import net.ramadas.aiglances.App
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.widget.PinnedReceiver
import net.ramadas.aiglances.widget.WidgetRenderer
import net.ramadas.aiglances.widget.widgetContent

/**
 * Edits a widget that is on the home screen, or sets one up before asking the launcher to place it. The launcher opens
 * it too, as the widgets' configuration screen.
 */
class WidgetEditorActivity : ComponentActivity() {
    private val app get() = application as App

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val placed = id != AppWidgetManager.INVALID_APPWIDGET_ID
        // Until the user saves, the launcher should treat this as cancelled and not place the widget.
        setResult(RESULT_CANCELED, resultFor(id))
        val kind = if (placed) {
            app.updater.kindOf(id)
        } else {
            intent.getStringExtra(EXTRA_KIND)?.let { name -> WidgetKind.entries.firstOrNull { it.name == name } }
        }
        if (kind == null) {
            finish()
            return
        }
        setContent {
            val state by app.store.data.collectAsStateWithLifecycle(initialValue = null)
            AppTheme {
                state?.let { loaded ->
                    var draft by rememberSaveable { mutableStateOf<String?>(null) }
                    val config = remember(draft, loaded) {
                        draft?.let { Json.decodeFromString(WidgetConfig.serializer(), it) }
                            ?: loaded.widgets[id]
                            ?: loaded.defaultConfig(kind)
                    }
                    WidgetEditorScreen(
                        state = loaded,
                        config = config,
                        isNew = !placed,
                        onChange = { draft = Json.encodeToString(WidgetConfig.serializer(), it) },
                        onClose = ::finish,
                        onSave = { if (placed) save(id, config) else pin(loaded, config) },
                        onConnect = {
                            startActivity(MainActivity.intent(this))
                            finish()
                        },
                    )
                }
            }
        }
    }

    private fun save(id: Int, config: WidgetConfig) {
        lifecycleScope.launch {
            app.saveWidget(id, config)
            setResult(RESULT_OK, resultFor(id))
            finish()
        }
    }

    private fun pin(state: AppState, config: WidgetConfig) {
        val now = System.currentTimeMillis()
        val content = widgetContent(state, config, app.jobs.isBatterySaver, now)
        val asked = PinnedReceiver.requestPin(this, config) { WidgetRenderer(this, now).render(config, content, it, exactSize = false) }
        if (asked) finish() else Toast.makeText(this, R.string.pin_unsupported, Toast.LENGTH_LONG).show()
    }

    private fun resultFor(id: Int) = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

    companion object {
        private const val EXTRA_KIND = "kind"

        fun edit(context: Context, id: Int): Intent = Intent(context, WidgetEditorActivity::class.java)
            .setData("aiglances://widget/$id".toUri())
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)

        fun create(context: Context, kind: WidgetKind): Intent =
            Intent(context, WidgetEditorActivity::class.java).putExtra(EXTRA_KIND, kind.name)
    }
}
