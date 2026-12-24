import Foundation
@testable import AIGlances

func date(_ iso: String) -> Date { try! Date(iso, strategy: .iso8601) }

final class Box<Value>: @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Value

    init(_ value: Value) { stored = value }

    var value: Value {
        get { lock.withLock { stored } }
        set { lock.withLock { stored = newValue } }
    }

    func change(_ block: (inout Value) -> Void) { lock.withLock { block(&stored) } }
}

struct StubHttp: Http {
    var answer: @Sendable (_ url: String, _ headers: [String: String], _ body: Data?) async throws -> HttpResult

    func request(_ url: String, headers: [String: String], body: Data?) async throws -> HttpResult {
        try await answer(url, headers, body)
    }
}

extension HttpResult {
    init(_ status: Int, _ text: String) { self.init(status: status, body: Data(text.utf8)) }
}

struct MemoryCredentials: CredentialStore {
    struct Locked: Error {}

    let keys = Box<[String: String]>([:])
    let isLocked = Box(false)

    func get(_ name: String) throws -> String? {
        if isLocked.value { throw Locked() }
        return keys.value[name]
    }

    func set(_ name: String, _ key: String) { keys.change { $0[name] = key } }
    func remove(_ name: String) { keys.change { $0[name] = nil } }
}

func temporaryStore(_ state: AppState? = nil) throws -> StateStore {
    let folder = FileManager.default.temporaryDirectory.appending(path: "aiglances-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let store = StateStore(folder: folder)
    if let state { try store.update { $0 = state } }
    return store
}

func failure(_ block: () async throws -> Void) async -> UsageError? {
    do {
        try await block()
        return nil
    } catch {
        return (error as? UsageFailure)?.error
    }
}
