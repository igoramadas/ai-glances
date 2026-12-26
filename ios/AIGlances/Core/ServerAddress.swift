import Foundation

#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

/// What `npm run link` puts in its QR code: `aiglances://server?url=…&token=…`. The one of `npm run relay` ends with
/// `&mode=relay` and has the relay code as its token.
struct SetupLink: Equatable {
    static let scheme = "aiglances"

    var url: String
    var token: String
    var isRelay: Bool

    init?(_ text: String) {
        guard
            let link = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines), encodingInvalidCharacters: false),
            link.scheme == Self.scheme, link.host == "server"
        else { return nil }
        func value(_ name: String) -> String? {
            // The server encodes a space as "+", like in a web form.
            let raw = link.percentEncodedQueryItems?.first { $0.name == name }?.value?.replacingOccurrences(of: "+", with: "%20")
            return raw?.removingPercentEncoding.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 }
        }
        guard let url = value("url"), let token = value("token") else { return nil }
        switch link.percentEncodedQueryItems?.first(where: { $0.name == "mode" }).map({ $0.value ?? "" }) {
        case nil: isRelay = false
        case "relay": isRelay = true
        // From a newer server: the token must not be sent in a way it isn't meant for.
        default: return nil
        }
        self.url = url
        self.token = token
    }
}

/// Completes what was typed to an address without a slash at the end, or returns nil when it can't be one. Without
/// "http://" or "https://", a private address gets HTTP and the server's usual port, and any other one HTTPS.
func serverUrl(_ typed: String) -> String? {
    var text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
    if text.lowercased() == DemoServer.address { return DemoServer.address }
    while text.hasSuffix("/") { text.removeLast() }
    if !text.contains("://") {
        guard let url = URLComponents(string: "https://\(text)", encodingInvalidCharacters: false), let host = url.host, !host.isEmpty
        else { return nil }
        guard PrivateNetwork.isLocalName(host) else { return serverUrl("https://\(text)") }
        return serverUrl("http://\(text)" + (url.port == nil && url.path.isEmpty ? ":8377" : ""))
    }
    guard
        let url = URLComponents(string: text, encodingInvalidCharacters: false),
        let scheme = url.scheme?.lowercased(), ["http", "https"].contains(scheme),
        let host = url.percentEncodedHost, !host.isEmpty,
        url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
        // A port that is too large for a number is dropped, so the text has to have it too.
        (1...65_535).contains(url.port ?? 1), url.port != nil || !text.dropFirst(scheme.count + 3).hasPrefix("\(host):")
    else { return nil }
    return "\(scheme)://\(host)\(url.port.map { ":\($0)" } ?? "")\(url.percentEncodedPath)"
}

/// This device, a home or office network, or a VPN such as Tailscale (100.64.0.0/10).
enum PrivateNetwork {
    /// Four bytes for IPv4, sixteen for IPv6.
    static func contains(_ address: [UInt8]) -> Bool {
        if address.count == 4 {
            return switch (address[0], address[1]) {
            case (127, _), (10, _), (172, 16...31), (192, 168), (169, 254), (100, 64...127): true
            default: false
            }
        }
        guard address.count == 16 else { return false }
        // ::ffff:192.168.1.20 is IPv4 in another notation.
        if address.prefix(10).allSatisfy({ $0 == 0 }), address[10] == 0xff, address[11] == 0xff { return contains(Array(address.suffix(4))) }
        let isLoopback = address.dropLast().allSatisfy { $0 == 0 } && address[15] == 1
        return isLoopback || address[0] & 0xfe == 0xfc || (address[0] == 0xfe && address[1] & 0xc0 == 0x80)
    }

    /// The bytes of an IP address, or nil for a name.
    static func parse(_ host: String) -> [UInt8]? {
        let text = plain(host)
        var v4 = in_addr()
        if inet_pton(AF_INET, text, &v4) == 1 { return withUnsafeBytes(of: &v4) { Array($0) } }
        var v6 = in6_addr()
        if inet_pton(AF_INET6, text, &v6) == 1 { return withUnsafeBytes(of: &v6) { Array($0) } }
        return nil
    }

    /// Whether a host is clearly in a private network, without asking a name server.
    static func isLocalName(_ host: String) -> Bool {
        if let address = parse(host) { return contains(address) }
        let name = plain(host).lowercased()
        return !name.contains(".") || [".local", ".lan", ".home.arpa", ".internal"].contains { name.hasSuffix($0) }
    }

    /// The addresses behind `host`, or none when there are none.
    static func resolve(_ host: String) async -> [[UInt8]] {
        if let address = parse(host) { return [address] }
        // getaddrinfo waits for the network, which Swift's own threads must not do.
        return await withCheckedContinuation { continuation in
            DispatchQueue.global(qos: .userInitiated).async { continuation.resume(returning: lookUp(plain(host))) }
        }
    }

    private static func lookUp(_ name: String) -> [[UInt8]] {
        var found: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(name, nil, nil, &found) == 0 else { return [] }
        defer { freeaddrinfo(found) }
        var addresses: [[UInt8]] = []
        var next = found
        while let entry = next?.pointee {
            next = entry.ai_next
            guard let address = entry.ai_addr else { continue }
            if entry.ai_family == AF_INET {
                address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { socket in
                    withUnsafeBytes(of: socket.pointee.sin_addr) { addresses.append(Array($0)) }
                }
            } else if entry.ai_family == AF_INET6 {
                address.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { socket in
                    withUnsafeBytes(of: socket.pointee.sin6_addr) { addresses.append(Array($0)) }
                }
            }
        }
        return addresses
    }

    private static func plain(_ host: String) -> String { host.trimmingCharacters(in: CharacterSet(charactersIn: "[]")) }
}

/// Whether a server's full address leads to this device or its network.
func isLocal(_ url: String) -> Bool {
    URLComponents(string: url)?.host.map(PrivateNetwork.isLocalName) ?? false
}
