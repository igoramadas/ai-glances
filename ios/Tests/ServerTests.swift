import Foundation
import Testing
@testable import AIGlances

private let url = "http://192.168.1.20:8377"

private func limit(_ window: String, _ percent: Double?) -> String {
    #"{"window":"\#(window)","usedPercent":\#(percent.map { "\($0)" } ?? "null"),"amount":null,"resetsAt":null,"scope":null,"toolsOnly":false}"#
}

private func provider(_ id: String, _ limits: String = "", error: String? = nil, readAt: String? = "2026-12-23T11:58:00Z") -> String {
    let error = error.map { #"{"code":"\#($0)","message":"About \#($0)."}"# } ?? "null"
    return #"{"id":"\#(id)","name":"\#(id)","readAt":\#(readAt.map { "\"\($0)\"" } ?? "null"),"limits":[\#(limits)],"error":\#(error)}"#
}

private func answer(_ providers: String..., version: Int = 1) -> String {
    #"{"version":\#(version),"generatedAt":"2026-12-23T12:00:00.000Z","providers":[\#(providers.joined(separator: ","))]}"#
}

/// The answer's shape is the one in companion/README.md.
struct CompanionServerTests {
    // This device's clock is an hour ahead of the server's.
    private let now = date("2026-12-23T13:00:00Z")

    private func read(_ body: String, status: Int = 200) async throws -> [ProviderId: ServerReading] {
        try await CompanionServer.fetch(url, token: "token", isRelay: false, now: now, http: StubHttp { asked, headers, _ in
            #expect(asked == "\(url)/v1/usage")
            #expect(headers["Authorization"] == "Bearer token")
            return HttpResult(status, body)
        })
    }

    @Test func limitsKeepWhatTheyCoverAndTheirAgeWhateverTheClocksSay() async throws {
        let readings = try await read(answer(
            provider("claude", #"{"window":"5h","usedPercent":42.5,"amount":null,"resetsAt":"2026-12-23T15:00:00Z","scope":null,"toolsOnly":false}"#),
            provider("antigravity", #"{"window":"weekly","usedPercent":61,"amount":null,"resetsAt":null,"scope":"Gemini","toolsOnly":false}"#),
            provider("deepseek", #"{"window":"balance","usedPercent":null,"amount":{"value":12.4,"unit":"USD","kind":"left"},"resetsAt":null}"#),
            provider("copilot", #"{"window":"monthly","usedPercent":null,"amount":{"value":120,"unit":"credits","kind":"used"},"resetsAt":null}"#)
        ))
        func reading(_ meter: Meter) -> ServerReading { ServerReading(report: UsageReport(meters: [meter]), readAt: now - 120) }
        #expect(readings == [
            .claude: reading(Meter(window: .fiveHour, percent: 42.5, resetsAt: date("2026-12-23T15:00:00Z"))),
            .antigravity: reading(Meter(window: .weekly, percent: 61, scope: "Gemini")),
            .deepSeek: reading(Meter(window: .balance, amount: Amount(value: 12.4, currency: "USD"))),
            .copilot: reading(Meter(window: .monthly, amount: Amount(value: 120, isUsed: true))),
        ])
    }

    @Test func eachProviderHasItsOwnErrorNextToItsLastFigures() async throws {
        let readings = try await read(answer(
            provider("claude", limit("5h", 42), error: "sign_in"), provider("zai", error: "rate_limited", readAt: nil),
            provider("meta", error: "not_configured", readAt: nil), provider("chatgpt", error: "some_new_code", readAt: nil)
        ))
        #expect(readings[.claude] == ServerReading(
            report: UsageReport(meters: [Meter(window: .fiveHour, percent: 42)]), readAt: now - 120, error: .onServer, message: "About sign_in."
        ))
        #expect(readings[.zai] == ServerReading(error: .rateLimited, message: "About rate_limited."))
        #expect(readings[.meta]?.isMissing == true)
        #expect(readings[.chatgpt]?.error == .unavailable)
    }

    @Test func whatThisVersionDoesNotKnowIsLeftOutNeverShownAsZero() async throws {
        let readings = try await read(answer(
            provider("claude", limit("yearly", 1) + "," + limit("5h", nil)), provider("newcomer", limit("5h", 1))
        ))
        #expect(readings == [.claude: ServerReading(readAt: now - 120, error: .unreadable)])
    }

    @Test func anAnswerFromSomethingElseIsAnError() async {
        #expect(await failure { _ = try await read(answer(version: 2)) } == .unreadable)
        #expect(await failure { _ = try await read("<html>") } == .unreadable)
        #expect(await failure { _ = try await read("{}") } == .unreadable)
        #expect(await failure { _ = try await read("{}", status: 401) } == .signIn)
        #expect(await failure { _ = try await read("{}", status: 404) } == .noAccess)
    }
}

struct ServerAddressTests {
    @Test(arguments: [
        "192.168.1.20": url, " 192.168.1.20:8377/ ": url, "100.101.1.2:9000": "http://100.101.1.2:9000", "nas": "http://nas:8377",
        "studio.local:80": "http://studio.local:80", "[fd00::5]": "http://[fd00::5]:8377",
        "pc.tailnet.ts.net": "https://pc.tailnet.ts.net", "example.com/usage": "https://example.com/usage", "8.8.8.8": "https://8.8.8.8",
        "http://example.com": "http://example.com", "HTTPS://example.com:444/a/": "https://example.com:444/a",
    ])
    func typedAddressesAreCompleted(typed: String, expected: String) {
        #expect(serverUrl(typed) == expected)
    }

    @Test(arguments: [
        "", "  ", "my server", "ftp://nas", "http://", "http://me:pw@nas", "http://nas?token=1", "http://nas#1", "aiglances://server",
        "192.168.1.20:0", "192.168.1.20:83777", "http://192.168.1.20:65536", "http://nas:99999999999999999999",
    ])
    func whatCannotBeAnAddressIsRefused(typed: String) {
        #expect(serverUrl(typed) == nil)
    }

    @Test func theSetupLinkIsReadAsTheServerWritesIt() {
        let link = SetupLink("aiglances://server?url=http%3A%2F%2F192.168.1.20%3A8377&token=abc_DEF-123")
        #expect(link?.url == url)
        #expect(link?.token == "abc_DEF-123")
        #expect(link?.isRelay == false)
        for text in [
            "aiglances://server", "aiglances://server?url=a", "aiglances://provider/zai?url=a&token=b", "https://server?url=a&token=b", "%",
            "aiglances://server?url=%zz&token=a", "",
        ] { #expect(SetupLink(text) == nil, "\(text)") }
    }

    @Test func plainHttpStaysInPrivateNetworks() async {
        for address in [
            "127.0.0.1", "10.0.2.2", "172.31.0.1", "192.168.1.20", "169.254.1.1", "100.64.0.1", "100.127.255.1", "::1", "fd7a::1", "fe80::1",
            "[fd00::5]", "::ffff:10.0.0.1",
        ] { #expect(PrivateNetwork.parse(address).map(PrivateNetwork.contains) == true, "\(address)") }
        for address in [
            "8.8.8.8", "172.32.0.1", "100.63.0.1", "100.128.0.1", "192.169.0.1", "2001:db8::1", "0.0.0.0", "::", "::ffff:8.8.8.8",
        ] { #expect(PrivateNetwork.parse(address).map(PrivateNetwork.contains) == false, "\(address)") }
        await #expect(throws: HttpError.insecure) { try await URLSessionHttp().request("http://8.8.8.8/v1/usage", headers: [:], body: nil) }
        #expect(await PrivateNetwork.resolve("localhost").allSatisfy(PrivateNetwork.contains))
    }

    @Test func theLocalNetworkHintIsOnlyForLocalServers() {
        #expect(UsageError.unavailable.serverProblem(url).contains("Local Network"))
        #expect(!UsageError.unavailable.serverProblem("https://usage.example.com").contains("Local Network"))
    }
}

struct RepositoryTests {
    private let store = try! temporaryStore()
    private let credentials = MemoryCredentials()
    private let time = Box(date("2026-12-23T12:00:00Z"))
    private let requested = Box<[String]>([])
    private let status = Box(200)
    private let body = Box(answer(
        provider("claude", limit("5h", 42)), provider("zai", limit("weekly", 10)), provider("meta", error: "not_configured")
    ))
    private let gate = Box<(@Sendable () async -> Void)?>(nil)
    /// Providers with their own key.
    private let own = Box<@Sendable (UsageRequest) async throws -> UsageReport> { _ in
        UsageReport(meters: [Meter(window: .weekly, percent: 99)])
    }

    private var state: AppState { get throws { try store.read() } }

    private func repository() -> UsageRepository {
        UsageRepository(
            store: store, credentials: credentials,
            http: StubHttp { [requested, gate, status, body] url, _, _ in
                requested.change { $0.append(url) }
                await gate.value?()
                return HttpResult(status.value, body.value)
            },
            now: { [time] in time.value },
            adapter: { [own] _ in { request, _ in try await own.value(request) } }
        )
    }

    private func percent(_ id: ProviderId) throws -> Double? { try state.usage[id]?.report?.meters.first?.percent }

    @Test func connectingBringsAllOfTheServersProviders() async throws {
        let repository = repository()
        #expect(try await repository.connectServer(url, token: "token") == nil)
        #expect(try state.connected == [.claude, .zai])
        #expect(try state.accounts.values.allSatisfy(\.fromServer))
        #expect(try state.server?.missing == [.meta: "About not_configured."])
        #expect(credentials.keys.value == ["server \(url)": "token"])

        // Connecting again with another token keeps the new one.
        #expect(try await repository.connectServer(url, token: "newer") == nil)
        #expect(credentials.keys.value == ["server \(url)": "newer"])

        try await repository.disconnectServer()
        #expect(try state == AppState())
        #expect(credentials.keys.value.isEmpty)
    }

    @Test func aServerThatDoesNotAnswerIsNotSaved() async throws {
        status.value = 401
        #expect(try await repository().connectServer(url, token: "wrong") == .signIn)
        #expect(try state == AppState())
        #expect(credentials.keys.value.isEmpty)
    }

    @Test func oneRequestServesEveryProviderAndWidget() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        requested.value = []
        gate.value = { try? await Task.sleep(for: .milliseconds(100)) }
        async let first: Void = repository.refresh([.claude, .zai])
        async let second: Void = repository.refresh([.zai])
        _ = try await (first, second)
        #expect(requested.value == ["\(url)/v1/usage"])

        // Both were read, so another widget that is reloaded right after has nothing left to do.
        let widget = WidgetConfig(kind: .bar, providers: [.zai], intervalMinutes: 15)
        #expect(RefreshPolicy.due(try state, widget, lowPower: false, now: time.value + 60) == [])
        try await repository.refresh([.zai])
        #expect(requested.value.count == 2)
    }

    @Test func anUnreachableServerKeepsTheLastFigures() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        let before = try state
        time.value += 1800
        status.value = 503
        try await repository.refresh([.claude])
        #expect(try state.server?.error == .unavailable)
        for id in before.connected {
            var expected = before.usage[id]
            expected?.attemptedAt = time.value
            expected?.error = .unavailable
            #expect(try state.usage[id] == expected)
        }
        status.value = 200
        try await repository.refresh([.claude])
        #expect(try state.server?.error == nil)
        #expect(try state.usage[.zai]?.error == nil)
    }

    @Test func aForcedRefreshAsksTheServerForFreshFigures() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        requested.value = []
        try await repository.refresh([.claude, .zai], force: true)
        #expect(requested.value == ["\(url)/v1/usage?refresh=1"])
    }

    @Test func refreshingEverythingByHandAsksForFreshFigures() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        _ = try await repository.connect(.copilot, key: "key", monthlyAllowance: nil)
        let asked = Box(0)
        own.value = { _ in
            asked.change { $0 += 1 }
            throw UsageFailure(error: .rateLimited, retryAfter: 600)
        }
        requested.value = []
        try await repository.refreshAll()
        try await repository.refreshAll(force: true)
        #expect(requested.value == ["\(url)/v1/usage", "\(url)/v1/usage?refresh=1"])
        // The pause a provider with its own key asked for is kept.
        #expect(asked.value == 1)
    }

    @Test func aRefreshByHandFollowsAnActiveCachedOneOnce() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        requested.value = []
        gate.value = { try? await Task.sleep(for: .milliseconds(200)) }
        async let cached: Void = repository.refreshAll()
        while requested.value.isEmpty { try await Task.sleep(for: .milliseconds(1)) }
        async let first: Void = repository.refreshAll(force: true)
        async let second: Void = repository.refreshAll(force: true)
        _ = try await (cached, first, second)
        #expect(requested.value == ["\(url)/v1/usage", "\(url)/v1/usage?refresh=1"])
    }

    @Test func aRejectedTokenStopsThePollingAProblemOnTheServerDoesNot() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        let widget = WidgetConfig(kind: .bar, providers: [.claude], intervalMinutes: 15)
        body.value = answer(provider("claude", error: "sign_in", readAt: nil))
        try await repository.refresh([.claude])
        #expect(try state.usage[.claude]?.error == .onServer)
        #expect(try state.usage[.claude]?.message == "About sign_in.")
        // The restarted server has no figures, but this device still does.
        #expect(try percent(.claude) == 42)
        #expect(RefreshPolicy.nextReload(try state, widget, lowPower: true, now: time.value) == time.value + 1800)
        status.value = 401
        try await repository.refresh([.claude])
        #expect(RefreshPolicy.nextReload(try state, widget, lowPower: true, now: time.value) == nil)
    }

    @Test func providersComeAndGoWithTheServer() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        body.value = answer(provider("claude", error: "not_configured", readAt: nil), provider("meta", limit("weekly", 5)))
        try await repository.refreshAll()
        #expect(try state.connected == [.meta])
        #expect(try Set(state.usage.keys) == [.meta])
        #expect(try Set(state.server!.missing.keys) == [.claude])
    }

    @Test func aKeyOnThisDeviceWinsUntilItIsRemoved() async throws {
        let repository = repository()
        #expect(try await repository.connect(.zai, key: "key", monthlyAllowance: nil) == nil)
        _ = try await repository.connectServer(url, token: "token")
        #expect(try state.accounts[.zai]?.fromServer == false)
        try await repository.refresh([.claude])
        #expect(try percent(.zai) == 99)
        try await repository.disconnect(.zai)
        #expect(try percent(.zai) == 10)
        #expect(try state.accounts[.zai]?.fromServer == true)
        #expect(credentials.keys.value["zai"] == nil)
    }

    @Test func anAnswerFromAServerThatWasDisconnectedIsDropped() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        gate.value = { try? await repository.disconnectServer() }
        try await repository.refresh([.claude])
        #expect(try state == AppState())
    }

    @Test func aTokenIsNeverSentToAnotherAddress() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        requested.value = []
        try store.update { $0.server?.url = "http://10.0.0.9:8377" }
        try await repository.refresh([.claude])
        #expect(requested.value.isEmpty)
        #expect(try state.server?.error == .signIn)
    }

    @Test func aLockedKeychainIsNotARejectedKey() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        _ = try await repository.connect(.zai, key: "key", monthlyAllowance: nil)
        let before = try state
        credentials.isLocked.value = true
        await #expect(throws: MemoryCredentials.Locked.self) { try await repository.refresh([.claude]) }
        await #expect(throws: MemoryCredentials.Locked.self) { try await repository.refresh([.zai]) }
        #expect(try state == before)
        credentials.isLocked.value = false
        try await repository.refresh([.claude, .zai])
        #expect(try state.server?.error == nil)
    }

    @Test func aFailedRefreshKeepsTheLastGoodReadingAndItsTime() async throws {
        let repository = repository()
        _ = try await repository.connect(.zai, key: "key", monthlyAllowance: nil)
        let good = try #require(try state.usage[.zai])
        time.value += 900
        own.value = { _ in throw UsageFailure(error: .unavailable) }
        try await repository.refresh([.zai])
        var expected = good
        expected.attemptedAt = time.value
        expected.error = .unavailable
        #expect(try state.usage[.zai] == expected)
    }

    @Test func aNewAllowanceCountsRightAwayAndDuringARefresh() async throws {
        let repository = repository()
        own.value = { request in
            var report = UsageReport(meters: [Meter(window: .monthly, amount: Amount(value: 750, isUsed: true))])
            report.measure(against: request.monthlyAllowance)
            return report
        }
        _ = try await repository.connect(.copilot, key: "key", monthlyAllowance: 1500)
        #expect(try percent(.copilot) == 50)
        // Without a connection too.
        let answer = own.value
        own.value = { _ in throw UsageFailure(error: .offline) }
        try await repository.setAllowance(.copilot, 3000)
        #expect(try percent(.copilot) == 25)
        own.value = { request in
            try await repository.setAllowance(.copilot, nil)
            return try await answer(request)
        }
        try await repository.refresh([.copilot])
        #expect(try state.usage[.copilot]?.report?.meters.first?.percent == nil)
        #expect(try state.usage[.copilot]?.error == nil)
    }

    @Test func aPauseTheProviderAskedForIsKept() async throws {
        let repository = repository()
        _ = try await repository.connect(.zai, key: "key", monthlyAllowance: nil)
        let calls = Box(0)
        own.value = { _ in
            calls.change { $0 += 1 }
            throw UsageFailure(error: .rateLimited, retryAfter: 600)
        }
        try await repository.refresh([.zai])
        time.value += 540
        try await repository.refresh([.zai])
        #expect(calls.value == 1)
        let widget = WidgetConfig(kind: .bar, providers: [.zai], intervalMinutes: 15)
        #expect(RefreshPolicy.nextReload(try state, widget, lowPower: false, now: time.value) == time.value + 360)
        time.value += 60
        try await repository.refresh([.zai])
        #expect(calls.value == 2)
    }

    @Test func onlyAKeyThatWorksIsSavedAndItsAccountIsLookedUpOnce() async throws {
        let repository = repository()
        let seen = Box<[String?]>([])
        own.value = { request in
            guard request.key != "bad" else { throw UsageFailure(error: .signIn) }
            seen.change { $0.append(request.identity) }
            return UsageReport(meters: [Meter(window: .weekly, percent: 1)], identity: "monalisa")
        }
        #expect(try await repository.connect(.copilot, key: "bad", monthlyAllowance: nil) == .signIn)
        #expect(credentials.keys.value.isEmpty)
        #expect(try await repository.connect(.copilot, key: "good", monthlyAllowance: 7000) == nil)
        try await repository.setAllowance(.copilot, 1500)
        #expect(try state.accounts[.copilot]?.monthlyAllowance == 1500)
        try await repository.refresh([.copilot])
        #expect(try await repository.connect(.copilot, key: "other", monthlyAllowance: nil) == nil)
        #expect(seen.value == [nil, "monalisa", nil])
    }

    @Test func theDemoShowsEveryKindOfAnswer() async throws {
        let demo = UsageRepository(store: store, credentials: DemoCredentials(), http: DemoHttp())
        #expect(try await demo.connectServer(DemoHttp.server, token: DemoHttp.key) == nil)
        #expect(try await demo.connect(.copilot, key: DemoHttp.key, monthlyAllowance: DemoHttp.allowance) == nil)
        #expect(try state.connected == [.claude, .chatgpt, .antigravity, .copilot, .openCodeGo, .commandCode, .deepSeek, .zai, .devin, .capy, .grok, .openrouter])
        #expect(try percent(.copilot) == 96)
        #expect(try state.usage[.zai]?.error == .onServer)
        #expect(try state.usage[.grok]?.report?.meters.last?.amount == Amount(value: 12, currency: "USD", isUsed: true))
        #expect(try state.usage[.openrouter]?.report?.meters.map(\.window) == [.daily, .weekly, .monthly])
        #expect(try state.usage[.capy]?.report?.meters.last?.amount == Amount(value: 64, currency: "USD"))
        #expect(try Set(state.server!.missing.keys) == [.meta])
    }
}

