import Foundation

struct UsageRequest: Sendable {
    var key: String
    var now: Date
    /// `UsageReport.identity` of the previous reading with this key.
    var identity: String?
    var monthlyAllowance: Int?
}

/// Reads one provider's usage. Everything a provider can change without notice (address, response shape) stays inside its
/// adapter. Figures are passed on as reported and never estimated. Throws a `UsageFailure` for every expected failure.
typealias UsageAdapter = @Sendable (UsageRequest, any Http) async throws -> UsageReport

private let unreadable = UsageFailure(error: .unreadable)
private let noAccess = UsageFailure(error: .noAccess)

private func required<T>(_ value: T?) throws -> T {
    guard let value else { throw unreadable }
    return value
}

private func encoded(_ text: String) -> String {
    text.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-._~"))) ?? ""
}

/// Official: https://docs.github.com/en/rest/billing/usage, with a fine-grained token that has the "Plan" read
/// permission. GitHub reports the AI credits used this month but not the plan's allowance, so there is a percentage only
/// when the user typed that in. Seats paid by an organization are not included.
enum Copilot {
    private static let base = "https://api.github.com"
    private static let headers = ["X-GitHub-Api-Version": "2026-03-10"]

    static let fetch: UsageAdapter = { request, http in
        var login = request.identity
        if login == nil { login = try await http.getJson("\(base)/user", key: request.key, headers: headers).text("login") }
        let user = try required(login)
        // GitHub counts in UTC months. Asking for the month explicitly keeps the figure and its reset in step.
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        let month = calendar.dateComponents([.year, .month], from: request.now)
        let start = try required(calendar.date(from: month))
        let url = "\(base)/users/\(encoded(user))/settings/billing/ai_credit/usage?year=\(month.year!)&month=\(month.month!)"
        let items = try required(try await http.getJson(url, key: request.key, headers: headers).objects("usageItems"))
        let used = try items.filter { $0.text("unitType")?.lowercased() == "ai-credits" }
            .reduce(0.0) { $0 + (try required($1.number("grossQuantity"))) }
        return UsageReport(
            meters: [
                Meter(
                    window: .monthly,
                    percent: request.monthlyAllowance.flatMap { $0 > 0 ? used / Double($0) * 100 : nil },
                    amount: Amount(value: used, isUsed: true),
                    resetsAt: calendar.date(byAdding: .month, value: 1, to: start)
                ),
            ],
            identity: user
        )
    }
}

/// Official: the "Usage" section of https://opencode.ai/docs/go/ documents this endpoint for use in other clients.
enum OpenCodeGo {
    private static let windows: [(String, UsageWindow)] = [("rolling", .fiveHour), ("weekly", .weekly), ("monthly", .monthly)]

    static let fetch: UsageAdapter = { request, http in
        let root = try await http.getJson("https://opencode.ai/inference/go/v1/usage", key: request.key)
        let usage = try required(root.object("usage"))
        let meters = try windows.compactMap { name, window -> Meter? in
            guard let meter = usage.object(name) else { return nil }
            return Meter(window: window, percent: try required(meter.number("percent")), resetsAt: meter.date("resetsAt"))
        }
        if meters.isEmpty { throw unreadable }
        return UsageReport(meters: meters)
    }
}

/// Official: https://api-docs.deepseek.com/api/get-user-balance. DeepSeek is pay-as-you-go, so there are no usage windows,
/// only the money left.
enum DeepSeek {
    static let fetch: UsageAdapter = { request, http in
        let root = try await http.getJson("https://api.deepseek.com/user/balance", key: request.key)
        let amounts = try required(root.objects("balance_infos")).map {
            Amount(value: try required($0.number("total_balance")), currency: try required($0.text("currency")))
        }
        if amounts.isEmpty { throw unreadable }
        // An account can hold two currencies; the one with money in it comes first.
        let sorted = amounts.filter { $0.value > 0 } + amounts.filter { $0.value <= 0 }
        return UsageReport(meters: sorted.map { Meter(window: .balance, amount: $0) })
    }
}

/// Unofficial: the key is the documented API key, but these billing routes are only used by Command Code's own CLI and are
/// not in its docs. Observed in CodexBar and ai-usagebar, December 2026.
enum CommandCode {
    private static let base = "https://api.commandcode.ai/alpha"

