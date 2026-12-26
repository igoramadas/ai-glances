import Foundation
import Testing
@testable import AIGlances

@MainActor
struct AppModelTests {
    @Test func aRefreshByHandIsNotLostWhileAnAutomaticOneRuns() async throws {
        let url = "http://192.168.1.20:8377"
        let requested = Box<[String]>([])
        let repository = UsageRepository(store: try temporaryStore(), credentials: MemoryCredentials(), http: StubHttp { asked, _, _ in
            requested.change { $0.append(asked) }
            try await Task.sleep(for: .milliseconds(200))
            return HttpResult(200, #"{"version":1,"generatedAt":"2026-12-23T12:00:00Z","providers":[]}"#)
        })
        #expect(try await repository.connectServer(url, token: "token") == nil)
        requested.value = []

        let model = AppModel { repository }
        let automatic = Task { await model.refresh() }
        while requested.value.isEmpty { try await Task.sleep(for: .milliseconds(1)) }
        #expect(model.isRefreshing)
        // Another automatic one has nothing to add.
        await model.refresh()
        #expect(requested.value == ["\(url)/v1/usage"])

        let taps = (0..<3).map { _ in Task { await model.refresh(force: true) } }
        await automatic.value
        for tap in taps { await tap.value }
        #expect(requested.value == ["\(url)/v1/usage", "\(url)/v1/usage?refresh=1"])
        #expect(!model.isRefreshing)
    }
}
