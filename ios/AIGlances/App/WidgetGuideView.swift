import SwiftUI
import WidgetKit

/// Shows a widget as it will look, and how to add or change it. iOS lets neither an app nor a link do that.
struct WidgetGuideView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.colorScheme) private var colorScheme

    let kind: WidgetKind
    /// Nil for a new widget.
    let placed: PlacedWidget?

    @State private var theme = WidgetTheme.material
    @State private var isDark = false

    private var config: WidgetConfig { placed?.config ?? WidgetConfig(kind: kind, allLimits: kind == .bar, theme: theme) }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    preview.listRowInsets(EdgeInsets())
                    if placed == nil {
                        Picker("Theme", selection: $theme) {
                            ForEach(WidgetTheme.allCases, id: \.self) { Text($0.name) }
                        }
                        .pickerStyle(.segmented)
                    }
                    Toggle("Dark mode", isOn: $isDark)
                } footer: {
                    if usesSamples { Text("These are made-up figures. Connect your server or a provider to see your own.") }
                }
                if placed != nil { settings }
                steps
                notes
            }
            .navigationTitle(placed == nil ? "Add \(kind.name) widget" : "\(kind.name) widget")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close", systemImage: "xmark") { dismiss() } } }
        }
        .onAppear { isDark = colorScheme == .dark }
    }

    private var usesSamples: Bool { model.state.accounts.isEmpty }

    private var preview: some View {
        let now = Date.now
        let palette = WidgetPalette(config, dark: isDark, providerColors: model.state.providerColors)
        let content = widgetContent(usesSamples ? .sample(now) : model.state, config, lowPower: false, now: now)
        return WidgetContentView(config: config, content: content, palette: palette, formats: Formats(now: now))
            .padding(16)
            .frame(maxWidth: size.width, maxHeight: size.height)
            .background { WidgetBackgroundView(config: config, palette: palette) }
            .clipShape(.rect(cornerRadius: 24, style: .continuous))
            .containerShape(.rect(cornerRadius: 24, style: .continuous))
            .environment(\.colorScheme, isDark ? .dark : .light)
            // Its refresh button is only drawn here.
            .allowsHitTesting(false)
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Preview")
            .padding(16)
            .frame(maxWidth: .infinity)
            .background {
                LinearGradient(
                    colors: isDark ? [RGB(0x0E1B2B), RGB(0x27424E), RGB(0x0B1118)].map(\.color) : [RGB(0xE9D9BF), RGB(0x9CC4C9), RGB(0xE8DECB)].map(\.color),
                    startPoint: .topLeading, endPoint: .bottomTrailing
                )
            }
    }

    /// About what each size gets on an iPhone.
    private var size: CGSize {
        switch placed?.family ?? (kind == .square ? .systemSmall : kind == .bar ? .systemMedium : .systemLarge) {
        case .systemSmall: CGSize(width: 164, height: 164)
        case .systemMedium: CGSize(width: 350, height: 164)
        case .systemExtraLarge: CGSize(width: 600, height: 320)
        default: CGSize(width: 350, height: 366)
        }
    }

    private var settings: some View {
        Section("Settings") {
            let shown = config.shownProviders(model.state).map { ProviderInfo[$0].name }
            LabeledContent(kind == .list ? "Providers" : "Provider", value: shown.isEmpty ? "None connected" : shown.formatted(.list(type: .and)))
            LabeledContent("Limit", value: config.window.map(Formats().window) ?? (config.allLimits ? "All that fit" : "Closest to running out"))
            if kind == .square { LabeledContent("Style", value: config.style == .pie ? "Pie" : "Number") }
            if kind == .list { LabeledContent("Style", value: config.listStyle == .compact ? "Compact" : "Default") }
            LabeledContent("Bar color", value: config.barColorMode == .usage ? "Usage" : "Provider")
            LabeledContent("Theme", value: config.theme.name)
            LabeledContent("Border", value: border)
            LabeledContent("Provider icon", value: config.avatarStyle == .initials ? "Initials" : "Logo")
            if config.avatarStyle == .logo {
                LabeledContent("Logo color", value: config.logoColorMode == .colored ? "Colored" : "Monochrome")
            }
            LabeledContent("Background", value: background)
            LabeledContent("Transparency", value: Formats().percent(Double(config.effectiveTransparency)))
            LabeledContent("Refresh every", value: Formats.interval(config.intervalMinutes))
            LabeledContent("Reset time", value: config.showReset ? "Shown" : "Hidden")
        }
    }

    private var border: String {
        switch config.borderStyle {
        case .standard: "Default"
        case .black: "Solid black"
        case .none: "None"
        }
    }

    private var background: String {
        guard let rgb = config.background, let choice = WidgetBackground.allCases.first(where: { $0.rgb == rgb }) else { return "Automatic" }
        return choice.rawValue.capitalized
    }

    private var steps: some View {
        Section(placed == nil ? "How to add it" : "How to change it") {
            if placed == nil {
                step(1, "Touch and hold an empty spot on your Home Screen.")
                step(2, "Tap Edit, then Add Widget.")
                step(3, "Search for AI Glances and choose \(kind.name).")
                step(4, "To pick its provider, theme, colors and interval, touch and hold the widget and tap Edit Widget.")
            } else {
                step(1, "Touch and hold the widget on your Home Screen.")
                step(2, "Tap Edit Widget to change these settings, or Remove Widget.")
            }
        }
    }

    private func step(_ number: Int, _ text: String) -> some View {
        Label { Text(text) } icon: { Image(systemName: "\(number).circle.fill").foregroundStyle(.tint) }
    }

    private var notes: some View {
        Section("Good to know") {
            Text("iOS decides when a widget refreshes: often every 15 to 60 minutes, and less for one you rarely look at. The interval is the shortest time between refreshes, and doubles in Low Power Mode. The refresh button works right away.")
            Text("iOS doesn't let your wallpaper show through a widget's own background, so transparency only softens its color. With Clear or Tinted icons, iOS draws real Liquid Glass and picks the colors itself.")
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
    }
}
