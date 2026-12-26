import Foundation

/// Official: https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key.
enum OpenRouter {
    private static let windows: [String: UsageWindow] = ["daily": .daily, "weekly": .weekly, "monthly": .monthly]

    static let fetch: UsageAdapter = { request, http in
        guard let data = try await http.getJson("https://openrouter.ai/api/v1/key", key: request.key).object("data")
        else { throw UsageFailure(error: .unreadable) }
        var budgets = (data.objects("budgets") ?? []).compactMap(budget)
        if budgets.isEmpty, let effective = data.object("effective_budget").flatMap(budget) { budgets = [effective] }
        let meters = windows.values.sorted().compactMap { window in
            budgets.filter { $0.meter.window == window }.min {
                $0.percent == $1.percent ? $0.remaining < $1.remaining : $0.percent > $1.percent
            }?.meter
        }
        if !meters.isEmpty { return UsageReport(meters: meters) }

        if let cap = data.number("limit"), let remaining = data.number("limit_remaining") {
            if data["limit_reset"] == .null {
                return UsageReport(meters: [Meter(window: .balance, amount: Amount(value: remaining, currency: "USD"))])
            }
            if let window = data.text("limit_reset").flatMap({ windows[$0] }),
               let meter = used(window, cap: cap, spend: cap - remaining) {
                return UsageReport(meters: [meter])
            }
        }
        guard let monthly = data.number("usage_monthly") else { throw UsageFailure(error: .unreadable) }
        return UsageReport(meters: [Meter(window: .monthly, amount: dollarsUsed(monthly))])
    }

    private static func budget(_ raw: JSONValue) -> (meter: Meter, percent: Double, remaining: Double)? {
        guard let window = raw.text("reset_interval").flatMap({ windows[$0] }),
              let cap = raw.number("limit_usd"), let spend = raw.number("spend_usd"),
              let meter = used(window, cap: cap, spend: spend, resetsAt: raw.date("resets_at")), let percent = meter.percent
        else { return nil }
        return (meter, percent, raw.number("remaining_usd") ?? (cap - spend))
    }

    private static func used(_ window: UsageWindow, cap: Double, spend: Double, resetsAt: Date? = nil) -> Meter? {
        guard cap > 0 else { return nil }
        let percent = spend / cap * 100
        guard percent.isFinite else { return nil }
        return Meter(window: window, percent: percent, amount: dollarsUsed(spend), resetsAt: resetsAt)
    }

    private static func dollarsUsed(_ value: Double) -> Amount { Amount(value: value, currency: "USD", isUsed: true) }
}
