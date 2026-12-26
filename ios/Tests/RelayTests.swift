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
            _ = try await CompanionServer.fetch(Relay.url, token: code, now: now, http: http)
            return nil
        } catch {
            return (error as? UsageFailure)?.error
        }
    }

    @Test func opensTheUploadAndCountsItsAge() async throws {
        // Forcing has no meaning here: the address stays the same.
        let readings = try await CompanionServer.fetch(Relay.url, token: code, now: now, http: relay(), force: true)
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
}