    static let fetch: UsageAdapter = { request, http in
        // Team members' figures are scoped to an organization; a personal account has none ("").
        var identity = request.identity
        if identity == nil { identity = try await http.getJson("\(base)/whoami", key: request.key).object("org")?.text("id") ?? "" }
        let org = identity ?? ""
        let query = org.isEmpty ? "" : "?orgId=\(encoded(org))"

        let root = try await http.getJson("\(base)/billing/credits\(query)", key: request.key)
        let credits = root.object("credits")
        let limits = root.object("windowLimits") ?? credits?.object("windowLimits")
        var meters: [Meter] = []
        if let limit = limits?.object("fiveHour") { meters.append(try spend(.fiveHour, limit)) }
        if let limit = limits?.object("weekly") { meters.append(try spend(.weekly, limit)) }
        if let credits, let left = credits.number("monthlyCredits") {
            let reset = try await periodEnd(request, http, query)
            // Without the size of the grant there is no honest percentage, only what is left.
            if let granted = credits.number("monthlyCreditsGranted"), granted > 0 {
                meters.append(Meter(window: .monthly, percent: max(0, (granted - left) / granted * 100), resetsAt: reset))
            } else {
                meters.append(Meter(window: .monthly, amount: Amount(value: left, currency: "USD"), resetsAt: reset))
            }
        }
        if meters.isEmpty { throw unreadable }
        return UsageReport(meters: meters, identity: org)
    }

    /// The limits are in dollars: used out of a cap.
    private static func spend(_ window: UsageWindow, _ limit: JSONValue) throws -> Meter {
        guard let used = limit.number("used"), let cap = limit.number("cap"), cap > 0 else { throw unreadable }
        return Meter(window: window, percent: used / cap * 100, resetsAt: limit.date("resetAt"))
    }

    /// Only adds the reset time, so a failure here doesn't spoil the reading.
    private static func periodEnd(_ request: UsageRequest, _ http: any Http, _ query: String) async throws -> Date? {
        do {
            return try await http.getJson("\(base)/billing/subscriptions\(query)", key: request.key).object("data")?.date("currentPeriodEnd")
        } catch let failure as UsageFailure where failure.error != .signIn {
            return nil
        }
    }
}

/// Unofficial: the endpoint isn't in Z.ai's API docs, but Z.ai's own glm-plan-usage plugin for Claude Code calls it with
/// the same key (github.com/zai-org/zai-coding-plugins). It reads the quota without using any of it.
enum Zai {
    static let fetch: UsageAdapter = { request, http in
        let root = try await http.getJson("https://api.z.ai/api/monitor/usage/quota/limit", key: request.key)
        if root.bool("success") != true {
            // Failures come inside an HTTP 200. Codes: https://docs.z.ai/api-reference/api-code
            switch root.number("code") {
            case 401, 1000, 1001, 1002, 1003, 1004, 1005: throw UsageFailure(error: .signIn)
            case 1302, 1305: throw UsageFailure(error: .rateLimited)
            case 403, 1220, 1309: throw noAccess
            default: throw UsageFailure(error: .unavailable)
            }
        }
        let limits = try required(root.object("data")?.objects("limits"))
        // A key without a coding plan gets an empty list.
        if limits.isEmpty { throw noAccess }
        let meters = try limits.compactMap(meter).sorted { $0.window < $1.window }
        if meters.isEmpty { throw unreadable }
        return UsageReport(meters: meters)
    }

    /// Limits of a kind or length this version doesn't know are left out rather than mislabelled.
    private static func meter(_ limit: JSONValue) throws -> Meter? {
        let toolsOnly: Bool
        switch limit.text("type") {
        case "TOKENS_LIMIT", "CREDIT_LIMIT": toolsOnly = false
        case "TIME_LIMIT": toolsOnly = true
        default: return nil
        }
        let window: UsageWindow
        switch (limit.number("unit"), limit.number("number")) {
        case (3, 5): window = .fiveHour
        case (1, 1): window = .daily
        case (6, 1): window = .weekly
        case (5, 1): window = .monthly
        default: return nil
        }
        return Meter(
            window: window, percent: try required(limit.number("percentage")), resetsAt: limit.date("nextResetTime"),
            toolsOnly: toolsOnly
        )
    }
}

