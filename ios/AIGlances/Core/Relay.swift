#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif
import Foundation

/// The server's answer by way of the relay, which only has it encrypted. The token it gets and the key it doesn't are
/// both derived from the relay code, like in companion/src/relay.ts.
enum Relay {
    static let url = "https://relay.aiglances.ramadas.net"
    private static let prefix = "relay_"
    /// A computer that is running uploads at least every 15 minutes.
    private static let maxAge: Double = 60 * 60

    /// Whether `token` is meant as a relay code, not as a server's token.
    static func isCode(_ token: String) -> Bool { token.hasPrefix(prefix) }

    /// Whether `token` is a whole relay code.
    static func isValid(_ token: String) -> Bool { secret(token) != nil }

    /// The server's JSON and how many seconds ago it was uploaded.
    static func fetch(_ url: String, code: String, http: any Http) async throws -> (JSONValue, Double) {
        guard let secret = secret(code) else { throw UsageFailure(error: .signIn) }
        let answer: JSONValue
        do {
            answer = try await http.getJson("\(url)/v1/usage", key: base64url(derive(secret, "token")))
        } catch let failure as UsageFailure where failure.error == .noAccess {
            // Nothing was uploaded under this code, or not for a day.
            throw UsageFailure(error: .unavailable)
        }
        guard answer.number("version") == 1, let age = answer.number("age") else { throw UsageFailure(error: .unreadable) }
        if age > maxAge { throw UsageFailure(error: .unavailable) }
        guard
            let sealed = answer.text("data").flatMap(data),
            let box = try? AES.GCM.SealedBox(combined: sealed),
            let opened = try? AES.GCM.open(box, using: derive(secret, "key"), authenticating: Data("ai-glances-relay-v1".utf8)),
            let root = try? JSONDecoder().decode(JSONValue.self, from: opened)
        else { throw UsageFailure(error: .unreadable) }
        return (root, max(0, age))
    }

    private static func secret(_ code: String) -> SymmetricKey? {
        guard isCode(code), code.count == prefix.count + 43, let bytes = data(String(code.dropFirst(prefix.count))), bytes.count == 32
        else { return nil }
        return SymmetricKey(data: bytes)
    }

    private static func derive(_ secret: SymmetricKey, _ use: String) -> SymmetricKey {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: secret, info: Data("ai-glances relay \(use)".utf8), outputByteCount: 32)
    }

    private static func base64url(_ key: SymmetricKey) -> String {
        key.withUnsafeBytes { Data($0) }.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    private static func data(_ base64url: String) -> Data? {
        let text = base64url.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return Data(base64Encoded: text + String(repeating: "=", count: (4 - text.count % 4) % 4))
    }
}
