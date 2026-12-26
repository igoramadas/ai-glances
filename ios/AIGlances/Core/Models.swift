import Foundation

/// The AI services the app knows. The names are saved in the state file and in placed widgets, so never rename one.
enum ProviderId: String, Codable, CodingKeyRepresentable, CaseIterable, Sendable {
    case claude, chatgpt, antigravity, meta, copilot, openCodeGo, commandCode, deepSeek, zai, devin, capy, grok, openrouter
}

/// From short to long, which is also the order in which limits are listed.
enum UsageWindow: Int, Codable, Comparable, CaseIterable, Sendable {
    case fiveHour, daily, weekly, monthly, balance

    static func < (a: UsageWindow, b: UsageWindow) -> Bool { a.rawValue < b.rawValue }
}

/// An absolute figure, for providers that report no percentage. `currency` is nil for credits.
struct Amount: Codable, Equatable, Sendable {
    var value: Double
    var currency: String?
    var isUsed = false
}

/// One usage figure as the provider reported it. `percent` is nil when it gave no limit to compare with.
struct Meter: Codable, Equatable, Sendable {
    var window: UsageWindow
    var percent: Double?
    var amount: Amount?
    var resetsAt: Date?
    /// A separate allowance for tools (Z.ai's MCP calls), not the main plan limit.
    var toolsOnly = false
    /// What the limit covers when that isn't the whole plan, like a group of models.
    var scope: String?
}

/// A successful reading. `identity` is what the provider calls the account behind the key (a login or organization ID),
/// kept so that later refreshes can skip looking it up.
struct UsageReport: Codable, Equatable, Sendable {
    var meters: [Meter]
    var identity: String?

    /// Works out how much of the user's own monthly allowance was used. Nil shows only the amount.
    mutating func measure(against allowance: Int?) {
        for index in meters.indices {
            guard let amount = meters[index].amount, amount.isUsed else { continue }
            meters[index].percent = allowance.flatMap { $0 > 0 ? amount.value / Double($0) * 100 : nil }
        }
    }
}

enum UsageError: String, Codable, Sendable {
    /// The key was rejected; only a new key helps.
    case signIn
    /// The key is valid but can't read usage, for example because the plan ended.
    case noAccess
    case rateLimited
    case offline
    /// The provider answered with an error or not at all.
    case unavailable
    /// The answer had a shape this version doesn't know.
    case unreadable
    /// Something has to be fixed on the companion server; `UsageRecord.message` says what.
    case onServer
    /// Plain HTTP to an address outside private networks, which the app doesn't use.
    case insecure
}

struct UsageFailure: Error, Equatable {
    var error: UsageError
    var retryAfter: TimeInterval?
}

/// The last good `report` stays when a refresh fails; `error` then says why it is old.
struct UsageRecord: Codable, Equatable, Sendable {
    var report: UsageReport?
    var fetchedAt: Date?
    var attemptedAt: Date?
    var error: UsageError?
    var retryAt: Date?
    /// The companion server's own words about `error`.
    var message: String?
}

/// A connected provider. Its key, if it has one, is in the `CredentialStore`.
struct Account: Codable, Equatable, Sendable {
    var connectedAt: Date
    /// Monthly allowance typed in by the user, for providers that report use but no limit.
    var monthlyAllowance: Int?
    /// Read by the companion server, not with a key on this device.
    var fromServer = false
}

/// The connected companion server. Its token is in the `CredentialStore`. The demo is one too, without a token.
struct Server: Codable, Equatable, Sendable {
    var url: String
    var connectedAt: Date
    /// The last time it answered.
    var fetchedAt: Date?
    var error: UsageError?
    /// Providers that aren't set up on the server, with its reason.
    var missing: [ProviderId: String] = [:]
    /// `url` is the relay, and the token is a relay code.
    var isRelay = false

    var isDemo: Bool { url == DemoServer.address }
}

extension Server {
    init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            url: try values.decode(String.self, forKey: .url),
            connectedAt: try values.decode(Date.self, forKey: .connectedAt),
            fetchedAt: try values.decodeIfPresent(Date.self, forKey: .fetchedAt),
            error: try values.decodeIfPresent(UsageError.self, forKey: .error),
            missing: try values.decode([ProviderId: String].self, forKey: .missing),
            // Absent when it was saved before there was a relay.
            isRelay: try values.decodeIfPresent(Bool.self, forKey: .isRelay) ?? false
        )
    }
}

