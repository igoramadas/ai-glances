import AppIntents
import WidgetKit

// The settings that iOS shows for "Edit Widget". They are part of both the app, which lists the placed widgets, and the
// widgets. iOS saves the raw values with each placed widget, so never rename a case or a parameter.

struct ProviderEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Provider"
    static let defaultQuery = ProviderQuery()

    let id: String

    init(_ id: ProviderId) { self.id = id.rawValue }

    var provider: ProviderId? { ProviderId(rawValue: id) }

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: "\(provider.map { ProviderInfo[$0].name } ?? id)")
    }
}

struct ProviderQuery: EntityQuery {
    func entities(for identifiers: [String]) async throws -> [ProviderEntity] {
        identifiers.compactMap(ProviderId.init(rawValue:)).map { ProviderEntity($0) }
    }

    func suggestedEntities() async throws -> [ProviderEntity] {
        try AppGroup.store.read().connected.map { ProviderEntity($0) }
    }
}

enum LimitChoice: String, AppEnum {
    case automatic, fiveHour, daily, weekly, monthly

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Limit"
    static let caseDisplayRepresentations: [LimitChoice: DisplayRepresentation] = [
        .automatic: "Closest to running out", .fiveHour: "5-hour", .daily: "Daily", .weekly: "Weekly", .monthly: "Monthly",
    ]

    var window: UsageWindow? {
        switch self {
        case .automatic: nil
        case .fiveHour: .fiveHour
        case .daily: .daily
        case .weekly: .weekly
        case .monthly: .monthly
        }
    }
}

enum BarLimitChoice: String, AppEnum {
    case all, automatic, fiveHour, daily, weekly, monthly

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Limits"
    static let caseDisplayRepresentations: [BarLimitChoice: DisplayRepresentation] = [
        .all: "All that fit", .automatic: "Closest to running out", .fiveHour: "5-hour", .daily: "Daily", .weekly: "Weekly",
        .monthly: "Monthly",
    ]

    var window: UsageWindow? { LimitChoice(rawValue: rawValue)?.window }
}

enum TransparencyChoice: String, AppEnum {
    case automatic, percent0, percent15, percent30, percent45, percent60, percent75, percent90

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Transparency"
    static let caseDisplayRepresentations: [TransparencyChoice: DisplayRepresentation] = [
        .automatic: "Automatic", .percent0: "0%", .percent15: "15%", .percent30: "30%", .percent45: "45%", .percent60: "60%",
        .percent75: "75%", .percent90: "90%",
    ]

    var percent: Int? { Int(rawValue.dropFirst("percent".count)) }
}

enum IntervalChoice: String, AppEnum {
    case minutes15, minutes30, minutes60, minutes180, minutes360

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Interval"
    static let caseDisplayRepresentations: [IntervalChoice: DisplayRepresentation] = [
        .minutes15: "15 min", .minutes30: "30 min", .minutes60: "1 hour", .minutes180: "3 hours", .minutes360: "6 hours",
    ]

    var minutes: Int { Int(rawValue.dropFirst("minutes".count)) ?? 30 }
}

extension SquareStyle: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Style"
    static let caseDisplayRepresentations: [SquareStyle: DisplayRepresentation] = [.pie: "Pie", .number: "Number"]
}

extension ListStyle: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Style"
    static let caseDisplayRepresentations: [ListStyle: DisplayRepresentation] = [.standard: "Default", .compact: "Compact"]
}

extension BarColorMode: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Bar Color"
    static let caseDisplayRepresentations: [BarColorMode: DisplayRepresentation] = [.usage: "Usage", .provider: "Provider"]
}

extension BorderStyle: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Border"
    static let caseDisplayRepresentations: [BorderStyle: DisplayRepresentation] = [
        .standard: "Default", .black: "Solid black", .none: "None",
    ]
}

extension AvatarStyle: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Provider Icon"
    static let caseDisplayRepresentations: [AvatarStyle: DisplayRepresentation] = [.logo: "Logo", .initials: "Initials"]
}

extension LogoColorMode: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Logo Color"
    static let caseDisplayRepresentations: [LogoColorMode: DisplayRepresentation] = [.monochrome: "Monochrome", .colored: "Colored"]
}

extension WidgetTheme: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Theme"
    static let caseDisplayRepresentations: [WidgetTheme: DisplayRepresentation] = [.material: "Material", .glass: "Glass"]
}

extension WidgetBackground: AppEnum {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Background"
    static let caseDisplayRepresentations: [WidgetBackground: DisplayRepresentation] = [
        .automatic: "Automatic", .white: "White", .black: "Black", .slate: "Slate", .blue: "Blue", .teal: "Teal", .green: "Green",
        .amber: "Amber", .rose: "Rose",
    ]
}

/// What the three intents have in common. App Intents reads each one's parameters from its source, so they can't share them.
protocol HasWidgetConfig {
    static var kind: WidgetKind { get }
    var config: WidgetConfig { get }
}

struct SquareIntent: WidgetConfigurationIntent, HasWidgetConfig {
    static let kind = WidgetKind.square
    static let title: LocalizedStringResource = "Square"
    static let description = IntentDescription("One provider as a number or a pie")

