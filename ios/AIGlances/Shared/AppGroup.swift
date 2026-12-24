import Foundation
import Security

/// What the app and its widgets share: one folder, one part of the Keychain, and one way to refresh.
enum AppGroup {
    /// Also in project.yml, for both targets.
    static let id = "group.net.ramadas.aiglances"

    static let store: StateStore = {
        guard let folder = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: id) else {
            fatalError("The App Group \(id) is missing from the entitlements")
        }
        return StateStore(folder: folder)
    }()

    static var repository: UsageRepository {
        #if DEBUG
        if DemoMode.isOn { return DemoMode.repository }
        #endif
        return live
    }

    private static let live = UsageRepository(store: store, credentials: Keychain(), http: URLSessionHttp())
}

/// Provider keys and the server's token. Only this app and its widgets can read them. They stay on this device, and can be
/// read while it is locked, because widgets are refreshed then too, but not before the first unlock after a restart.
struct Keychain: CredentialStore {
    struct Failure: Error { var status: OSStatus }

    private static let service = "net.ramadas.aiglances"

    func get(_ name: String) throws -> String? {
        var query = query(name)
        query[kSecReturnData] = true
        var found: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &found)
        if status == errSecItemNotFound { return nil }
        guard status == errSecSuccess, let data = found as? Data else { throw Failure(status: status) }
        return String(data: data, encoding: .utf8)
    }

    func set(_ name: String, _ key: String) throws {
        let value: [CFString: Any] = [
            kSecValueData: Data(key.utf8), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        var status = SecItemUpdate(query(name) as CFDictionary, value as CFDictionary)
        if status == errSecItemNotFound { status = SecItemAdd(query(name).merging(value) { $1 } as CFDictionary, nil) }
        guard status == errSecSuccess else { throw Failure(status: status) }
    }

    func remove(_ name: String) throws { try delete(query(name)) }

    /// iOS keeps an app's keys after the app is deleted. A new installation starts without them.
    func removeAll() throws { try delete(query(nil)) }

    private func delete(_ query: [CFString: Any]) throws {
        let status = SecItemDelete(query as CFDictionary)
        guard status == errSecSuccess || status == errSecItemNotFound else { throw Failure(status: status) }
    }

    private func query(_ name: String?) -> [CFString: Any] {
        var query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword, kSecAttrService: Self.service,
            // An App Group is also a Keychain group, so the two targets need no second one.
            kSecAttrAccessGroup: AppGroup.id,
        ]
        if let name { query[kSecAttrAccount] = name }
        return query
    }
}

#if DEBUG
/// Turned on by the app's launch arguments, see ios/README.md. A file tells the widgets, which are another process.
enum DemoMode {
    private struct Settings: Codable { var theme: String? }

    static let repository = UsageRepository(store: AppGroup.store, credentials: DemoCredentials(), http: DemoHttp())

    private static var file: URL { AppGroup.store.folder.appending(path: "demo.json") }

    static var isOn: Bool { FileManager.default.fileExists(atPath: file.path) }

    /// Shown by all widgets instead of their own theme, because a test can't easily change a widget's settings.
    static var theme: WidgetTheme? {
        guard let data = try? Data(contentsOf: file), let settings = try? JSONDecoder().decode(Settings.self, from: data) else { return nil }
        return settings.theme.flatMap(WidgetTheme.init(rawValue:))
    }

    /// `-AIGlancesDemo` alone fills the app; `-AIGlancesDemo empty` starts without any provider.
    static func start(_ arguments: [String]) async throws {
        guard let index = arguments.firstIndex(of: "-AIGlancesDemo") else {
            // Demo figures never stay behind for a real launch.
            if isOn {
                try FileManager.default.removeItem(at: file)
                try AppGroup.store.update { $0 = AppState() }
            }
            return
        }
        let theme = arguments.firstIndex(of: "-AIGlancesDemoTheme").flatMap { arguments.indices.contains($0 + 1) ? arguments[$0 + 1] : nil }
        try JSONEncoder().encode(Settings(theme: theme)).write(to: file)
        try AppGroup.store.update { $0 = AppState() }
        if arguments.indices.contains(index + 1), arguments[index + 1] == "empty" { return }
        _ = try await repository.connectServer(DemoHttp.server, token: DemoHttp.key)
        _ = try await repository.connect(.copilot, key: DemoHttp.key, monthlyAllowance: DemoHttp.allowance)
    }
}
#endif