struct StateStoreTests {
    @Test func everythingSurvivesTheFile() throws {
        let reset = Date(timeIntervalSince1970: 1_787_860_800.123)
        let meter = Meter(window: .monthly, percent: 12.5, amount: Amount(value: 3, currency: "USD", isUsed: true), resetsAt: reset, toolsOnly: true, scope: "Credits")
        let state = AppState(
            accounts: [.zai: Account(connectedAt: reset, monthlyAllowance: 5)],
            usage: [.zai: UsageRecord(report: UsageReport(meters: [meter], identity: "x"), fetchedAt: reset, attemptedAt: reset, error: .onServer, retryAt: reset, message: "m")],
            server: Server(url: url, connectedAt: reset, fetchedAt: reset, error: .insecure, missing: [.meta: "Why"]),
            paused: PausedServer(server: Server(url: url, connectedAt: reset), accounts: [.zai: Account(connectedAt: reset)], usage: [:])
        )
        #expect(try temporaryStore(state).read() == state)
    }

    @Test func aDamagedFileStartsOverAndAnUnreadableOneDoesNot() throws {
        let store = try temporaryStore()
        let file = store.folder.appending(path: "state.json")
        #expect(!store.exists)
        try Data("{".utf8).write(to: file)
        #expect(try store.read() == AppState())
        try FileManager.default.removeItem(at: file)
        try FileManager.default.createDirectory(at: file, withIntermediateDirectories: false)
        #expect(throws: (any Error).self) { try store.read() }
        #expect(throws: (any Error).self) { try store.update { $0.server = nil } }
    }

