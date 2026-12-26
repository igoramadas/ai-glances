package net.ramadas.aiglances.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.ramadas.aiglances.App
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.Server
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.ProviderInfo
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.providers.Route

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    app: App,
    state: AppState,
    refreshing: Set<ProviderId>,
    openProvider: ProviderId?,
    openServer: ServerSetup?,
    onOpenProvider: (ProviderId?) -> Unit,
    onOpenServer: (ServerSetup?) -> Unit,
) {
    val context = LocalContext.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val sorted = Providers.all.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    val (connected, disconnected) = sorted.partition { it.id in state.accounts }
    val (own, serverOnly) = disconnected.partition { it.adapter != null }
    val widgets = state.widgets.entries.sortedBy { it.key }

    Scaffold(
        Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            MediumTopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    if (connected.isNotEmpty() || state.server != null) RefreshAction(refreshing.isNotEmpty()) {
                        app.scope.launch { app.refreshAll(force = true) }
                    }
                },
                scrollBehavior = scroll,
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { insets ->
        val direction = LocalLayoutDirection.current
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = insets.calculateStartPadding(direction) + 16.dp,
                end = insets.calculateEndPadding(direction) + 16.dp,
                top = insets.calculateTopPadding(),
                bottom = insets.calculateBottomPadding() + 24.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (state.server?.isDemo == true) item {
                Centered { DemoCard(ownKeys = state.accounts.values.any { !it.fromServer }) { app.scope.launch { app.leaveDemo() } } }
            }
            item { Centered { SectionTitle(stringResource(R.string.section_widgets)) } }
            if (widgets.isEmpty()) {
                item {
                    Centered {
                        Text(
                            stringResource(if (connected.isEmpty()) R.string.connect_first else R.string.no_widgets),
                            Modifier.padding(start = 4.dp, end = 4.dp, bottom = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            itemsIndexed(widgets, key = { _, entry -> "widget-${entry.key}" }) { index, (id, config) ->
                Centered {
                    WidgetItem(config, groupShape(index, widgets.size)) {
                        context.startActivity(WidgetEditorActivity.edit(context, id))
                    }
                }
            }
            item {
                Centered {
                    AddWidgetRow(Modifier.padding(top = if (widgets.isEmpty()) 0.dp else 12.dp)) {
                        context.startActivity(WidgetEditorActivity.create(context, it))
                    }
                }
            }
            item { Centered { SectionTitle(stringResource(R.string.section_server)) } }
            item { Centered { ServerItem(state.server) { onOpenServer(ServerSetup()) } } }
            if (connected.isNotEmpty()) {
                item { Centered { SectionTitle(stringResource(R.string.section_connected)) } }
                itemsIndexed(connected, key = { _, info -> info.id.name }) { index, info ->
                    Centered {
                        ConnectedItem(
                            info, state.usage[info.id], state.server?.takeIf { state.accounts[info.id]?.fromServer == true },
                            groupShape(index, connected.size),
                        ) {
                            onOpenProvider(info.id)
                        }
                    }
                }
            }
            if (state.server == null) {
                providerGroup(R.string.section_own_key, own, state, onOpenProvider)
                providerGroup(R.string.section_server_only, serverOnly, state, onOpenProvider)
            } else {
                providerGroup(R.string.section_more, disconnected, state, onOpenProvider)
            }
            item { Centered { AboutFooter() } }
        }
    }

    openProvider?.let { id ->
        key(id) {
            ProviderSheet(
                app, Providers[id], state,
                onOpenServer = {
                    onOpenProvider(null)
                    onOpenServer(ServerSetup())
                },
                onDismiss = { onOpenProvider(null) },
            )
        }
    }
    openServer?.let { setup ->
        key(setup) {
            ServerSheet(app, setup, state, onDismiss = { onOpenServer(null) })
        }
    }
}

private fun LazyListScope.providerGroup(
    title: Int,
    providers: List<ProviderInfo>,
    state: AppState,
    onOpen: (ProviderId) -> Unit,
) {
    if (providers.isEmpty()) return
    item { Centered { SectionTitle(stringResource(title)) } }
    itemsIndexed(providers, key = { _, info -> info.id.name }) { index, info ->
        Centered { ProviderItem(info, state.server?.missing?.get(info.id), groupShape(index, providers.size)) { onOpen(info.id) } }
    }
}

/** Keeps lines readable on tablets and in landscape. */
@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) { content() }
}

@Composable
private fun RefreshAction(refreshing: Boolean, onClick: () -> Unit) {
    IconButton(onClick, enabled = !refreshing) {
        if (refreshing) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh))
        }
    }
}

@Composable
private fun ItemSurface(
    shape: RoundedCornerShape,
    onClick: () -> Unit,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick,
        Modifier.fillMaxWidth(),
        shape = shape,
        color = color,
        content = content,
    )
}

