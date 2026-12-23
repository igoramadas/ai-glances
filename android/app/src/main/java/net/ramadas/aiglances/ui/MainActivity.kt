package net.ramadas.aiglances.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.ramadas.aiglances.App
import net.ramadas.aiglances.data.ProviderId

/** The whole app: one screen with the widgets and the providers. */
class MainActivity : ComponentActivity() {
    private var openProvider by mutableStateOf<ProviderId?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openProvider = intent.provider
        val app = application as App
        setContent {
            // Null until the file is read, so that the empty state doesn't flash.
            val state by app.store.data.collectAsStateWithLifecycle(initialValue = null)
            val refreshing by app.usage.refreshing.collectAsStateWithLifecycle()
            AppTheme {
                state?.let {
                    SettingsScreen(app, it, refreshing, openProvider, onOpenProvider = { id -> openProvider = id })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.provider?.let { openProvider = it }
    }

    override fun onStart() {
        super.onStart()
        val app = application as App
        app.scope.launch {
            // Widgets can disappear without a broadcast, for example when the launcher's data is cleared.
            val gone = app.store.data.first().widgets.keys - app.updater.placed().keys
            if (gone.isNotEmpty()) app.removeWidgets(gone)
            val state = app.store.data.first()
            val now = System.currentTimeMillis()
            app.refresh(state.accounts.keys.filter { now - (state.usage[it]?.attemptedAt ?: 0) > FRESH_MILLIS })
        }
    }

    companion object {
        private const val FRESH_MILLIS = 5 * 60_000L

        /** Opens the app, on the setup of [provider] when given. */
        fun intent(context: Context, provider: ProviderId? = null): Intent = Intent(context, MainActivity::class.java)
            .setData(provider?.let { "aiglances://provider/${it.name}".toUri() })

        private val Intent.provider: ProviderId?
            get() = ProviderId.entries.firstOrNull { it.name == data?.lastPathSegment }
    }
}
