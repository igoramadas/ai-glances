import Observation
import SwiftUI
import WidgetKit

/// A widget on the Home Screen, with the settings iOS keeps for it.
struct PlacedWidget: Identifiable, Equatable {
    var id: Int
    var config: WidgetConfig
    var family: WidgetFamily
}

@MainActor @Observable
final class AppModel {
    enum Sheet: Identifiable, Equatable {
        case server(SetupLink?)
        case provider(ProviderId)
        case add(WidgetKind)
        case widget(PlacedWidget)

        var id: String {
            switch self {
            case .server(let link): "server \(link?.url ?? "")"
            case .provider(let id): "provider \(id)"
            case .add(let kind): "add \(kind)"
            case .widget(let widget): "widget \(widget.id)"
            }
        }
    }

    private(set) var state = AppState()
    private(set) var widgets: [PlacedWidget] = []
    private(set) var isLoaded = false
    var isRefreshing: Bool { refreshes > 0 }
    var sheet: Sheet?

    private var refreshes = 0
    private var hasStarted = false
    private let currentRepository: () -> UsageRepository
    private var repository: UsageRepository { currentRepository() }

    init(repository: @escaping () -> UsageRepository = { AppGroup.repository }) { currentRepository = repository }

    /// The app came to the front. Reloads that it asks for now don't count against the widgets' budget.
    func activate() async {
        if !hasStarted {
            hasStarted = true
            await start()
        }
        await reload()
        // The server itself reads each provider at most every 5 minutes.
        let last = state.usage.values.compactMap(\.attemptedAt).min() ?? .distantPast
        if state.server != nil || !state.accounts.isEmpty, Date.now.timeIntervalSince(last) > 5 * 60 { await refresh() }
    }

    private func start() async {
        #if DEBUG
        do { try await DemoMode.start(ProcessInfo.processInfo.arguments) } catch { print("The demo could not start: \(error)") }
        WidgetCenter.shared.reloadAllTimelines()
        if DemoMode.isOn { return }
        #endif
        if !AppGroup.store.exists {
            try? Keychain().removeAll()
            _ = try? AppGroup.store.update { _ in }
        }
    }

    func open(_ url: URL) {
        switch AppLink(url) {
        case .server(let link): sheet = .server(link)
        case .provider(let id): sheet = .provider(id)
        case nil: break
        }
    }

    /// The user asks with `force`, which also counts while an automatic refresh runs: that one can bring the server's cached
    /// figures. The repository lets repeated requests share one answer.
    func refresh(force: Bool = false) async {
        guard force || !isRefreshing else { return }
        refreshes += 1
        // What went wrong is saved with each provider, which is where it is shown.
        try? await repository.refreshAll(force: force)
        refreshes -= 1
        await changed()
    }

    /// Returns what went wrong, or nil.
    func connect(_ info: ProviderInfo, key: String, allowance: Int?) async -> String? {
        await attempt { try await self.repository.connect(info.id, key: key, monthlyAllowance: allowance)?.keyProblem }
    }

    func connectServer(_ url: String, token: String, isRelay: Bool) async -> String? {
        await attempt {
            var error = try await self.repository.connectServer(url, token: token, isRelay: isRelay)
            // While iOS asks for access to the local network, it already refuses the request that made it ask.
            for _ in 0..<5 where error == .offline && isLocal(url) {
                try await Task.sleep(for: .seconds(2))
                error = try await self.repository.connectServer(url, token: token, isRelay: isRelay)
            }
            return error?.serverProblem(url)
        }
    }

    func disconnect(_ id: ProviderId) async -> String? {
        await attempt {
            try await self.repository.disconnect(id)
            return nil
        }
    }

    /// Also ends the demo. The server from before it then comes back, and its figures may be old.
    func disconnectServer() async -> String? {
        let problem = await attempt {
            try await self.repository.disconnectServer()
            return nil
        }
        if problem == nil, state.server != nil { Task { await refresh() } }
        return problem
    }

    /// Ends the demo without touching a real server if it has already ended.
    func leaveDemo() async -> String? {
        let problem = await attempt {
            try await self.repository.leaveDemo()
            return nil
        }
        if problem == nil, state.server != nil { Task { await refresh() } }
        return problem
    }

    func setAllowance(_ id: ProviderId, _ allowance: Int?) async -> String? {
        await attempt {
            try await self.repository.setAllowance(id, allowance)
            return nil
        }
    }

    func setProviderColor(_ id: ProviderId, _ rgb: Int?) async -> String? {
        await attempt {
            try AppGroup.store.update { $0.providerColors[id] = rgb }
            return nil
        }
    }

    private func attempt(_ action: () async throws -> String?) async -> String? {
        do {
            let problem = try await action()
            if problem == nil { await changed() }
            return problem
        } catch {
            return "This couldn't be saved on this device. Try again."
        }
    }

    private func changed() async {
        await reload()
        WidgetCenter.shared.reloadAllTimelines()
    }

    private func reload() async {
        if let state = try? AppGroup.store.read() { self.state = state }
        if let placed = try? await WidgetCenter.shared.currentConfigurations() {
            let found = placed.compactMap { info -> (WidgetConfig, WidgetFamily)? in
                guard let kind = WidgetKind(rawValue: info.kind) else { return nil }
                let config = switch kind {
                case .square: info.widgetConfigurationIntent(of: SquareIntent.self)?.config
                case .bar: info.widgetConfigurationIntent(of: BarIntent.self)?.config
                case .list: info.widgetConfigurationIntent(of: ListIntent.self)?.config
                }
                return (config ?? WidgetConfig(kind: kind, allLimits: kind == .bar), info.family)
            }
            widgets = found.enumerated().map { PlacedWidget(id: $0.offset, config: $0.element.0, family: $0.element.1) }
        }
        isLoaded = true
    }
}