@Composable
private fun WidgetItem(config: WidgetConfig, shape: RoundedCornerShape, onClick: () -> Unit) {
    val context = LocalContext.current
    val formats = remember { Formats(context) }
    val title = when (config.providers.size) {
        0 -> stringResource(R.string.choose_provider)
        1 -> Providers[config.providers.single()].name
        else -> pluralStringResource(R.plurals.provider_count, config.providers.size, config.providers.size)
    }
    val theme = stringResource(if (config.theme == WidgetTheme.GLASS) R.string.theme_glass else R.string.theme_material)
    ItemSurface(shape, onClick) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            KindGlyph(config.kind)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(
                        R.string.widget_summary, stringResource(kindName(config.kind)), theme,
                        formats.interval(config.intervalMinutes),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Chevron()
        }
    }
}

@Composable
private fun AddWidgetRow(modifier: Modifier, onAdd: (WidgetKind) -> Unit) {
    Column(modifier) {
        Text(
            stringResource(R.string.section_add_widget),
            Modifier.padding(start = 4.dp, bottom = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WidgetKind.entries.forEach { kind ->
                Surface(
                    { onAdd(kind) },
                    Modifier.weight(1f),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        Modifier.padding(vertical = 16.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        KindGlyph(kind)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(kindName(kind)),
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectedItem(
    info: ProviderInfo,
    record: UsageRecord?,
    /** The server, when it is where this provider comes from. */
    server: Server?,
    shape: RoundedCornerShape,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    ItemSurface(shape, onClick) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Monogram(info)
                Column(Modifier.weight(1f)) {
                    Text(info.name, style = MaterialTheme.typography.titleMedium)
                    // What is wrong with the server itself is said once, on the server.
                    val problem = if (server?.error == null) problem(record, fromServer = server != null)
                    else record?.fetchedAt?.takeIf { it > 0 }?.let { stringResource(R.string.status_failed_from, Formats(context).time(it)) }
                        ?: stringResource(R.string.status_failed)
                    val updated = record?.let { Formats(context).updated(it.fetchedAt) }.orEmpty()
                    Text(
                        problem ?: if (server?.isDemo == true) stringResource(R.string.demo_and, updated) else updated,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.run { if (problem != null) error else onSurfaceVariant },
                    )
                }
                Chevron()
            }
            record?.report?.meters?.forEach { MeterRow(it) }
        }
    }
}

/** Says at the top that nothing below is real, with the way out. */
@Composable
private fun DemoCard(ownKeys: Boolean, onLeave: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(top = 8.dp), groupShape(0, 1), colors.tertiaryContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.demo_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.demo_text) + if (ownKeys) " " + stringResource(R.string.demo_own_keys) else "",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onLeave, Modifier.align(Alignment.End),
                colors = ButtonDefaults.buttonColors(colors.onTertiaryContainer, colors.tertiaryContainer),
            ) { Text(stringResource(R.string.demo_leave)) }
        }
    }
}

/** The default way to connect, so it stands out until it is set up. */
@Composable
private fun ServerItem(server: Server?, onClick: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val problem = server?.error?.let { stringResource(serverErrorText(it)) }
    ItemSurface(groupShape(0, 1), onClick, if (server == null) colors.primaryContainer else colors.surfaceContainer) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ServerGlyph(connected = server != null)
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        server == null -> stringResource(R.string.server_set_up)
                        server.isDemo -> stringResource(R.string.demo)
                        else -> server.url.substringAfter("://")
                    },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        server == null -> stringResource(R.string.server_summary)
                        server.isDemo -> stringResource(R.string.demo_summary)
                        else -> problem ?: Formats(context).updated(server.fetchedAt)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = when {
                        problem != null -> colors.error
                        server == null -> colors.onPrimaryContainer
                        else -> colors.onSurfaceVariant
                    },
                )
            }
            Chevron()
        }
    }
}

/** [reason] is why the server doesn't have it. */
@Composable
private fun ProviderItem(info: ProviderInfo, reason: String?, shape: RoundedCornerShape, onClick: () -> Unit) {
    ItemSurface(shape, onClick) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Monogram(info, enabled = info.adapter != null)
            Column(Modifier.weight(1f)) {
                Text(info.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    reason ?: stringResource(routeText(info.route)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Chevron()
        }
    }
}

@Composable
private fun Chevron() {
    Icon(
        painterResource(R.drawable.ic_chevron_right),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

fun routeText(route: Route): Int = when (route) {
    Route.OFFICIAL -> R.string.route_official
    Route.UNOFFICIAL -> R.string.route_unofficial
    Route.SERVER_ONLY -> R.string.route_server_only
}