    @Test func changesFromSeveralPlacesAreAllKept() async throws {
        let store = try temporaryStore(AppState(server: Server(url: url, connectedAt: .now)))
        await withTaskGroup(of: Void.self) { group in
            for index in 0..<50 {
                group.addTask { _ = try? store.update { $0.server!.missing[.zai] = "\((Int($0.server!.missing[.zai] ?? "0") ?? 0) + (index >= 0 ? 1 : 0))" } }
            }
        }
        #expect(try store.read().server?.missing[.zai] == "50")
    }
}

/// Asks a real server, with the system's HTTP: AIGLANCES_TEST_URL and AIGLANCES_TEST_TOKEN of one that runs with `--demo`.
struct LiveServerTests {
    private static let environment = ProcessInfo.processInfo.environment

    @Test(.enabled(if: environment["AIGLANCES_TEST_URL"] != nil))
    func theDemoServerIsRead() async throws {
        let store = try temporaryStore()
        let repository = UsageRepository(store: store, credentials: MemoryCredentials(), http: URLSessionHttp())
        let url = try #require(serverUrl(Self.environment["AIGLANCES_TEST_URL"] ?? ""))
        #expect(try await repository.connectServer(url, token: "wrong") == .signIn)
        #expect(try await repository.connectServer(url + "/elsewhere", token: "wrong") == .noAccess)
        #expect(try await repository.connectServer(url, token: Self.environment["AIGLANCES_TEST_TOKEN"] ?? "") == nil)
        #expect(try store.read().usage[.claude]?.report?.meters.map(\.percent) == [42, 68])
    }
}
