package net.ramadas.aiglances.ui

import android.util.SizeF
import android.widget.FrameLayout
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.AvatarStyle
import net.ramadas.aiglances.data.BarColorMode
import net.ramadas.aiglances.data.BorderStyle
import net.ramadas.aiglances.data.ListStyle
import net.ramadas.aiglances.data.LogoColorMode
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SquareStyle
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.WidgetTheme
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.refresh.RefreshPolicy
import net.ramadas.aiglances.widget.WidgetPalette
import net.ramadas.aiglances.widget.WidgetRenderer
import net.ramadas.aiglances.widget.WidgetUpdater
import net.ramadas.aiglances.widget.widgetContent
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WidgetEditorScreen(
    state: AppState,
    config: WidgetConfig,
    isNew: Boolean,
    onChange: (WidgetConfig) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    onConnect: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (isNew) R.string.new_widget else R.string.edit_widget)) },
                navigationIcon = {
                    IconButton(onClose) {
                        Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close))
                    }
                },
                actions = {
                    Button(onSave, Modifier.padding(end = 8.dp), enabled = config.providers.isNotEmpty()) {
                        Text(stringResource(if (isNew) R.string.add else R.string.save))
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets)) {
            // The preview stays in view while the settings scroll: above them, or beside them where that is wider.
            if (maxWidth > 720.dp || maxWidth > maxHeight) {
                Row {
                    Preview(state, config, Modifier.weight(1f).fillMaxHeight())
                    Settings(state, config, onChange, onConnect, Modifier.weight(1f))
                }
            } else {
                Column {
                    Preview(state, config, Modifier.fillMaxWidth().height(264.dp))
                    Settings(state, config, onChange, onConnect, Modifier.weight(1f))
                }
            }
        }
    }
}

/** The real widget views over a stand-in for the wallpaper, which can be light or dark. */
@Composable
private fun Preview(state: AppState, config: WidgetConfig, modifier: Modifier) {
    val context = LocalContext.current
    var dark by rememberSaveable { mutableStateOf(false) }
    val now = remember(state) { System.currentTimeMillis() }
    Box(modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(28.dp)).background(wallpaper(dark))) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp).padding(bottom = 24.dp), contentAlignment = Alignment.Center) {
            val typical = WidgetUpdater.typicalSize(config.kind)
            val size = SizeF(
                typical.width.coerceAtMost(maxWidth.value),
                typical.height.coerceAtMost(maxHeight.value),
            )
            val views = remember(state, config, size) {
                val content = widgetContent(state, config, batterySaver = false, now)
                WidgetRenderer(context, now).render(config, content, size)
            }
            AndroidView(
                factory = { FrameLayout(it) },
                modifier = Modifier.size(size.width.dp, size.height.dp),
                update = { frame ->
                    frame.removeAllViews()
                    frame.addView(views.apply(frame.context, frame))
                },
            )
        }
        val label = stringResource(if (dark) R.string.wallpaper_light else R.string.wallpaper_dark)
        IconButton({ dark = !dark }, Modifier.align(Alignment.BottomEnd)) {
            Box(
                Modifier.size(20.dp)
                    .clip(CircleShape)
                    .background(wallpaper(!dark))
                    .border(1.5.dp, if (dark) Color.White else Color.Black, CircleShape)
                    .semantics { contentDescription = label },
            )
        }
    }
}

private fun wallpaper(dark: Boolean): Brush = Brush.linearGradient(
    if (dark) listOf(Color(0xFF0E1B2B), Color(0xFF27424E), Color(0xFF0B1118))
    else listOf(Color(0xFFF4E7D3), Color(0xFFBFD9DC), Color(0xFFF7F3EC)),
)

