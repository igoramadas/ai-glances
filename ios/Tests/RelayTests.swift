import Foundation
import Testing
@testable import AIGlances

/// The code, token and upload were made by companion/src/relay.ts.
private let code = "relay_AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
private let token = "aFVZil-FBTqq7X1OltkEdHC0kQ8LGbe2hjkvqy178H8"
private let sealed = "LybxUt7ggf_RUR8k6JQMs1MpMqZxwvuCxZ1j8hCSMZBPc941_5mIzOk5fz8cMZicSN2YlKGaKEbBXR-zKXc6mTYdnwsuimk0JZ1UQBWzeHghgUASQq0vml6jXD0GsIXjn-oVRJXUd9qHCHiNqeZafusPdWGPXdifH9jWG7K6Y14nWaEwCyen8A8gsrAZM4pLQ6NvlQ0AtJHZwXr2iuey_Y3PccY8Q6ZtPu2bKuOqXA2qmQZkwYZBjsEQBXrxA6YtDNEP7SvfCgmUP08k20k7fB8090NE"

@Suite struct RelayTests {
    private let now = Date(timeIntervalSince1970: 1_798_000_000)

    private func relay(age: Int = 60, data: String = sealed, status: Int = 200) -> StubHttp {
        StubHttp { url, headers, _ in
            #expect(url == "\(Relay.url)/v1/usage")
            #expect(headers["Authorization"] == "Bearer \(token)")
            return HttpResult(status, "{\"version\":1,\"age\":\(age),\"data\":\"\(data)\"}")
        }
    }

    private func failure(_ http: StubHttp, code: String = code) async -> UsageError? {
        do {
            _ = try await CompanionServer.fetch(Relay.url, token: code, isRelay: true, now: now, http: http)
            return nil
        } catch {
            return (error as? UsageFailure)?.error
        }
    }

    @Test func opensTheUploadAndCountsItsAge() async throws {
        // Forcing has no meaning here: the address stays the same.
        let readings = try await CompanionServer.fetch(Relay.url, token: code, isRelay: true, now: now, http: relay(), force: true)
        #expect(readings[.claude]?.report?.meters.first?.percent == 42)
        #expect(readings[.claude]?.readAt == now - 3 * 60)
    }

    @Test func refusesWhatItCannotTrust() async {
        #expect(await failure(relay(status: 404)) == .unavailable)
        #expect(await failure(relay(age: 3601)) == .unavailable)
        #expect(await failure(relay(data: String(sealed.dropLast(4)) + "AAAA")) == .unreadable)
        #expect(await failure(relay(data: "AAAA")) == .unreadable)
        #expect(await failure(relay(), code: "relay_short") == .signIn)
        #expect(Relay.isValid(code))
        #expect(!Relay.isValid(String(code.dropFirst("relay_".count))))
    }

    @Test func onlyTheLinkSaysThatItIsForTheRelay() {
        func isRelay(_ more: String) -> Bool? { SetupLink("aiglances://server?url=nas&token=\(code)\(more)")?.isRelay }
        #expect(isRelay("&mode=relay") == true)
        #expect(isRelay("") == false)
        // From a newer server. Guessing could send the token where it must not go.
        for mode in ["&mode=", "&mode", "&mode=direct", "&mode=RELAY", "&mode=%zz"] { #expect(isRelay(mode) == nil, "\(mode)") }
    }
}

/// How a saved server is asked depends on its saved mode, never on what its token looks like.
struct RelayModeTests {
    private struct Asked: Equatable {
        var url: String
        var token: String?
    }

    private let store = try! temporaryStore()
    private let now = Date(timeIntervalSince1970: 1_798_000_000)
    private let requested = Box<[Asked]>([])

    private var state: AppState { get throws { try store.read() } }

    /// Answers a derived token like the relay does, and any other one like a server.
    private func repository() -> UsageRepository {
        UsageRepository(store: store, credentials: MemoryCredentials(), http: StubHttp { [requested] url, headers, _ in
            let sent = headers["Authorization"].map { String($0.dropFirst("Bearer ".count)) }
            requested.change { $0.append(Asked(url: url, token: sent)) }
            return HttpResult(200, sent == token
                ? "{\"version\":1,\"age\":60,\"data\":\"\(sealed)\"}"
                : #"{"version":1,"generatedAt":"2026-12-23T12:00:00Z","providers":[]}"#)
        }, now: { [now] in now })
    }

    @Test(arguments: [code, "relay_my-own-token-of-32-characters-or-more"])
    func aServersOwnTokenIsSentAsItIs(own: String) async throws {
        let repository = repository()
        #expect(try await repository.connectServer("http://nas:8377", token: own) == nil)
        try await repository.refreshAll(force: true)
        #expect(requested.value == ["", "?refresh=1"].map { Asked(url: "http://nas:8377/v1/usage\($0)", token: own) })
        #expect(try state.server?.isRelay == false)
        #expect(try state.server?.fetchedAt == now)
    }

    @Test func theRelayStaysOneInTheFileAndAfterTheDemo() async throws {
        let url = "https://relay.example.com"
        let repository = repository()
        #expect(try await repository.connectServer(url, token: code, isRelay: true) == nil)
        let real = try state
        #expect(real.server?.isRelay == true)
        #expect(real.server?.fetchedAt == now - 3 * 60)
        _ = try await repository.connectServer(DemoServer.address, token: "")
        #expect(try state.server?.isRelay == false)
        #expect(try state.paused?.server.isRelay == true)
        try await repository.leaveDemo()
        #expect(try state == real)
        try await repository.refreshAll(force: true)
        #expect(requested.value == Array(repeating: Asked(url: "\(url)/v1/usage", token: token), count: 2))
        #expect(try state.server?.fetchedAt == now - 3 * 60)
    }

    @Test func ourRelayNeverGetsTheCodeItself() async throws {
        let repository = repository()
        #expect(try await repository.connectServer(Relay.url, token: "relay_my-own-token-of-32-characters-or-more") == .signIn)
        #expect(try await repository.connectServer(Relay.url, token: code) == nil)
        #expect(requested.value == [Asked(url: "\(Relay.url)/v1/usage", token: token)])
        #expect(try state.server?.isRelay == true)
    }

    @Test func aServerFromBeforeTheRelayIsReadAsItWas() throws {
        let server = #"{"url":"http://nas:8377","connectedAt":1,"fetchedAt":2,"missing":{"meta":"Why"}}"#
        let old = #"{"accounts":{},"usage":{},"server":\#(server),"paused":{"server":\#(server),"accounts":{},"usage":{}}}"#
        try Data(old.utf8).write(to: store.folder.appending(path: "state.json"))
        for read in [try state.server, try state.paused?.server] {
            #expect(read?.url == "http://nas:8377")
            #expect(read?.missing == [.meta: "Why"])
            #expect(read?.isRelay == false)
        }
    }
}
