import Foundation

/// Stands in for a companion server while "demo" is its address: made-up figures, without any request. They start near
/// those of the real server's own demo, and every refresh moves them on: limits fill up until they reset, balances fall.
enum DemoServer {
    /// Typed as the server's address, this starts the demo. A server with this name needs its full address: http://demo:8377.
    static let address = "demo"

    private static let topUp = 20.0

    /// Where a limit starts, give or take `spread`. `allowance` is what 100% stands for, when the provider says so.
    private struct Limit {
        var window: UsageWindow
        var percent: Double
        var hoursLeft: Double
        var scope: String?
        var allowance: Amount?
        var spread = 8.0

        init(_ window: UsageWindow, _ percent: Double, _ hoursLeft: Double, _ scope: String? = nil, allowance: Amount? = nil, spread: Double = 8) {
            (self.window, self.percent, self.hoursLeft, self.scope, self.allowance, self.spread) =
                (window, percent, hoursLeft, scope, allowance, spread)
        }

        var length: TimeInterval {
            switch window {
            case .fiveHour: 5 * 3600
            case .daily: 24 * 3600
            case .weekly: 7 * 24 * 3600
            case .monthly, .balance: 30 * 24 * 3600
            }
        }
    }

    private static let limits: [ProviderId: [Limit]] = [
        .claude: [Limit(.fiveHour, 42, 2.2), Limit(.weekly, 68, 72)],
        .chatgpt: [Limit(.fiveHour, 87, 1.3, spread: 2), Limit(.weekly, 34, 120)],
        .antigravity: [
            Limit(.fiveHour, 12, 3.4, "Gemini"), Limit(.weekly, 23, 96, "Gemini"),
            Limit(.fiveHour, 35, 3.4, "Claude and GPT"), Limit(.weekly, 61, 96, "Claude and GPT"),
        ],
        .copilot: [Limit(.monthly, 96, 200, allowance: Amount(value: 7000, isUsed: true), spread: 3)],
        .openCodeGo: [Limit(.fiveHour, 18, 2.8), Limit(.weekly, 51, 60), Limit(.monthly, 44, 290)],
        .commandCode: [Limit(.fiveHour, 12, 3.3), Limit(.weekly, 23, 96), Limit(.monthly, 18, 456)],
        .deepSeek: [],
        .zai: [Limit(.fiveHour, 45, 4.2), Limit(.weekly, 34, 120)],
        .devin: [Limit(.daily, 73, 11), Limit(.weekly, 41, 59)],
        .capy: [Limit(.monthly, 36, 250, "Credits"), Limit(.monthly, 58, 250, "Machine time"), Limit(.monthly, 12, 250, "Reviews")],
        .grok: [
            Limit(.weekly, 57, 101), Limit(.monthly, 24, 290, "Pay as you go", allowance: Amount(value: 50, currency: "USD", isUsed: true)),
        ],
        .openrouter: [
            Limit(.daily, 40, 14, allowance: Amount(value: 5, currency: "USD", isUsed: true)),
            Limit(.weekly, 54, 82, allowance: Amount(value: 25, currency: "USD", isUsed: true)),
            Limit(.monthly, 63, 260, allowance: Amount(value: 100, currency: "USD", isUsed: true)),
        ],
    ]

    private static let balances: [ProviderId: Double] = [.deepSeek: 12.4, .devin: 18.5]

    /// What a refresh at `now` brings, after what the `previous` one did. `isFixed` leaves out all chance, for screenshots.
    static func readings(_ previous: [ProviderId: UsageRecord], at now: Date, isFixed: Bool = false) -> [ProviderId: ServerReading] {
        var readings: [ProviderId: ServerReading] = [:]
        for (id, limits) in limits {
            readings[id] = ServerReading(report: report(id, limits, previous[id], now, isFixed), readAt: now)
        }
        // One provider shows what a problem looks like. Its last figures stay as they were.
        readings[.zai] = ServerReading(
            report: previous[.zai]?.report == nil ? readings[.zai]?.report : nil, readAt: now - 2 * 3600, error: .onServer,
            message: "An example of a problem: the key on the server was rejected."
        )
        readings[.meta] = ServerReading(error: .onServer, message: "An example of a provider that isn't set up.", isMissing: true)
        return readings
    }

