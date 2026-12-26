#if DEBUG
import Foundation

/// Made-up figures for debug builds, to try the app without accounts. Only the network is replaced: storage, adapters,
/// refreshes and widgets are the real ones. Start the app with `-AIGlancesDemo`, see ios/README.md.
struct DemoHttp: Http {
    static let server = "http://192.168.1.20:8377"
    static let key = "demo-key"
    static let allowance = 7000

    func request(_ url: String, headers: [String: String], body: Data?) async throws -> HttpResult {
        guard headers["Authorization"] == "Bearer \(Self.key)" else { return HttpResult(status: 401, body: Data("{}".utf8)) }
        func answer(_ text: String) -> HttpResult { HttpResult(status: 200, body: Data(text.utf8)) }
        if url.hasSuffix("/v1/usage") { return answer(Self.usage(Date())) }
        if url.hasSuffix("api.github.com/user") { return answer(#"{"login":"monalisa"}"#) }
        if url.contains("ai_credit/usage") { return answer(#"{"usageItems":[{"unitType":"ai-credits","grossQuantity":6720}]}"#) }
        if url == "https://openrouter.ai/api/v1/key" {
            let now = Date()
            return answer("""
                {"data":{"budgets":[
                  {"scope":"workspace","limit_usd":5,"spend_usd":2,"remaining_usd":3,"reset_interval":"daily",
                   "resets_at":"\((now + 14 * 3600).ISO8601Format())"},
                  {"scope":"workspace","limit_usd":25,"spend_usd":13.5,"remaining_usd":11.5,"reset_interval":"weekly",
                   "resets_at":"\((now + 82 * 3600).ISO8601Format())"},
                  {"scope":"workspace","limit_usd":100,"spend_usd":63,"remaining_usd":37,"reset_interval":"monthly",
                   "resets_at":"\((now + 260 * 3600).ISO8601Format())"}]}}
                """)
        }
        return HttpResult(status: 404, body: Data("{}".utf8))
    }

    /// The figures of `DemoServer`, always the same, in the words of a real server.
    static func usage(_ now: Date) -> String {
        let names: [ProviderId: String] = [.openCodeGo: "opencode-go", .commandCode: "command-code"]
        let windows: [UsageWindow: String] = [.fiveHour: "5h", .daily: "daily", .weekly: "weekly", .monthly: "monthly", .balance: "balance"]
        func object(_ fields: [String: Any?]) -> [String: Any] { fields.compactMapValues { $0 } }
        let providers = DemoServer.readings([:], at: now, isFixed: true).map { id, reading in
            object([
                "id": names[id] ?? id.rawValue.lowercased(), "readAt": reading.readAt?.ISO8601Format(),
                "limits": (reading.report?.meters ?? []).map { meter in
                    object([
                        "window": windows[meter.window], "usedPercent": meter.percent, "resetsAt": meter.resetsAt?.ISO8601Format(),
                        "scope": meter.scope,
                        "amount": meter.amount.map { ["value": $0.value, "unit": $0.currency ?? "credits", "kind": $0.isUsed ? "used" : "left"] },
                    ])
                },
                "error": reading.message.map { ["code": reading.isMissing ? "not_configured" : "sign_in", "message": $0] },
            ])
        }
        let answer: [String: Any] = ["version": 1, "generatedAt": now.ISO8601Format(), "providers": providers]
        return String(decoding: try! JSONSerialization.data(withJSONObject: answer), as: UTF8.self)
    }
}

struct DemoCredentials: CredentialStore {
    func get(_ name: String) -> String? { DemoHttp.key }
    func set(_ name: String, _ key: String) {}
    func remove(_ name: String) {}
}
#endif
