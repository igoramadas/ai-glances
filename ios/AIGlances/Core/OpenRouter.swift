import Foundation

/// Official: https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key.
enum OpenRouter {
    private static let windows: [String: UsageWindow] = ["daily": .daily, "weekly": .weekly, "monthly": .monthly]

    static let fetch: UsageAdapter = { request, http in
        guard let data = try await http.getJson("https://openrouter.ai/api/v1/key", key: request.key).object("data")
        else { throw UsageFailure(error: .unreadable) }
        let rawBudgets = data.objects("budgets") ?? []
        let effective = data.object("effective_budget")
        var budgets = rawBudgets.compactMap(budget)
        if budgets.isEmpty, let fallback = effective.flatMap(budget) { budgets = [fallback] }
        let meters = windows.values.sorted().compactMap { window in
            budgets.filter { $0.meter.window == window }.min {
                $0.percent == $1.percent ? $0.remaining < $1.remaining : $0.percent > $1.percent
            }?.meter
        }
        if !meters.isEmpty { return UsageReport(meters: meters) }

        if let lifetime = (rawBudgets + [effective].compactMap { $0 }).compactMap(lifetimeRemaining).min() {
            return UsageReport(meters: [Meter(window: .balance, amount: Amount(value: lifetime, currency: "USD"))])
        }

        if let cap = data.number("limit"), cap >= 0,
           let remaining = cap == 0 ? 0 : data.number("limit_remaining") {
            if data["limit_reset"] == .null {
                return UsageReport(meters: [Meter(window: .balance, amount: Amount(value: remaining, currency: "USD"))])
            }
            if let reset = data.text("limit_reset"), let window = windows[reset],
               let meter = used(window, cap: cap, spend: cap == 0 ? zeroCapSpend(data, reset) : cap - remaining) {
                return UsageReport(meters: [meter])
            }
        }
        guard let monthly = data.number("usage_monthly") else { throw UsageFailure(error: .unreadable) }
        return UsageReport(meters: [Meter(window: .monthly, amount: dollarsUsed(monthly))])
    }

    /// Spend against a $0 key limit. The documented limit_remaining stops at 0, so it comes from the reset window's usage.
    private static func zeroCapSpend(_ data: JSONValue, _ reset: String) -> Double {
        let remaining = data.number("limit_remaining") ?? 0
        if remaining < 0 { return -remaining }
        let byok = data.bool("include_byok_in_limit") == true ? data.number("byok_usage_\(reset)") : nil
        return (data.number("usage_\(reset)") ?? 0) + (byok ?? 0)
    }

    private static func lifetimeRemaining(_ raw: JSONValue) -> Double? {
        guard raw["reset_interval"] == .null, let cap = raw.number("limit_usd"), cap >= 0 else { return nil }
        return cap == 0 ? 0 : raw.number("remaining_usd")
    }

    private static func budget(_ raw: JSONValue) -> (meter: Meter, percent: Double, remaining: Double)? {
        guard let window = raw.text("reset_interval").flatMap({ windows[$0] }),
              let cap = raw.number("limit_usd"), let spend = raw.number("spend_usd") ?? (cap == 0 ? 0 : nil),
              let meter = used(window, cap: cap, spend: spend, resetsAt: raw.date("resets_at")), let percent = meter.percent
        else { return nil }
        return (meter, percent, raw.number("remaining_usd") ?? (cap - spend))
    }

    private static func used(_ window: UsageWindow, cap: Double, spend: Double, resetsAt: Date? = nil) -> Meter? {
        guard cap >= 0 else { return nil }
        let percent = cap == 0 ? 100 : spend / cap * 100
        guard percent.isFinite else { return nil }
        return Meter(window: window, percent: percent, amount: dollarsUsed(spend), resetsAt: resetsAt)
    }

    private static func dollarsUsed(_ value: Double) -> Amount { Amount(value: value, currency: "USD", isUsed: true) }
}
