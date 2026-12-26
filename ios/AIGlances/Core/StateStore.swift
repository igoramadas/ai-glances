import Foundation

#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

/// Keys and tokens. `get` returns nil when there is none, and throws when the store can't be read right now, like before
/// the first unlock after a restart.
protocol CredentialStore: Sendable {
    func get(_ name: String) throws -> String?
    func set(_ name: String, _ key: String) throws
    func remove(_ name: String) throws
}

extension ProviderId {
    /// The name of a provider's key.
    var keyName: String { rawValue }
}

extension Server {
    /// The name of the server's token. It has the address in it, so the token can't be sent to another one.
    var keyName: String { "server \(url)" }
}

/// The app's state in one small JSON file, which the app and its widgets share. They are separate processes, so a change
/// holds a lock on a second file.
struct StateStore: Sendable {
    let folder: URL

    private var file: URL { folder.appending(path: "state.json") }

    var exists: Bool { FileManager.default.fileExists(atPath: file.path) }

    /// Starts empty when there is no file or when it is damaged. Throws when it can't be opened, so that a locked device
    /// never looks like a new one.
    func read() throws -> AppState {
        guard exists else { return AppState() }
        let data = try Data(contentsOf: file)
        return (try? JSONDecoder().decode(AppState.self, from: data)) ?? AppState()
    }

    @discardableResult
    func update(_ change: (inout AppState) -> Void) throws -> AppState {
        let lock = open(folder.appending(path: "state.lock").path, O_CREAT | O_RDWR | O_CLOEXEC, 0o600)
        guard lock >= 0 else { throw CocoaError(.fileWriteUnknown) }
        defer { close(lock) }
        // Held for one small read and write only: iOS ends an app that is suspended while it holds a lock.
        guard flock(lock, LOCK_EX) == 0 else { throw CocoaError(.fileLocking) }
        var state = try read()
        let before = state
        change(&state)
        if state != before || !exists { try JSONEncoder().encode(state).write(to: file, options: options) }
        return state
    }

    /// Readable while the device is locked, because widgets are refreshed then too.
    private var options: Data.WritingOptions {
        #if canImport(Darwin)
        [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
        #else
        .atomic
        #endif
    }
}

extension AppState {
    /// Takes over an answer from the server. Providers with their own key are left alone.
    mutating func take(_ readings: [ProviderId: ServerReading], at time: Date, fetchedAt: Date? = nil) {
        guard var server else { return }
        let own = accounts.filter { !$0.value.fromServer }
        let ours = readings.filter { own[$0.key] == nil }
        let present = ours.filter { !$0.value.isMissing }
        server.fetchedAt = fetchedAt ?? time
        server.error = nil
        server.missing = ours.filter(\.value.isMissing).mapValues { $0.message ?? "" }
        self.server = server

        var usage = self.usage.filter { own[$0.key] != nil }
        for (id, reading) in present {
            // A server that was restarted has no old figures, but this device may.
            let previous = reading.report == nil && accounts[id]?.fromServer == true ? self.usage[id] : nil
            usage[id] = UsageRecord(
                report: reading.report ?? previous?.report, fetchedAt: previous?.fetchedAt ?? reading.readAt, attemptedAt: time,
                error: reading.error, message: reading.message
            )
        }
        self.usage = usage
        accounts = own.merging(present.mapValues { _ in Account(connectedAt: server.connectedAt, fromServer: true) }) { $1 }
    }

    /// Keeps the last figures of all the server's providers and marks them with `error`.
    mutating func failServer(_ error: UsageError, at time: Date) {
        server?.error = error
        for id in accounts.filter(\.value.fromServer).keys {
            usage[id]?.attemptedAt = time
            usage[id]?.error = error
            usage[id]?.message = nil
        }
    }

    /// Disconnects the server. After the demo, the real one is back with the figures it had.
    mutating func removeServer() {
        removeServerAccounts()
        server = paused?.server
        if let paused {
            accounts.merge(paused.accounts) { own, _ in own }
            usage.merge(paused.usage) { own, _ in own }
        }
        paused = nil
    }

    mutating func removeServerAccounts() {
        accounts = accounts.filter { !$0.value.fromServer }
        usage = usage.filter { accounts[$0.key] != nil }
    }
}
