import SwiftUI

/// The whole app: what is connected, and the widgets on the Home Screen.
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var margin: CGFloat?
    @State private var problem: String?

    var body: some View {
        @Bindable var model = model
        NavigationStack {
            List {
                if model.isLoaded {
                    if model.state.server?.isDemo == true { demo }
                    // The server comes first until there is something for a widget to show.
                    if hasConnection {
                        widgets
                        server
                        connected
                        group("Not connected", disconnected)
                    } else {
                        server
                        group("Or use an API key", disconnected.filter { $0.adapter != nil })
                        group("Only through the server", disconnected.filter { $0.adapter == nil })
                        widgets
                    }
                    about
                }
            }
            // Keeps lines readable on an iPad.
            .contentMargins(.horizontal, margin, for: .scrollContent)
            .onGeometryChange(for: CGFloat.self, of: \.size.width) { margin = $0 > 740 ? ($0 - 700) / 2 : nil }
            .refreshable { await model.refresh(force: true) }
            .navigationTitle("AI Glances")
            // A large title stays at the left edge, far from a narrower list.
            .navigationBarTitleDisplayMode(margin == nil ? .automatic : .inline)
            .toolbar {
                if hasConnection {
                    ToolbarItem(placement: .primaryAction) {
                        if model.isRefreshing {
                            ProgressView()
                        } else {
                            Button("Refresh", systemImage: "arrow.clockwise") { Task { await model.refresh(force: true) } }
                        }
                    }
                }
            }
        }
        .sheet(item: $model.sheet) { sheet in
            switch sheet {
            case .server(let link): ServerView(link: link)
            case .provider(let id): ProviderView(info: ProviderInfo[id])
            case .add(let kind): WidgetGuideView(kind: kind, placed: nil)
            case .widget(let widget): WidgetGuideView(kind: widget.config.kind, placed: widget)
            }
        }
    }

    private var hasConnection: Bool { model.state.server != nil || !model.state.accounts.isEmpty }

    private var sortedProviders: [ProviderInfo] {
        ProviderInfo.all.sorted { $0.name.caseInsensitiveCompare($1.name) == .orderedAscending }
    }

    private var disconnected: [ProviderInfo] {
        sortedProviders.filter { model.state.accounts[$0.id] == nil }
    }

    /// Says at the top that nothing below is real, with the way out.
    private var demo: some View {
        Section {
            VStack(alignment: .leading, spacing: 4) {
                Label("You're in the demo", systemImage: "theatermasks.fill").font(.headline).accessibilityAddTraits(.isHeader)
                Text(Texts.demo + (model.state.accounts.values.contains { !$0.fromServer } ? " Only providers with your own key show real figures." : ""))
                    .font(.subheadline)
            }
            Button("Leave demo") { Task { problem = await model.leaveDemo() } }.fontWeight(.semibold)
            if let problem { ProblemText(problem) }
        }
        .listRowBackground(Color.accentColor.opacity(0.15))
    }

    private var widgets: some View {
        Section {
            ForEach(model.widgets) { widget in
                Row(title(widget.config), summary(widget.config)) { KindGlyph(kind: widget.config.kind) } action: { model.sheet = .widget(widget) }
            }
            HStack(spacing: 8) {
                ForEach(WidgetKind.allCases, id: \.self) { kind in
                    Button { model.sheet = .add(kind) } label: {
                        VStack(spacing: 8) {
                            KindGlyph(kind: kind)
                            Text(kind.name).font(.subheadline.weight(.medium)).foregroundStyle(.primary)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 12)
                        .background(.quaternary.opacity(0.5), in: .rect(cornerRadius: 14))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Add \(kind.name) widget")
                }
            }
        } header: {
            Text("Widgets")
        } footer: {
            Text(footer)
        }
    }

    private var footer: String {
        guard hasConnection else { return "Pick a shape to see it and how to add it. Connect your server or a provider first, so that it has something to show." }
        let start = model.widgets.isEmpty ? "Nothing on your Home Screen yet. Pick a shape to see how to add it. " : ""
        return start + "iOS decides when widgets refresh. The refresh button on a widget works right away."
    }

    private func title(_ config: WidgetConfig) -> String {
        let shown = config.shownProviders(model.state)
        return switch shown.count {
        case 0: "No provider yet"
        case 1: ProviderInfo[shown[0]].name
        default: "\(shown.count) providers"
        }
    }

    private func summary(_ config: WidgetConfig) -> String {
        "\(config.kind.name) · \(config.theme.name) · every \(Formats.interval(config.intervalMinutes))"
    }

    private var server: some View {
        Section("Companion server") {
            let server = model.state.server
            let problem = server.flatMap { server in server.error?.serverProblem(server.url) }
            Row(
                server.map { $0.isDemo ? Formats.demo : shortAddress($0.url) } ?? "Set up the server",
                server?.isDemo == true ? server!.summary
                    : problem ?? server?.fetchedAt.map(Formats().updated) ?? "All your providers with one connection",
                isProblem: problem != nil
            ) {
                Glyph(isActive: true) { Image(systemName: "server.rack").font(.subheadline) }
            } action: {
                model.sheet = .server(nil)
            }
        }
    }

    private var connected: some View {
        Section("Connected") {
            ForEach(sortedProviders.filter { model.state.accounts[$0.id] != nil }) { info in
                let record = model.state.usage[info.id]
                VStack(alignment: .leading, spacing: 12) {
                    let problem = problem(info.id, record)
                    let updated = [model.state.isDemo(info.id) ? Formats.demo : nil, record?.fetchedAt.map(Formats().updated)].compactMap { $0 }
                    Row(info.name, problem ?? updated.joined(separator: " · "), isProblem: problem != nil) {
                        Monogram(info: info)
                    } action: {
                        model.sheet = .provider(info.id)
                    }
                    ForEach(Array((record?.report?.meters ?? []).enumerated()), id: \.offset) { MeterRow(meter: $0.element) }
                }
                .padding(.vertical, 4)
            }
        }
    }

    private func problem(_ id: ProviderId, _ record: UsageRecord?) -> String? {
        let server = model.state.accounts[id]?.fromServer == true ? model.state.server : nil
        // What is wrong with the server itself is said once, on the server.
        if server?.error != nil { return record?.fetchedAt.map { "Can't refresh, from \(Formats().time($0))" } ?? "Can't refresh" }
        return record?.problem(server: server)
    }

    @ViewBuilder private func group(_ title: String, _ providers: [ProviderInfo]) -> some View {
        if !providers.isEmpty {
            Section(title) {
                ForEach(providers) { info in
                    Row(info.name, model.state.server?.missing[info.id] ?? info.route.text) {
                        Monogram(info: info, isActive: info.adapter != nil)
                    } action: {
                        model.sheet = .provider(info.id)
                    }
                }
            }
        }
    }

    private static let privacy = URL(string: "https://github.com/igoramadas/ai-glances/blob/master/PRIVACY.md")!
    private static let source = URL(string: "https://github.com/igoramadas/ai-glances")!

    private var about: some View {
        Section {
            Link("Privacy policy", destination: Self.privacy)
                .accessibilityHint("Opens in browser")
            Link("Source code", destination: Self.source)
                .accessibilityHint("Opens in browser")
        } header: {
            Text("About")
        } footer: {
            if let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String {
                Text("Version \(version)")
            }
        }
    }
}

func shortAddress(_ url: String) -> String { url.components(separatedBy: "://").last ?? url }