    @Parameter(title: "Provider", description: "Without one, the widget shows the first connected provider.")
    var provider: ProviderEntity?
    @Parameter(title: "Limit to Show", default: .automatic)
    var limit: LimitChoice
    @Parameter(title: "Style", default: .pie)
    var style: SquareStyle
    @Parameter(title: "Bar Color", default: .usage)
    var barColorMode: BarColorMode
    @Parameter(title: "Theme", default: .material)
    var theme: WidgetTheme
    @Parameter(title: "Border", default: .standard)
    var borderStyle: BorderStyle
    @Parameter(title: "Provider Icon", default: .logo)
    var avatarStyle: AvatarStyle
    @Parameter(title: "Logo Color", default: .monochrome)
    var logoColorMode: LogoColorMode
    @Parameter(title: "Background", default: .automatic)
    var background: WidgetBackground
    @Parameter(title: "Transparency", default: .automatic)
    var transparency: TransparencyChoice
    @Parameter(title: "Refresh Every", default: .minutes30)
    var interval: IntervalChoice
    @Parameter(title: "Show Reset Time", default: true)
    var showReset: Bool

    var config: WidgetConfig {
        WidgetConfig(
            kind: Self.kind, providers: [provider?.provider].compactMap { $0 }, window: limit.window, style: style, theme: theme,
            background: background.rgb, transparency: transparency.percent, intervalMinutes: interval.minutes, showReset: showReset,
            barColorMode: barColorMode, borderStyle: borderStyle, avatarStyle: avatarStyle, logoColorMode: logoColorMode
        )
    }
}

struct BarIntent: WidgetConfigurationIntent, HasWidgetConfig {
    static let kind = WidgetKind.bar
    static let title: LocalizedStringResource = "Bar"
    static let description = IntentDescription("One provider, with a bar for each limit")

    @Parameter(title: "Provider", description: "Without one, the widget shows the first connected provider.")
    var provider: ProviderEntity?
    @Parameter(title: "Limits", default: .all)
    var limit: BarLimitChoice
    @Parameter(title: "Bar Color", default: .usage)
    var barColorMode: BarColorMode
    @Parameter(title: "Theme", default: .material)
    var theme: WidgetTheme
    @Parameter(title: "Border", default: .standard)
    var borderStyle: BorderStyle
    @Parameter(title: "Provider Icon", default: .logo)
    var avatarStyle: AvatarStyle
    @Parameter(title: "Logo Color", default: .monochrome)
    var logoColorMode: LogoColorMode
    @Parameter(title: "Background", default: .automatic)
    var background: WidgetBackground
    @Parameter(title: "Transparency", default: .automatic)
    var transparency: TransparencyChoice
    @Parameter(title: "Refresh Every", default: .minutes30)
    var interval: IntervalChoice
    @Parameter(title: "Show Reset Time", default: true)
    var showReset: Bool

    var config: WidgetConfig {
        WidgetConfig(
            kind: Self.kind, providers: [provider?.provider].compactMap { $0 }, window: limit.window, allLimits: limit == .all,
            theme: theme, background: background.rgb, transparency: transparency.percent, intervalMinutes: interval.minutes,
            showReset: showReset, barColorMode: barColorMode, borderStyle: borderStyle, avatarStyle: avatarStyle, logoColorMode: logoColorMode
        )
    }
}

struct ListIntent: WidgetConfigurationIntent, HasWidgetConfig {
    static let kind = WidgetKind.list
    static let title: LocalizedStringResource = "List"
    static let description = IntentDescription("Several providers, one bar each")

    @Parameter(title: "Providers", description: "Without any, the widget shows all connected providers.")
    var providers: [ProviderEntity]?
    @Parameter(title: "Limit to Show", default: .automatic)
    var limit: LimitChoice
    @Parameter(title: "Style", default: .standard)
    var listStyle: ListStyle
    @Parameter(title: "Bar Color", default: .usage)
    var barColorMode: BarColorMode
    @Parameter(title: "Theme", default: .material)
    var theme: WidgetTheme
    @Parameter(title: "Border", default: .standard)
    var borderStyle: BorderStyle
    @Parameter(title: "Provider Icon", default: .logo)
    var avatarStyle: AvatarStyle
    @Parameter(title: "Logo Color", default: .monochrome)
    var logoColorMode: LogoColorMode
    @Parameter(title: "Background", default: .automatic)
    var background: WidgetBackground
    @Parameter(title: "Transparency", default: .automatic)
    var transparency: TransparencyChoice
    @Parameter(title: "Refresh Every", default: .minutes30)
    var interval: IntervalChoice
    @Parameter(title: "Show Reset Time", default: true)
    var showReset: Bool

    var config: WidgetConfig {
        WidgetConfig(
            kind: Self.kind, providers: (providers ?? []).compactMap(\.provider), window: limit.window, theme: theme,
            background: background.rgb, transparency: transparency.percent, intervalMinutes: interval.minutes, showReset: showReset,
            listStyle: listStyle, barColorMode: barColorMode, borderStyle: borderStyle, avatarStyle: avatarStyle, logoColorMode: logoColorMode
        )
    }
}

/// The refresh button on a widget. iOS reloads the widget after it, whatever is left of the day's budget.
struct RefreshIntent: AppIntent {
    static let title: LocalizedStringResource = "Refresh Usage"
    static let isDiscoverable = false

    @Parameter(title: "Providers")
    var providers: [String]

    init() {}

    init(_ providers: [ProviderId]) { self.providers = providers.map(\.rawValue) }

    func perform() async throws -> some IntentResult {
        // A failure is saved with the figures, and the widget says so.
        try? await AppGroup.repository.refresh(providers.compactMap(ProviderId.init(rawValue:)), force: true)
        // One request can bring figures for the other widgets too.
        WidgetCenter.shared.reloadAllTimelines()
        return .result()
    }
}
