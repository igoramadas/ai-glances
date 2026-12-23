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
import net.ramadas.aiglances.data.SetupLink

/** The whole app: one screen with the widgets and the providers. */
class MainActivity : ComponentActivity() {
    private var openProvider by mutableStateOf<ProviderId?>(null)
    private var openServer by mutableStateOf<ServerSetup?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) show(intent)
        val app = application as App
        setContent {
            // Null until the file is read, so that the empty state doesn't flash.
            val state by app.store.data.collectAsStateWithLifecycle(initialValue = null)
            val refreshing by app.usage.refreshing.collectAsStateWithLifecycle()
            AppTheme {
                state?.let {
                    SettingsScreen(
                        app, it, refreshing, openProvider, openServer,
                        onOpenProvider = { id -> openProvider = id },
                        onOpenServer = { setup -> openServer = setup },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(intent)
    }

    /** A setup link only fills in the form: any app or web page can send one, so the user has to confirm it. */
    private fun show(intent: Intent) {
        val data = intent.data ?: return
        openProvider = intent.provider
        openServer = when {
            openProvider != null -> null
            data.host == SetupLink.HOST -> ServerSetup(SetupLink.parse(data.toString()))
            else -> null
        }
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
            if (state.server != null && state.accounts.values.none { it.fromServer } && now - state.server.attemptedAt > FRESH_MILLIS) {
                app.usage.refreshServer()
                app.accountsChanged()
            }
            app.refresh(state.accounts.keys.filter { now - (state.usage[it]?.attemptedAt ?: 0) > FRESH_MILLIS })
        }
    }

    companion object {
        private const val FRESH_MILLIS = 5 * 60_000L

        /** Opens the app, on the setup of [provider] when given. */
        fun intent(context: Context, provider: ProviderId? = null): Intent = Intent(context, MainActivity::class.java)
            .setData(provider?.let { "aiglances://provider/${it.name}".toUri() })

        /** Opens the app on the setup of the companion server. */
        fun serverIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).setData("${SetupLink.SCHEME}://${SetupLink.HOST}".toUri())

        private val Intent.provider: ProviderId?
            get() = data?.takeIf { it.host == "provider" }?.let { uri -> ProviderId.entries.firstOrNull { it.name == uri.lastPathSegment } }
    }
}
