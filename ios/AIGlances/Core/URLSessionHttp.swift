import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The system's HTTP. Nothing is cached or stored, and redirects are not followed, so a key can't end up at another host.
final class URLSessionHttp: NSObject, Http, URLSessionTaskDelegate {
    private static let maxBody = 1_000_000

    private let session: URLSession

    override init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.urlCache = nil
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        // A widget gets little time to refresh, and away from home a server on the home network doesn't answer at all.
        configuration.timeoutIntervalForRequest = 12
        configuration.timeoutIntervalForResource = 20
        session = URLSession(configuration: configuration)
        super.init()
    }

    func request(_ url: String, headers: [String: String], body: Data?) async throws -> HttpResult {
        guard let target = URL(string: url), let host = target.host else { throw HttpError.noAnswer }
        // iOS limits plain HTTP to private addresses by itself, see NSExceptionDomains in project.yml. It can't tell where
        // a name leads to, so that is checked here, every time, because a name can move to another address.
        if target.scheme != "https" {
            let addresses = await PrivateNetwork.resolve(host)
            if addresses.isEmpty { throw HttpError.noAnswer }
            if !addresses.allSatisfy(PrivateNetwork.contains) { throw HttpError.insecure }
        }
        var request = URLRequest(url: target)
        request.httpMethod = body == nil ? "GET" : "POST"
        request.httpBody = body
        headers.forEach { request.setValue($1, forHTTPHeaderField: $0) }
        do {
            let (data, response) = try await session.data(for: request, delegate: self)
            guard data.count <= Self.maxBody, let response = response as? HTTPURLResponse else { throw HttpError.noAnswer }
            return HttpResult(
                status: response.statusCode,
                body: data,
                retryAfter: response.value(forHTTPHeaderField: "Retry-After").flatMap(TimeInterval.init).flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
            )
        } catch let error as URLError {
            switch error.code {
            case .notConnectedToInternet, .dataNotAllowed, .internationalRoamingOff: throw HttpError.offline
            case .appTransportSecurityRequiresSecureConnection: throw HttpError.insecure
            default: throw HttpError.noAnswer
            }
        }
    }

    func urlSession(
        _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}
