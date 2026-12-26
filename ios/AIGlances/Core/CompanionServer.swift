import Foundation

/// What the server says about one provider. `report` can be older than `error`.
struct ServerReading: Equatable, Sendable {
    var report: UsageReport?
    var readAt: Date?
    var error: UsageError?
    var message: String?
    /// The provider isn't set up on the server.
    var isMissing = false
}

/// The companion server in this repository. Its answer is described in companion/README.md.
enum CompanionServer {
    private static let maxText = 200
    private static let ids: [String: ProviderId] = [
        "claude": .claude, "chatgpt": .chatgpt, "antigravity": .antigravity, "meta": .meta, "copilot": .copilot,
        "opencode-go": .openCodeGo, "command-code": .commandCode, "deepseek": .deepSeek, "zai": .zai, "devin": .devin, "capy": .capy,
        "grok": .grok, "openrouter": .openrouter,
    ]
    private static let windows: [String: UsageWindow] = [
        "5h": .fiveHour, "daily": .daily, "weekly": .weekly, "monthly": .monthly, "balance": .balance,
    ]

    /// One request for all providers. Those this version doesn't know are left out. With `isRelay`, `url` is the relay and
    /// `token` a relay code. The relay has no way to ask the computer for fresh figures.
    static func fetch(
        _ url: String, token: String, isRelay: Bool, now: Date, http: any Http, force: Bool = false
    ) async throws -> [ProviderId: ServerReading] {
        let (root, age) = if isRelay {
            try await Relay.fetch(url, code: token, http: http)
        } else {
            (try await http.getJson("\(url)/v1/usage\(force ? "?refresh=1" : "")", key: token), 0.0)
        }
        guard root.number("version") == 1, let generatedAt = root.date("generatedAt"), let providers = root.objects("providers")
        else { throw UsageFailure(error: .unreadable) }
        var readings: [ProviderId: ServerReading] = [:]
        for provider in providers {
            guard let id = provider.text("id").flatMap({ ids[$0] }) else { continue }
            // The server's clock may be off, so only the age of a reading counts.
            let readAt = provider.date("readAt").map { now - age - max(0, generatedAt.timeIntervalSince($0)) }
            readings[id] = reading(provider, readAt)
        }
        return readings
    }

    private static func reading(_ provider: JSONValue, _ readAt: Date?) -> ServerReading {
        let meters = (provider.objects("limits") ?? []).compactMap(meter)
        let report = readAt != nil && !meters.isEmpty ? UsageReport(meters: meters) : nil
        guard let error = provider.object("error") else {
            return ServerReading(report: report, readAt: readAt, error: report == nil ? .unreadable : nil)
        }
        let code = error.text("code")
        let kind: UsageError = switch code {
        case "sign_in", "outdated", "not_configured": .onServer
        case "no_access": .noAccess
        case "rate_limited": .rateLimited
        case "unreadable": .unreadable
        default: .unavailable
        }
        return ServerReading(
            report: report, readAt: readAt, error: kind, message: error.text("message").map { String($0.prefix(maxText)) },
            isMissing: code == "not_configured"
        )
    }

    private static func meter(_ limit: JSONValue) -> Meter? {
        guard let window = limit.text("window").flatMap({ windows[$0] }) else { return nil }
        let percent = limit.number("usedPercent")
        var amount: Amount?
        if let given = limit.object("amount") {
            guard let value = given.number("value") else { return nil }
            let unit = given.text("unit")
            amount = Amount(value: value, currency: unit == "credits" ? nil : unit, isUsed: given.text("kind") == "used")
        }
        if percent == nil && amount == nil { return nil }
        return Meter(
            window: window, percent: percent, amount: amount, resetsAt: limit.date("resetsAt"),
            toolsOnly: limit.bool("toolsOnly") == true, scope: limit.text("scope").map { String($0.prefix(maxText)) }
        )
    }
}
