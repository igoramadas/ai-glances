import Foundation
import Testing
@testable import AIGlances

/// What only works inside the signed app: the Keychain, the App Group and App Transport Security.
struct DeviceTests {
    @Test func keychainKeepsReplacesAndRemovesAKey() throws {
        let keychain = Keychain()
        let name = "test \(UUID().uuidString)"
        defer { try? keychain.remove(name) }
        #expect(try keychain.get(name) == nil)
        try keychain.set(name, "first")
        try keychain.set(name, "second")
        #expect(try keychain.get(name) == "second")
        try keychain.remove(name)
        #expect(try keychain.get(name) == nil)
        try keychain.remove(name)
    }

    @Test func appGroupHasAFolder() {
        #expect(FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.id) != nil)
    }

    @Test(arguments: ["http://example.com", "http://8.8.8.8", "http://172.32.0.1", "http://[2001:db8::1]"])
    func iOSBlocksPlainHttpToPublicAddresses(_ address: String) async {
        // iOS refuses at once, but a busy simulator can be slow to say so.
        let code = await failure(address, timeout: 30)
        #expect(code == .appTransportSecurityRequiresSecureConnection)
    }

    @Test(arguments: [
        "http://127.0.0.1:9", "http://[::1]:9", "http://10.255.255.1", "http://172.31.255.1", "http://192.168.255.1", "http://100.64.0.1",
        "http://[fd00::1]", "http://nas:9", "http://nas.local:9", "http://nas.lan:9", "http://nas.home.arpa:9", "http://nas.internal:9",
    ])
    func iOSLetsPlainHttpThroughToPrivateAddresses(_ address: String) async {
        let code = await failure(address, timeout: 5)
        #expect(code != .appTransportSecurityRequiresSecureConnection)
    }

    /// Nothing has to answer: iOS decides about plain HTTP before it connects.
    private func failure(_ address: String, timeout: TimeInterval) async -> URLError.Code? {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = timeout
        configuration.timeoutIntervalForResource = timeout
        do {
            _ = try await URLSession(configuration: configuration).data(from: URL(string: address)!)
            return nil
        } catch {
            return (error as? URLError)?.code
        }
    }
}
