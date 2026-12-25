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
        return HttpResult(status: 404, body: Data("{}".utf8))
    }

    /// The same figures as the companion server's own demo.
    static func usage(_ now: Date) -> String {
        func limit(_ window: String, _ percent: Int, _ hours: Double, _ scope: String? = nil) -> String {
            let scope = scope.map { "\"\($0)\"" } ?? "null"
            return #"{"window":"\#(window)","usedPercent":\#(percent),"amount":null,"resetsAt":"\#((now + hours * 3600).ISO8601Format())","scope":\#(scope),"toolsOnly":false}"#
        }
        func balance(_ value: Double) -> String {
            #"{"window":"balance","usedPercent":null,"amount":{"value":\#(value),"unit":"USD","kind":"left"},"resetsAt":null}"#
        }
        func provider(_ id: String, _ limits: String...) -> String {
            #"{"id":"\#(id)","readAt":"\#(now.ISO8601Format())","limits":[\#(limits.joined(separator: ","))],"error":null}"#
        }
        func failed(_ id: String, _ code: String, _ message: String) -> String {
            #"{"id":"\#(id)","readAt":null,"limits":[],"error":{"code":"\#(code)","message":"\#(message)"}}"#
        }
        let providers = [
            provider("claude", limit("5h", 42, 2.2), limit("weekly", 68, 72)),
            provider("chatgpt", limit("5h", 87, 1.3), limit("weekly", 34, 120)),
            provider(
                "antigravity", limit("5h", 12, 3.4, "Gemini"), limit("weekly", 23, 96, "Gemini"),
                limit("5h", 35, 3.4, "Claude and GPT"), limit("weekly", 61, 96, "Claude and GPT")
            ),
            failed("meta", "not_configured", "The “muse” command isn't installed on the server."),
            provider("opencode-go", limit("5h", 18, 2.8), limit("weekly", 51, 60), limit("monthly", 44, 290)),
            failed("command-code", "not_configured", "There is no key for it on the server."),
            provider("deepseek", balance(12.4)),
            failed("zai", "sign_in", "The key was rejected. Set a new one on the server."),
            provider("devin", limit("daily", 73, 11), limit("weekly", 41, 59), balance(18.5)),
            provider(
                "capy", limit("monthly", 36, 250, "Credits"), limit("monthly", 58, 250, "Machine time"),
                limit("monthly", 12, 250, "Reviews"), balance(64)
            ),
            provider(
                "grok", limit("weekly", 57, 101),
                #"{"window":"monthly","usedPercent":24,"amount":{"value":12,"unit":"USD","kind":"used"},"resetsAt":null,"scope":"Pay as you go"}"#
            ),
        ]
        return #"{"version":1,"generatedAt":"\#(now.ISO8601Format())","providers":[\#(providers.joined(separator: ","))]}"#
    }
}

struct DemoCredentials: CredentialStore {
    func get(_ name: String) -> String? { DemoHttp.key }
    func set(_ name: String, _ key: String) {}
    func remove(_ name: String) {}
}
#endif