@Composable
private fun Settings(
    state: AppState,
    config: WidgetConfig,
    onChange: (WidgetConfig) -> Unit,
    onConnect: () -> Unit,
    modifier: Modifier,
) {
    val scroll = rememberScrollState()
    Column(
        modifier.verticalScroll(scroll).padding(horizontal = 24.dp).padding(bottom = 24.dp),
    ) {
        if (state.accounts.isEmpty() && config.providers.isEmpty()) {
            Text(
                stringResource(R.string.editor_no_provider),
                Modifier.padding(top = 24.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            Button(onConnect) { Text(stringResource(R.string.editor_connect)) }
            return@Column
        }
        ProviderSetting(state, config, scroll, onChange)
        Setting(R.string.setting_avatar) {
            Segments(
                listOf(AvatarStyle.LOGO to R.string.avatar_logo, AvatarStyle.INITIALS to R.string.avatar_initials),
                config.avatarStyle,
            ) { onChange(config.copy(avatarStyle = it)) }
        }
        if (config.avatarStyle == AvatarStyle.LOGO) {
            Setting(R.string.setting_logo_color) {
                Segments(
                    listOf(LogoColorMode.MONOCHROME to R.string.logo_monochrome, LogoColorMode.COLORED to R.string.logo_colored),
                    config.logoColorMode,
                ) { onChange(config.copy(logoColorMode = it)) }
            }
        }
        LimitSetting(state, config, onChange)
        if (config.kind == WidgetKind.SQUARE) {
            Setting(R.string.setting_style) {
                Segments(
                    listOf(SquareStyle.PIE to R.string.style_pie, SquareStyle.NUMBER to R.string.style_number),
                    config.style,
                ) { onChange(config.copy(style = it)) }
            }
        } else if (config.kind == WidgetKind.LIST) {
            Setting(R.string.setting_style) {
                Segments(
                    listOf(ListStyle.DEFAULT to R.string.style_default, ListStyle.COMPACT to R.string.style_compact),
                    config.listStyle,
                ) { onChange(config.copy(listStyle = it)) }
            }
        }
        BarColorSetting(config, onChange)
        Setting(R.string.setting_theme) {
            Segments(
                listOf(WidgetTheme.MATERIAL to R.string.theme_material, WidgetTheme.GLASS to R.string.theme_glass),
                config.theme,
                // The right transparency depends on the theme, so a change starts from its default.
            ) { onChange(config.copy(theme = it, transparency = null)) }
        }
        Setting(R.string.setting_border) {
            Segments(
                listOf(
                    BorderStyle.DEFAULT to R.string.style_default,
                    BorderStyle.BLACK to R.string.color_black,
                    BorderStyle.NONE to R.string.border_none,
                ),
                config.borderStyle,
            ) { onChange(config.copy(borderStyle = it)) }
        }
        BackgroundSetting(config, onChange)
        TransparencySetting(config, onChange)
        IntervalSetting(config, onChange)
        ResetSetting(config, onChange)
    }
}

@Composable
private fun Setting(title: Int, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Text(
            stringResource(title),
            Modifier.padding(bottom = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
        )
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Chips(options: List<Pair<T, String>>, isSelected: (T) -> Boolean, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (option, label) ->
            FilterChip(
                selected = isSelected(option),
                onClick = { onSelect(option) },
                label = { Text(label) },
                leadingIcon = if (isSelected(option)) {
                    { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp)) }
                } else {
                    null
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> Segments(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (option, label) ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                label = { Text(stringResource(label)) },
            )
        }
    }
}

@Composable
private fun ProviderSetting(state: AppState, config: WidgetConfig, scroll: ScrollState, onChange: (WidgetConfig) -> Unit) {
    // A provider that was disconnected stays listed, so that it can be taken out.
    val options = Providers.all.filter { it.id in state.accounts || it.id in config.providers }.map { it.id to it.name }
    if (config.kind != WidgetKind.LIST) {
        Setting(R.string.setting_provider) {
            Chips(options, { it in config.providers }) { onChange(config.copy(providers = listOf(it))) }
        }
        return
    }
    Setting(R.string.setting_providers) {
        ProviderOrder(
            config.providers,
            scroll,
            onMove = { id, index -> onChange(config.move(id, index)) },
            onRemove = { onChange(config.toggle(it)) },
        )
        AddChips(options.filter { it.first !in config.providers }) { onChange(config.toggle(it)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddChips(options: List<Pair<ProviderId, String>>, onAdd: (ProviderId) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, name) ->
            val label = stringResource(R.string.add_named, name)
            AssistChip(
                onClick = { onAdd(id) },
                label = { Text(name) },
                modifier = Modifier.semantics { contentDescription = label },
                leadingIcon = { Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp)) },
            )
        }
    }
}

/** Only offers limits that the chosen providers report. Nothing to choose when there is just one. */
@Composable
private fun LimitSetting(state: AppState, config: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    val context = LocalContext.current
    val reported = config.providers.flatMap { state.usage[it]?.report?.meters.orEmpty() }
        .filterNot { it.toolsOnly || it.window == UsageWindow.BALANCE }
        .map { it.window }.distinct().sorted()
    if (reported.size < 2) return
    val formats = remember { Formats(context) }
    val auto: Pair<UsageWindow?, String> = null to stringResource(R.string.limit_auto)
    Setting(R.string.setting_limit) {
        Chips(listOf(auto) + reported.map { it to formats.window(it) }, { it == config.window }) {
            onChange(config.copy(window = it))
        }
    }
}

private val BACKGROUNDS = listOf(
    0xFFFFFF to R.string.color_white,
    0x101014 to R.string.color_black,
    0x37474F to R.string.color_slate,
    0x1D4E89 to R.string.color_blue,
    0x0F5C5C to R.string.color_teal,
    0x2F5D34 to R.string.color_green,
    0xF2C14E to R.string.color_amber,
    0x8C2F4B to R.string.color_rose,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarColorSetting(config: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    Setting(R.string.setting_bar_color) {
        Segments(
            listOf(BarColorMode.USAGE to R.string.bar_color_usage, BarColorMode.PROVIDER to R.string.bar_color_provider),
            config.barColorMode,
        ) { onChange(config.copy(barColorMode = it)) }
        if (config.barColorMode == BarColorMode.PROVIDER) {
            config.providers.forEach { provider ->
                val info = Providers[provider]
                val selected = config.providerColors[provider]
                Text(info.name, style = MaterialTheme.typography.labelLarge)
                FlowRow(Modifier.selectableGroup()) {
                    Swatch(
                        Color(0xFF000000 or info.defaultColor.toLong()),
                        stringResource(R.string.color_provider_default),
                        selected == null,
                        auto = true,
                    ) { onChange(config.copy(providerColors = config.providerColors - provider)) }
                    BACKGROUNDS.forEach { (rgb, name) ->
                        Swatch(Color(0xFF000000 or rgb.toLong()), stringResource(name), selected == rgb) {
                            onChange(config.copy(providerColors = config.providerColors + (provider to rgb)))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundSetting(config: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    val automatic = if (config.theme == WidgetTheme.GLASS) R.color.glass_fill else R.color.material_fill
    Setting(R.string.setting_background) {
        FlowRow(Modifier.selectableGroup()) {
            Swatch(colorResource(automatic), stringResource(R.string.color_auto), config.background == null, auto = true) {
                onChange(config.copy(background = null))
            }
            BACKGROUNDS.forEach { (rgb, name) ->
                Swatch(Color(0xFF000000 or rgb.toLong()), stringResource(name), config.background == rgb) {
                    onChange(config.copy(background = rgb))
                }
            }
        }
    }
}

@Composable
private fun Swatch(color: Color, name: String, selected: Boolean, auto: Boolean = false, onClick: () -> Unit) {
    val onColor = if (color.luminance() > 0.4f) Color.Black else Color.White
    Box(
        Modifier.size(48.dp)
            .clip(CircleShape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(36.dp)
                .background(color, CircleShape)
                .border(
                    if (selected) 3.dp else 1.dp,
                    if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                selected -> Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = onColor)
                auto -> Text("A", color = onColor, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun TransparencySetting(config: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    val context = LocalContext.current
    val formats = remember { Formats(context) }
    val value = config.effectiveTransparency
    val spoken = formats.percent(value.toDouble())
    val name = stringResource(R.string.setting_transparency)
    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
        Row {
            Text(name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            Text(spoken, style = MaterialTheme.typography.titleSmall)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = {
                val step = (it / 5).roundToInt() * 5
                if (step != value) onChange(config.copy(transparency = step))
            },
            modifier = Modifier.semantics {
                contentDescription = name
                stateDescription = spoken
            },
            valueRange = 0f..100f,
        )
        // 4.5:1 is the accessibility minimum for normal text.
        if (WidgetPalette.worstContrast(context, config) < 4.5) {
            Text(
                stringResource(R.string.contrast_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun IntervalSetting(config: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    val context = LocalContext.current
    val formats = remember { Formats(context) }
    Setting(R.string.setting_interval) {
        Chips(WidgetConfig.INTERVALS.map { it to formats.interval(it) }, { it == config.intervalMinutes }) {
            onChange(config.copy(intervalMinutes = it))
        }
        Text(
            stringResource(
                R.string.interval_battery,
                formats.interval(RefreshPolicy.effectiveMinutes(config.intervalMinutes, batterySaver = true)),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ResetSetting(config: WidgetConfig, onChange: (WidgetConfig) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .padding(top = 12.dp)
            .toggleable(config.showReset, role = Role.Switch) { onChange(config.copy(showReset = it)) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.setting_reset), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(config.showReset, onCheckedChange = null)
    }
}