/// Unofficial: the key is a documented personal access token, but this address is only used by Devin's own CLI and desktop
/// app and is not in its docs. The documented consumption API is for Enterprise plans only. The answer's shape was observed
/// in tokscale and ai-usagebar, December 2026. Reading it starts no session and uses no quota.
enum Devin {
    private static let url = "https://server.codeium.com/exa.seat_management_pb.SeatManagementService/GetUserStatus"
    private static let quota = "BILLING_STRATEGY_QUOTA"

    static let fetch: UsageAdapter = { request, http in
        guard request.key.isSendable else { throw UsageFailure(error: .signIn) }
        // The request needs a client name and version. This says who really asks.
        let question = ["metadata": [
            "apiKey": request.key, "ideName": "ai-glances", "ideVersion": appVersion,
            "extensionName": "ai-glances", "extensionVersion": appVersion, "locale": "en",
        ]]
        let root = try await http.postJson(url, body: try JSONEncoder().encode(question))
        let status = try required(root.object("userStatus")?.object("planStatus"))
        let plan = status.object("planInfo")
        var meters: [Meter] = []
        if plan?.text("billingStrategy") ?? quota == quota {
            // Max has no daily limit, although the answer still has a figure for it.
            if plan?.bool("hideDailyQuota") != true, let meter = try meter(.daily, "dailyQuota", status) { meters.append(meter) }
            if let meter = try meter(.weekly, "weeklyQuota", status) { meters.append(meter) }
        }
        // Paid for on top of the plan, for use past the quota. Teams plans have only this.
        if let micros = status.number("overageBalanceMicros") {
            meters.append(Meter(window: .balance, amount: Amount(value: micros / 1_000_000, currency: "USD")))
        }
        if meters.isEmpty { throw noAccess }
        return UsageReport(meters: meters)
    }

    /// The format leaves out a figure that is zero, so a reset time without one means that nothing remains.
    private static func meter(_ window: UsageWindow, _ name: String, _ status: JSONValue) throws -> Meter? {
        let field = "\(name)RemainingPercent"
        let reset = status.number("\(name)ResetAtUnix").flatMap { $0 > 0 ? Date(timeIntervalSince1970: $0) : nil }
        if status[field] == nil && reset == nil { return nil }
        let remaining = status[field] == nil ? 0 : try required(status.number(field))
        return Meter(window: window, percent: max(0, 100 - remaining), resetsAt: reset)
    }
}

/// Official: https://docs.capy.ai/api-reference/usage/get-usage-balance, with an API key that can reach the whole
/// organization. Credits are one balance in dollars, from the plan and from purchases. The answer doesn't tell the two
/// apart, so the percentage is of both.
enum Capy {
    /// The included allowances this version knows, by "feature". Named like on the companion server.
    private static let included = ["machine_minutes": "Machine time", "review_credits": "Reviews"]

    static let fetch: UsageAdapter = { request, http in
        let root = try await http.getJson("https://api.capy.ai/api/v1/usage/balance", key: request.key)
        let rows = try required(root.objects("included"))
        if root.bool("unlimited") != true && root["remainingDollars"] == nil { throw unreadable }
        var meters: [Meter] = []
        // Credits that never reset are only a balance, so there is no window for them.
        if let granted = root.number("grantedDollars"), granted > 0, let used = root.number("usedDollars"), let reset = root.date("resetsAt") {
            meters.append(Meter(window: .monthly, percent: used / granted * 100, resetsAt: reset, scope: "Credits"))
        }
        meters += try rows.compactMap(meter)
        if let left = root.number("remainingDollars") {
            meters.append(Meter(window: .balance, amount: Amount(value: left, currency: root.text("currency") ?? "USD")))
        }
        if meters.isEmpty { throw noAccess }
        return UsageReport(meters: meters)
    }

    /// Capy says new kinds can appear. They are left out rather than mislabelled.
    private static func meter(_ row: JSONValue) throws -> Meter? {
        guard let scope = row.text("feature").flatMap({ included[$0] }) else { return nil }
        let granted = try required(row.number("granted"))
        if granted <= 0 { return nil }
        return Meter(
            window: .monthly, percent: try required(row.number("used")) / granted * 100, resetsAt: row.date("resetsAt"), scope: scope
        )
    }
}
