import Foundation
import Testing
@testable import AIGlances

private let url = "http://192.168.1.20:8377"
private let lengths: [UsageWindow: TimeInterval] = [.fiveHour: 5 * 3600, .daily: 86_400, .weekly: 7 * 86_400, .monthly: 30 * 86_400]

struct DemoTests {
    private struct Key: Hashable { var id: ProviderId; var index: Int }

    private let store = try! temporaryStore()
    private let credentials = MemoryCredentials()
    private let time = Box(date("2026-12-23T12:00:00Z"))
    private let requested = Box<[String]>([])
    private var state: AppState { get throws { try store.read() } }

    private func repository() -> UsageRepository {
        UsageRepository(
            store: store, credentials: credentials,
            http: StubHttp { [requested] url, _, _ in
                requested.change { $0.append(url) }
                return HttpResult(200, #"""
                {"version":1,"generatedAt":"2026-12-23T12:00:00Z","providers":[
                {"id":"claude","readAt":"2026-12-23T12:00:00Z","limits":[{"window":"5h","usedPercent":11}],"error":null},
                {"id":"zai","readAt":null,"limits":[],"error":{"code":"unavailable","message":"Real problem."}}]}
                """#)
            },
            now: { [time] in time.value },
            adapter: { _ in { _, _ in UsageReport(meters: [Meter(window: .weekly, percent: 99)]) } }
        )
    }

    private func demo(at time: Date) -> AppState {
        var state = AppState()
        state.startDemo(at: time)
        return state
    }

    private func meters(_ state: AppState) -> [Key: Meter] {
        var found: [Key: Meter] = [:]
        for (id, record) in state.usage { for (index, meter) in (record.report?.meters ?? []).enumerated() { found[Key(id: id, index: index)] = meter } }
        return found
    }

    @Test func onlyTheWordDemoStartsIt() {
        for typed in ["demo", "Demo", "DEMO", "  demo ", "demo\n"] { #expect(serverUrl(typed) == DemoServer.address) }
        // A server with that name needs more than its name.
        for (typed, url) in [
            "http://demo:8377": "http://demo:8377", "http://demo": "http://demo", "demo:8377": "http://demo:8377", "demo/": "http://demo:8377",
            "demo.local": "http://demo.local:8377", "demo.example.com": "https://demo.example.com", "demos": "http://demos:8377",
        ] { #expect(serverUrl(typed) == url) }
    }

    @Test func itStartsRefreshesAndEndsWithoutARequestOrAToken() async throws {
        let repository = repository()
        // Not even the Keychain is needed.
        credentials.isLocked.value = true
        #expect(try await repository.connectServer(DemoServer.address, token: "") == nil)
        #expect(try state.connected.count == 12)
        #expect(try state.server.map { Set($0.missing.keys) } == [.meta])
        let before = try state
        #expect(before.connected.allSatisfy(before.isDemo))

        time.value += 1800
        try await repository.refresh([.claude])
        let after = try state
        #expect(after.server?.error == nil)
        // One refresh moves on all providers together, so all widgets agree.
        #expect(Set(after.usage.values.map(\.attemptedAt)) == [time.value])
        #expect(meters(before) != meters(after))
        for kind in WidgetKind.allCases {
            let config = WidgetConfig(kind: kind, providers: [.claude])
            let content = widgetContent(after, config, lowPower: false, now: time.value)
            #expect(content == widgetContent(after, WidgetConfig(kind: .bar, providers: [.claude]), lowPower: false, now: time.value))
            #expect(content.map(\.isDemo) == [true])
            #expect(RefreshPolicy.due(after, config, lowPower: false, now: time.value + 60) == [])
        }

        try await repository.disconnectServer()
        #expect(try state == AppState())
        #expect(requested.value.isEmpty)
        #expect(credentials.keys.value.isEmpty)
    }

    @Test func everyColorAndKindOfLimitIsThereFromTheStart() {
        for _ in 0..<200 {
            let state = demo(at: time.value)
            #expect(Set(meters(state).values.map(\.window)) == Set(UsageWindow.allCases))
            let fullest = state.usage.values.compactMap { $0.report?.meters.compactMap(\.percent).max() }
            for level in [0.0..<50, 50..<75, 75..<90, 90..<100] { #expect(fullest.contains(where: level.contains), "\(level)") }
            #expect(state.usage.values.count { $0.error != nil } == 1)
        }
        #expect(meters(demo(at: time.value)) != meters(demo(at: time.value)))
    }

    /// Every run is another demo; several at the same time are faster.
    @Test(arguments: 0..<10) func figuresAndResetTimesFitTogether(run: Int) {
        // Collected, because thousands of single expectations are slow.
        var wrong: [String] = []
        func check(_ isRight: Bool, _ text: @autoclosure () -> String) { if !isRight { wrong.append(text()) } }
        var now = time.value
        var state = demo(at: now)
        for round in 0..<400 {
            let before = meters(state).filter { $0.key.id != .zai }
            // Taps in a row, the usual interval, and a phone that was off for weeks. Once the clock was set back.
            now += round == 300 ? -40 * 86_400 : round % 50 == 0 ? 20 * 86_400 : round % 3 == 0 ? 1 : 1800
            state.refreshDemo(at: now)
            let after = meters(state).filter { $0.key.id != .zai }
            check(before.keys == after.keys && before != after, "round \(round) changed nothing")
            for (key, meter) in after {
                if let amount = meter.amount { check(amount.value >= 0, "\(key) \(amount)") }
                guard let percent = meter.percent else { continue }
                guard let old = before[key]?.percent, let reset = meter.resetsAt, let length = lengths[meter.window] else {
                    check(false, "\(key) is incomplete")
                    continue
                }
                let left = reset.timeIntervalSince(now)
                check((0...100).contains(percent) && left > 0 && left <= length, "\(key): \(percent)%, \(left) s left")
                if reset == before[key]?.resetsAt { check(percent >= old, "\(key) fell from \(old) to \(percent)") }
                else { check(percent <= 100 * (1 - left / length) + 1, "\(key) is at \(percent)% right after its reset") }
            }
            check(after[Key(id: .capy, index: 3)]?.amount?.value == 100 - (after[Key(id: .capy, index: 0)]?.percent ?? 0), "Capy's balance")
            check(after[Key(id: .antigravity, index: 0)]?.resetsAt == after[Key(id: .antigravity, index: 2)]?.resetsAt, "Antigravity's resets")
        }
        #expect(wrong.isEmpty, "\(wrong.prefix(5))")
    }

    @Test func theRealServerComesBackAsItWas() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        let real = try state
        requested.value = []
        time.value += 60
        _ = try await repository.connectServer(DemoServer.address, token: "")
        // Nothing real is left in what the demo shows, not even behind the provider with a problem.
        #expect(try state.usage[.claude]?.report?.meters.count == 2)
        #expect(try state.usage[.zai]?.message?.hasPrefix("An example") == true)
        // Starting it once more keeps the server too.
        _ = try await repository.connectServer(DemoServer.address, token: "")
        try await repository.refreshAll()
        try await repository.refreshAll(force: true)
        #expect(credentials.keys.value == ["server \(url)": "token"])
        #expect(requested.value.isEmpty)
        try await repository.disconnectServer()
        #expect(try state == real)
        try await repository.refresh([.claude])
        #expect(requested.value == ["\(url)/v1/usage"])
    }

    @Test func leavingTheDemoTwiceKeepsTheRestoredRealServerAndItsToken() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        let real = try state
        requested.value = []
        _ = try await repository.connectServer(DemoServer.address, token: "")
        try await repository.leaveDemo()
        try await repository.leaveDemo()
        #expect(try state == real)
        #expect(credentials.keys.value == ["server \(url)": "token"])
        try await repository.refresh([.claude])
        #expect(requested.value == ["\(url)/v1/usage"])
    }

    @Test func connectingAnotherServerEndsTheDemoAndForgetsTheOneBeforeIt() async throws {
        let repository = repository()
        _ = try await repository.connectServer(url, token: "token")
        _ = try await repository.connectServer(DemoServer.address, token: "")
        _ = try await repository.connectServer("http://10.0.0.9:8377", token: "other")
        #expect(credentials.keys.value == ["server http://10.0.0.9:8377": "other"])
        #expect(try state.paused == nil)
        #expect(try state.connected == [.claude, .zai])
        // Not the demo's last figures.
        #expect(try state.usage[.zai]?.report == nil)
    }

    @Test func aProviderWithItsOwnKeyStaysReal() async throws {
        let repository = repository()
        _ = try await repository.connect(.copilot, key: "key", monthlyAllowance: nil)
        _ = try await repository.connectServer(DemoServer.address, token: "")
        try await repository.refreshAll()
        #expect(try state.isDemo(.copilot) == false)
        #expect(try state.usage[.copilot]?.report?.meters.map(\.percent) == [99])
        let list = widgetContent(try state, WidgetConfig(kind: .list, providers: [.copilot, .claude]), lowPower: false, now: time.value)
        #expect(list.map(\.isDemo) == [false, true])
        // One that is added during the demo stays as well.
        _ = try await repository.connect(.deepSeek, key: "key", monthlyAllowance: nil)
        try await repository.disconnectServer()
        #expect(try state.connected == [.copilot, .deepSeek])
        #expect(try Set(state.usage.keys) == [.copilot, .deepSeek])
        #expect(credentials.keys.value == ["copilot": "key", "deepSeek": "key"])
    }

    @Test func aKeyAddedDuringTheDemoWinsOverTheServerThatComesBack() {
        let old = Account(connectedAt: time.value, fromServer: true)
        var state = AppState(accounts: [.zai: old], server: Server(url: url, connectedAt: time.value))
        state.startDemo(at: time.value)
        let own = Account(connectedAt: time.value + 1)
        state.accounts[.zai] = own
        state.removeServer()
        #expect(state.accounts == [.zai: own])
    }

    @Test func widgetsSaySoAndNeverForRealFigures() {
        let formats = Formats(now: time.value, locale: Locale(identifier: "en_US"))
        let meter = Meter(window: .weekly, percent: 61, scope: "Claude and GPT")
        var content = ProviderContent(provider: .antigravity, status: .ok, meters: [meter], isDemo: true)
        #expect(formats.labels(content, meter) == ["Demo · Claude and GPT · Weekly", "Demo · Weekly", "Demo"])
        #expect(formats.spoken(content, meter).hasPrefix("Antigravity, Demo, "))
        // Views use them as identities, so none may come twice.
        #expect(formats.labels(content, Meter(window: .weekly, percent: 61)) == ["Demo · Weekly", "Demo"])
        content.isDemo = false
        #expect(formats.labels(content, meter) == ["Claude and GPT · Weekly"])
        #expect(!formats.spoken(content, meter).contains("Demo"))
    }
}
