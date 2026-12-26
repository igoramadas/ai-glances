import AppIntents
import SwiftUI
import WidgetKit

@main
struct AIGlancesWidgets: WidgetBundle {
    var body: some Widget {
        SquareWidget()
        BarWidget()
        ListWidget()
    }
}

// iOS saves the kind with each placed widget, so never change it.

struct SquareWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: WidgetKind.square.rawValue, intent: SquareIntent.self, provider: UsageProvider<SquareIntent>()) {
            WidgetEntryView(entry: $0)
        }
        .configurationDisplayName("Square")
        .description("One provider as a number or a pie.")
        .supportedFamilies([.systemSmall])
    }
}

struct BarWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: WidgetKind.bar.rawValue, intent: BarIntent.self, provider: UsageProvider<BarIntent>()) {
            WidgetEntryView(entry: $0)
        }
        .configurationDisplayName("Bar")
        .description("One provider, with a bar for each limit.")
        .supportedFamilies([.systemMedium])
    }
}

struct ListWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: WidgetKind.list.rawValue, intent: ListIntent.self, provider: UsageProvider<ListIntent>()) {
            WidgetEntryView(entry: $0)
        }
        .configurationDisplayName("List")
        .description("Several providers, one bar each.")
        .supportedFamilies([.systemMedium, .systemLarge, .systemExtraLarge])
    }
}

struct UsageEntry: TimelineEntry {
    var date: Date
    var config: WidgetConfig
    /// Nil before the first unlock after a restart, when nothing can be read.
    var content: [ProviderContent]?
    var link: URL?
    var providerColors: [ProviderId: Int] = [:]
}

struct UsageProvider<Intent: WidgetConfigurationIntent & HasWidgetConfig>: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> UsageEntry {
        entry(.sample(.now), WidgetConfig(kind: Intent.kind, allLimits: true), at: .now)
    }

    func snapshot(for intent: Intent, in context: Context) async -> UsageEntry {
        let state = try? AppGroup.store.read()
        // The widget gallery shows sample figures until something is connected.
        if context.isPreview, state?.accounts.isEmpty != false { return entry(.sample(.now), config(intent), at: .now) }
        return entry(state, config(intent), at: .now)
    }

    func timeline(for intent: Intent, in context: Context) async -> Timeline<UsageEntry> {
        let store = AppGroup.store
        let config = config(intent)
        let lowPower = ProcessInfo.processInfo.isLowPowerModeEnabled
        if let state = try? store.read() {
            let due = RefreshPolicy.due(state, config, lowPower: lowPower, now: .now)
            // Widgets that iOS reloads together wait for one request. A failure is saved, and the widget says so.
            if !due.isEmpty { try? await AppGroup.repository.refresh(due) }
        }
        let now = Date.now
        guard let state = try? store.read() else {
            return Timeline(entries: [entry(nil, config, at: now)], policy: .after(now + 15 * 60))
        }
        let times = [now] + widgetChanges(state, config, lowPower: lowPower, now: now)
        let next = RefreshPolicy.nextReload(state, config, lowPower: lowPower, now: now)
        return Timeline(entries: times.map { entry(state, config, at: $0) }, policy: next.map(TimelineReloadPolicy.after) ?? .never)
    }

    private func config(_ intent: Intent) -> WidgetConfig {
        var config = intent.config
        #if DEBUG
        if DemoMode.isOn { config.theme = DemoMode.theme ?? config.theme }
        #endif
        return config
    }

    private func entry(_ state: AppState?, _ config: WidgetConfig, at date: Date) -> UsageEntry {
        guard let state else { return UsageEntry(date: date, config: config) }
        let content = widgetContent(state, config, lowPower: ProcessInfo.processInfo.isLowPowerModeEnabled, now: date)
        return UsageEntry(date: date, config: config, content: content, link: AppLink.widget(state, content), providerColors: state.providerColors)
    }
}

struct WidgetEntryView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.widgetRenderingMode) private var renderingMode
    @Environment(\.showsWidgetContainerBackground) private var hasBackground

    var entry: UsageEntry

    var body: some View {
        Group {
            if let content = entry.content {
                WidgetContentView(config: entry.config, content: content, palette: palette, formats: Formats(now: entry.date))
            } else {
                Text("Unlock this device to see your usage").font(.footnote).multilineTextAlignment(.center)
                    .foregroundStyle(palette.text.color)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .widgetURL(entry.link)
        .containerBackground(for: .widget) {
            WidgetBackgroundView(config: entry.config, palette: WidgetPalette(entry.config, dark: colorScheme == .dark))
        }
    }

    private var palette: WidgetPalette {
        // Clear, Tinted and the Lock Screen: iOS removes the background and picks the colors.
        if renderingMode != .fullColor { return .system }
        // StandBy keeps the colors but shows them on black, where a chosen background's own text color could vanish.
        var config = entry.config
        if !hasBackground { config.background = nil }
        return WidgetPalette(config, dark: !hasBackground || colorScheme == .dark, providerColors: entry.providerColors)
    }
}