    private static func report(_ id: ProviderId, _ limits: [Limit], _ record: UsageRecord?, _ now: Date, _ isFixed: Bool) -> UsageReport {
        let old = record?.report?.meters ?? []
        var resets: [UsageWindow: Date] = [:]
        var meters = limits.enumerated().map { index, limit in
            let before = old.indices.contains(index) && old[index].window == limit.window ? old[index] : nil
            let reset = resets[limit.window] ?? reset(limit, before?.resetsAt, now, isFixed)
            resets[limit.window] = reset
            let percent = min(max(percent(limit, before, reset, record?.attemptedAt ?? now, now, isFixed).rounded(), 0), 100)
            var amount = limit.allowance
            if let whole = amount?.value { amount?.value = whole * percent / 100 }
            return Meter(window: limit.window, percent: percent, amount: amount, resetsAt: reset, scope: limit.scope)
        }
        let balance: Double? = if id == .capy {
            // Paid with the same credits as its first limit counts.
            100 - (meters[0].percent ?? 0)
        } else {
            balances[id].map { Self.balance($0, old.last?.amount?.value, isFixed) }
        }
        if let balance { meters.append(Meter(window: .balance, amount: Amount(value: balance, currency: "USD"))) }
        return UsageReport(meters: meters)
    }

    /// The end of the period that `now` is in. A provider's limits for the same window share it.
    private static func reset(_ limit: Limit, _ before: Date?, _ now: Date, _ isFixed: Bool) -> Date {
        if isFixed { return now + limit.hoursLeft * 3600 }
        let first = now.timeIntervalSince1970 + limit.hoursLeft * 3600 * .random(in: 0.9...1.1)
        let at = before ?? Date(timeIntervalSince1970: (first / 600).rounded(.down) * 600)
        let passed = now.timeIntervalSince(at)
        // Also right after the clock was changed.
        return passed < 0 && passed >= -limit.length ? at : at + ((passed / limit.length).rounded(.down) + 1) * limit.length
    }

    private static func percent(_ limit: Limit, _ before: Meter?, _ reset: Date, _ last: Date, _ now: Date, _ isFixed: Bool) -> Double {
        if isFixed { return limit.percent }
        // How full it is at its reset, when it goes on like it started.
        let end = min(100, limit.percent / (1 - limit.hoursLeft * 3600 / limit.length))
        guard let old = before?.percent else { return limit.percent + .random(in: -limit.spread...limit.spread) }
        if before?.resetsAt != reset { return end * (1 - reset.timeIntervalSince(now) / limit.length) * .random(in: 0.6...1) }
        let step = switch limit.window {
        case .fiveHour: Int.random(in: 1...3)
        case .daily: Int.random(in: 0...2)
        default: Int.random(in: 0...1)
        }
        let passed = max(0, now.timeIntervalSince(last)) / reset.timeIntervalSince(min(last, now))
        return old + Double(step) + max(0, end - old) * passed * .random(in: 0.5...1.5)
    }

    private static func balance(_ start: Double, _ before: Double?, _ isFixed: Bool) -> Double {
        if isFixed { return start }
        let value = before.map { $0 - .random(in: 0.05...0.6) } ?? start + .random(in: -2...2)
        return ((value < 1 ? value + topUp : value) * 100).rounded() / 100
    }
}

extension AppState {
    /// Whether the figures of `id` are made up. A provider with its own key shows real ones, also during the demo.
    func isDemo(_ id: ProviderId) -> Bool { server?.isDemo == true && accounts[id]?.fromServer == true }

    /// Starts the demo in place of the server. A real one is kept for `removeServer`.
    mutating func startDemo(at time: Date) {
        if let server, !server.isDemo {
            let ids = accounts.filter(\.value.fromServer)
            paused = PausedServer(server: server, accounts: ids, usage: usage.filter { ids[$0.key] != nil })
        }
        removeServerAccounts()
        server = Server(url: DemoServer.address, connectedAt: time)
        refreshDemo(at: time)
    }

    mutating func refreshDemo(at time: Date) {
        take(DemoServer.readings(usage.filter { isDemo($0.key) }, at: time), at: time)
    }
}
