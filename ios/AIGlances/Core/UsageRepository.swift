import Foundation

/// Connects providers and the companion server, and keeps one shared reading per provider, however many widgets show it.
/// A key the user added for a provider wins over the server.
actor UsageRepository {
    private static let defaultPause: TimeInterval = 15 * 60

    nonisolated let store: StateStore
    private let credentials: any CredentialStore
    private let http: any Http
    private let now: @Sendable () -> Date
    private let adapter: @Sendable (ProviderId) -> UsageAdapter?

    /// The server is asked for all its providers at once, under the name nil.
    private var running: [ProviderId?: Task<Void, any Error>] = [:]
    private var forcedServer: Task<Void, any Error>?

    init(
        store: StateStore, credentials: any CredentialStore, http: any Http,
        now: @escaping @Sendable () -> Date = { Date() },
        adapter: @escaping @Sendable (ProviderId) -> UsageAdapter? = { ProviderInfo[$0].adapter }
    ) {
        self.store = store
        self.credentials = credentials
        self.http = http
        self.now = now
        self.adapter = adapter
    }

    /// Refreshes `ids` and returns when all are done. A provider that is already being refreshed is not asked twice; this
    /// call waits for that answer instead. One request covers all providers that come from the server.
    func refresh(_ ids: some Sequence<ProviderId>, force: Bool = false) async throws {
        let accounts = try store.read().accounts
        var names = Set<ProviderId?>()
        for id in ids { names.insert(accounts[id]?.fromServer == true ? nil : id) }
        try await start(names, force: force)
    }

    /// Refreshes everything that is connected. The server is asked even when none of its providers is set up yet.
    /// With `force`, it reads its providers again instead of using its cache.
    func refreshAll(force: Bool = false) async throws {
        let state = try store.read()
        var names: Set<ProviderId?> = Set(state.accounts.filter { !$0.value.fromServer }.keys.map { $0 })
        if state.server != nil { names.insert(nil) }
        try await start(names, force: force)
    }

    private func start(_ names: Set<ProviderId?>, force: Bool = false) async throws {
        let tasks = names.map { name in
            if name == nil {
                if let forcedServer { return forcedServer }
                if force {
                    let current = running[nil]
                    let task = Task {
                        defer { forcedServer = nil }
                        _ = await current?.result
                        try await askServer(force: true)
                    }
                    forcedServer = task
                    return task
                }
            }
            if let task = running[name] { return task }
            // Not a child of the caller, so that a widget that gives up doesn't stop the others' refresh.
            let task = Task {
                defer { running[name] = nil }
                if let name { try await refreshOne(name) } else { try await askServer(force: false) }
            }
            running[name] = task
            return task
        }
        for task in tasks { try await task.value }
    }

    /// Checks `key` with the provider and saves it only when it works. Returns what went wrong, or nil.
    func connect(_ id: ProviderId, key: String, monthlyAllowance: Int?) async throws -> UsageError? {
        guard let adapter = adapter(id) else { return .noAccess }
        let time = now()
        let report: UsageReport
        do {
            report = try await adapter(UsageRequest(key: key, now: time, monthlyAllowance: monthlyAllowance), http)
        } catch let failure as UsageFailure {
            return failure.error
        }
        try credentials.set(id.keyName, key)
        try store.update {
            $0.accounts[id] = Account(connectedAt: time, monthlyAllowance: monthlyAllowance)
            $0.usage[id] = UsageRecord(report: report, fetchedAt: time, attemptedAt: time)
        }
        return nil
    }

    /// Deletes the key for `id`. The server takes over when it has this provider.
    func disconnect(_ id: ProviderId) async throws {
        try credentials.remove(id.keyName)
        let state = try store.update {
            $0.accounts[id] = nil
            $0.usage[id] = nil
        }
        if state.server != nil { try await start([nil]) }
    }

    /// Nil shows the amount used instead of a percentage.
    func setAllowance(_ id: ProviderId, _ allowance: Int?) throws {
        try store.update {
            $0.accounts[id]?.monthlyAllowance = allowance
            $0.usage[id]?.report?.measure(against: allowance)
        }
    }

    /// Checks the server at `url` and saves it only when it answers. Returns what went wrong, or nil. The demo needs no
    /// `token` and no connection. With `isRelay`, `token` is a relay code.
    func connectServer(_ url: String, token: String, isRelay: Bool = false) async throws -> UsageError? {
        let time = now()
        if url == DemoServer.address {
            try store.update { $0.startDemo(at: time) }
            return nil
        }
        // Our relay's address is never a server's own, and a relay code must not be sent there.
        let server = Server(url: url, connectedAt: time, isRelay: isRelay || url == Relay.url)
        let readings: [ProviderId: ServerReading]
        do {
            readings = try await CompanionServer.fetch(url, token: token, isRelay: server.isRelay, now: time, http: http)
        } catch let failure as UsageFailure {
            return failure.error
        }
        let state = try store.read()
        for old in [state.server, state.paused?.server].compactMap({ $0 }) where !old.isDemo && old.keyName != server.keyName {
            try credentials.remove(old.keyName)
        }
        try credentials.set(server.keyName, token)
        try store.update {
            // The demo's figures are no last figures of this server.
            if $0.server?.isDemo == true { $0.removeServer() }
            $0.server = server
            $0.take(readings, at: time, fetchedAt: fetchedAt(server, readings))
        }
        return nil
    }

    /// The relay's answer is as old as its upload, which the newest reading is closest to. Nil means now.
    private func fetchedAt(_ server: Server, _ readings: [ProviderId: ServerReading]) -> Date? {
        server.isRelay ? readings.values.compactMap(\.readAt).max() : nil
    }

    /// Deletes the server's token. The demo has none: when it ends, the server from before is connected again.
    func disconnectServer() throws {
        if let server = try store.read().server, !server.isDemo { try credentials.remove(server.keyName) }
        try store.update { $0.removeServer() }
    }

    /// Ends the demo and restores any server from before it. Calling it again after the demo has ended does nothing.
    func leaveDemo() throws {
        try store.update { if $0.server?.isDemo == true { $0.removeServer() } }
    }

    private func askServer(force: Bool) async throws {
        guard let server = try store.read().server else { return }
        let time = now()
        if server.isDemo {
            try store.update { if $0.server?.isDemo == true { $0.refreshDemo(at: time) } }
            return
        }
        let outcome: Result<([ProviderId: ServerReading], Date?), UsageFailure>
        if let token = try credentials.get(server.keyName) {
            do {
                let readings = try await CompanionServer.fetch(
                    server.url, token: token, isRelay: server.isRelay, now: time, http: http, force: force
                )
                outcome = .success((readings, fetchedAt(server, readings)))
            } catch let failure as UsageFailure {
                outcome = .failure(failure)
            }
        } else {
            outcome = .failure(UsageFailure(error: .signIn))
        }
        try store.update {
            // The server was disconnected or replaced while this ran.
            guard $0.server?.connectedAt == server.connectedAt else { return }
            switch outcome {
            case .success(let (readings, fetched)): $0.take(readings, at: time, fetchedAt: fetched)
            case .failure(let failure): $0.failServer(failure.error, at: time)
            }
        }
    }

    private func refreshOne(_ id: ProviderId) async throws {
        let state = try store.read()
        guard let account = state.accounts[id], let adapter = adapter(id) else { return }
        let previous = state.usage[id] ?? UsageRecord()
        let time = now()
        // The provider asked for a pause; asking again sooner only makes it longer.
        if let retryAt = previous.retryAt, time < retryAt { return }

        var record = previous
        record.attemptedAt = time
        do {
            guard let key = try credentials.get(id.keyName) else { throw UsageFailure(error: .signIn) }
            let request = UsageRequest(
                key: key, now: time, identity: previous.report?.identity, monthlyAllowance: account.monthlyAllowance
            )
            record = UsageRecord(report: try await adapter(request, http), fetchedAt: time, attemptedAt: time)
        } catch let failure as UsageFailure {
            record.error = failure.error
            record.retryAt = failure.error == .rateLimited ? time + (failure.retryAfter ?? Self.defaultPause) : nil
        }
        let result = record
        try store.update {
            // The provider was disconnected, or connected with another key, while this ran.
            guard let current = $0.accounts[id], current.connectedAt == account.connectedAt else { return }
            $0.usage[id] = result
            // The user changed the allowance while this ran.
            if current.monthlyAllowance != account.monthlyAllowance { $0.usage[id]?.report?.measure(against: current.monthlyAllowance) }
        }
    }
}
