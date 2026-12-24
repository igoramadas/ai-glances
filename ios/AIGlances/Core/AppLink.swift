import Foundation

/// The addresses that open a place in the app: the server's QR code, and a tap on a widget that needs attention.
enum AppLink: Equatable {
    case server(SetupLink?)
    case provider(ProviderId)

    init?(_ url: URL) {
        guard url.scheme == SetupLink.scheme else { return nil }
        switch url.host() {
        case "server": self = .server(SetupLink(url.absoluteString))
        case "provider":
            guard let id = ProviderId(rawValue: url.lastPathComponent) else { return nil }
            self = .provider(id)
        default: return nil
        }
    }

    /// Where a tap on a widget leads: to what needs fixing. Nil just opens the app.
    static func widget(_ state: AppState, _ content: [ProviderContent]) -> URL? {
        guard let broken = content.first(where: { $0.status == .signIn || $0.status == .notConnected }) else {
            return nil
        }
        let id = broken.provider
        return URL(string: "\(SetupLink.scheme)://\(state.accounts[id]?.fromServer == true ? "server" : "provider/\(id.rawValue)")")
    }
}
