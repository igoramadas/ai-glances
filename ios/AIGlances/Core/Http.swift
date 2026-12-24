import Foundation

struct HttpResult: Sendable {
    var status: Int
    var body: Data
    var retryAfter: TimeInterval?
}

enum HttpError: Error {
    /// This device has no connection.
    case offline
    /// Plain HTTP was refused, because the address is outside private networks.
    case insecure
    case noAnswer
}

protocol Http: Sendable {
    /// Gets `url`, or posts `body` to it. Throws an `HttpError` when there was no answer.
    func request(_ url: String, headers: [String: String], body: Data?) async throws -> HttpResult
}

/// JSON of a shape that can change without notice, so every part is optional.
enum JSONValue: Decodable, Equatable, Sendable {
    case object([String: JSONValue])
    case array([JSONValue])
    case string(String)
    case number(Double)
    case bool(Bool)
    case null

    init(from decoder: Decoder) throws {
        let value = try decoder.singleValueContainer()
        if value.decodeNil() { self = .null }
        else if let bool = try? value.decode(Bool.self) { self = .bool(bool) }
        else if let number = try? value.decode(Double.self) { self = .number(number) }
        else if let string = try? value.decode(String.self) { self = .string(string) }
        else if let array = try? value.decode([JSONValue].self) { self = .array(array) }
        else { self = .object(try value.decode([String: JSONValue].self)) }
    }

    subscript(name: String) -> JSONValue? {
        if case .object(let fields) = self { fields[name] } else { nil }
    }

    func object(_ name: String) -> JSONValue? {
        if case .object = self[name] { self[name] } else { nil }
    }

    /// The objects in a list. Anything else in it is left out.
    func objects(_ name: String) -> [JSONValue]? {
        guard case .array(let items) = self[name] else { return nil }
        return items.filter { if case .object = $0 { true } else { false } }
    }

    func text(_ name: String) -> String? {
        if case .string(let text) = self[name] { text } else { nil }
    }

    func bool(_ name: String) -> Bool? {
        if case .bool(let bool) = self[name] { bool } else { nil }
    }

    /// A finite number, also when the provider sends it as a string.
    func number(_ name: String) -> Double? {
        switch self[name] {
        case .number(let number): number.isFinite ? number : nil
        case .string(let text): Double(text).flatMap { $0.isFinite ? $0 : nil }
        default: nil
        }
    }

    /// An ISO 8601 text or an epoch in milliseconds. Zero means "no reset scheduled".
    func date(_ name: String) -> Date? {
        if let millis = number(name) { return millis > 0 ? Date(timeIntervalSince1970: millis / 1000) : nil }
        guard let text = text(name) else { return nil }
        return (try? Date(text, strategy: .iso8601)) ??
            (try? Date(text, strategy: Date.ISO8601FormatStyle(includingFractionalSeconds: true)))
    }
}

extension String {
    /// Whether this has only characters a key can have. Others can't be sent in a header.
    var isSendable: Bool { !isEmpty && utf8.allSatisfy { (0x21...0x7e).contains($0) } }
}

extension Http {
    /// Gets `url` with `key` as the bearer token, turning every failure into a `UsageFailure`.
    func getJson(_ url: String, key: String, headers: [String: String] = [:]) async throws -> JSONValue {
        guard key.isSendable else { throw UsageFailure(error: .signIn) }
        return try await json(url, headers.merging(["Authorization": "Bearer \(key)"]) { $1 }, nil)
    }

    /// Posts `body`, for a provider that reads the key from there. Failures are the same as in `getJson`.
    func postJson(_ url: String, body: Data) async throws -> JSONValue {
        try await json(url, ["Content-Type": "application/json"], body)
    }

    private func json(_ url: String, _ headers: [String: String], _ body: Data?) async throws -> JSONValue {
        let result: HttpResult
        do {
            result = try await request(
                url,
                headers: headers.merging(["Accept": "application/json", "User-Agent": "AIGlances/\(appVersion)"]) { $1 },
                body: body
            )
        } catch HttpError.insecure {
            throw UsageFailure(error: .insecure)
        } catch HttpError.offline {
            throw UsageFailure(error: .offline)
        } catch HttpError.noAnswer {
            throw UsageFailure(error: .unavailable)
        }
        switch result.status {
        case 200...299: break
        case 401: throw UsageFailure(error: .signIn)
        case 403, 404: throw UsageFailure(error: .noAccess)
        case 429: throw UsageFailure(error: .rateLimited, retryAfter: result.retryAfter)
        default: throw UsageFailure(error: .unavailable)
        }
        guard let root = try? JSONDecoder().decode(JSONValue.self, from: result.body), case .object = root else {
            throw UsageFailure(error: .unreadable)
        }
        return root
    }
}

let appVersion = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0"