/// The real server and its last figures, kept for when the demo ends. Its token stays in the `CredentialStore`.
struct PausedServer: Codable, Equatable, Sendable {
    var server: Server
    var accounts: [ProviderId: Account]
    var usage: [ProviderId: UsageRecord]
}

/// Everything the app and its widgets remember, except keys. Widgets keep their own settings in the system.
struct AppState: Codable, Equatable, Sendable {
    var accounts: [ProviderId: Account] = [:]
    var usage: [ProviderId: UsageRecord] = [:]
    var server: Server?
    var providerColors: [ProviderId: Int] = [:]
    /// Only while the demo runs.
    var paused: PausedServer?

    init(
        accounts: [ProviderId: Account] = [:], usage: [ProviderId: UsageRecord] = [:], server: Server? = nil,
        providerColors: [ProviderId: Int] = [:], paused: PausedServer? = nil
    ) {
        self.accounts = accounts
        self.usage = usage
        self.server = server
        self.providerColors = providerColors
        self.paused = paused
    }

    init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        self.init(
            accounts: try values.decode([ProviderId: Account].self, forKey: .accounts),
            usage: try values.decode([ProviderId: UsageRecord].self, forKey: .usage),
            server: try values.decodeIfPresent(Server.self, forKey: .server),
            providerColors: try values.decodeIfPresent([ProviderId: Int].self, forKey: .providerColors) ?? [:],
            paused: try values.decodeIfPresent(PausedServer.self, forKey: .paused)
        )
    }

    /// The connected providers, in the order the app lists them.
    var connected: [ProviderId] { ProviderId.allCases.filter { accounts[$0] != nil } }
}

enum WidgetKind: String, CaseIterable, Sendable { case square, bar, list }

enum WidgetTheme: String, CaseIterable, Sendable {
    case material, glass

    var defaultTransparency: Int { self == .material ? 0 : 30 }
}

enum SquareStyle: String, CaseIterable, Sendable { case pie, number }

enum ListStyle: String, CaseIterable, Sendable { case standard, compact }

enum BarColorMode: String, CaseIterable, Sendable { case usage, provider }

enum BorderStyle: String, CaseIterable, Sendable { case standard, black, none }

enum AvatarStyle: String, CaseIterable, Sendable { case logo, initials }

enum LogoColorMode: String, CaseIterable, Sendable { case monochrome, colored }

/// The background colors to choose from. `automatic` is the theme's own, which follows dark mode.
enum WidgetBackground: String, CaseIterable, Sendable {
    case automatic, white, black, slate, blue, teal, green, amber, rose

    var rgb: Int? {
        switch self {
        case .automatic: nil
        case .white: 0xFFFFFF
        case .black: 0x101014
        case .slate: 0x37474F
        case .blue: 0x1D4E89
        case .teal: 0x0F5C5C
        case .green: 0x2F5D34
        case .amber: 0xF2C14E
        case .rose: 0x8C2F4B
        }
    }
}

/// The settings of one widget, as chosen with "Edit Widget".
struct WidgetConfig: Equatable, Sendable {
    static let intervals = [15, 30, 60, 180, 360]

    var kind: WidgetKind
    /// Empty shows what is connected: the first provider, or all of them in a list.
    var providers: [ProviderId] = []
    /// Nil shows the limit closest to running out.
    var window: UsageWindow?
    /// For a bar: every limit that fits, instead of one.
    var allLimits = false
    var style = SquareStyle.pie
    var theme = WidgetTheme.material
    /// An RGB color, or nil for the theme's own. See `WidgetBackground`.
    var background: Int?
    /// Percent, or nil for the theme's default.
    var transparency: Int?
    var intervalMinutes = 30
    var showReset = true
    var listStyle = ListStyle.standard
    var barColorMode = BarColorMode.usage
    var borderStyle = BorderStyle.standard
    var avatarStyle = AvatarStyle.logo
    var logoColorMode = LogoColorMode.monochrome

    var showsGlassRim: Bool { theme == .glass && borderStyle == .standard }

    var effectiveTransparency: Int { transparency ?? theme.defaultTransparency }

    func shownProviders(_ state: AppState) -> [ProviderId] {
        let chosen = providers.isEmpty ? state.connected : providers
        // The system lets people add the same provider twice.
        return kind == .list ? chosen.reduce(into: []) { if !$0.contains($1) { $0.append($1) } } : Array(chosen.prefix(1))
    }
}
