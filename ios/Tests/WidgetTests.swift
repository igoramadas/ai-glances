import Foundation
import Testing
@testable import AIGlances

private let now = date("2026-12-23T12:00:00Z")
private let fiveHour = Meter(window: .fiveHour, percent: 30, resetsAt: now + 3600)
private let weekly = Meter(window: .weekly, percent: 70, resetsAt: now + 3 * 86_400)

private func record(minutesOld: Double = 1, error: UsageError? = nil, _ meters: Meter...) -> UsageRecord {
    UsageRecord(
        report: UsageReport(meters: meters.isEmpty ? [fiveHour, weekly] : meters), fetchedAt: now - minutesOld * 60,
        attemptedAt: now - minutesOld * 60, error: error
    )
}

private func state(_ usage: [ProviderId: UsageRecord]) -> AppState {
    AppState(accounts: usage.mapValues { _ in Account(connectedAt: now) }, usage: usage)
}

struct WidgetContentTests {
    private let config = WidgetConfig(kind: .square, providers: [.zai])

    private func content(_ record: UsageRecord, _ config: WidgetConfig? = nil, lowPower: Bool = false) -> ProviderContent {
        widgetContent(state([.zai: record]), config ?? self.config, lowPower: lowPower, now: now)[0]
    }

    @Test func leadsWithTheLimitClosestToRunningOutUnlessOneIsChosen() {
        #expect(content(record()).meters == [weekly, fiveHour])
        var chosen = config
        chosen.window = .fiveHour
        #expect(content(record(), chosen).meters == [fiveHour, weekly])
        // Not reported by this provider: the default, under its own name.
        chosen.window = .daily
        #expect(content(record(), chosen).main == weekly)
    }

    @Test func aToolsAllowanceDoesNotPassForThePlansLimit() {
        let tools = Meter(window: .monthly, percent: 95, toolsOnly: true)
        #expect([fiveHour, tools].leadBy(nil).first == fiveHour)
        #expect([fiveHour, tools].leadBy(.monthly).first == fiveHour)
        #expect([tools].leadBy(nil).first == tools)
        #expect([Meter]().leadBy(.weekly).isEmpty)
    }

    @Test func theLimitForTheWholePlanLeadsItsWindowAndElseTheFullest() {
        let opus = Meter(window: .weekly, percent: 90, scope: "Opus")
        let gemini = Meter(window: .weekly, percent: 20, scope: "Gemini")
        #expect([fiveHour, opus, weekly].leadBy(.weekly).first == weekly)
        #expect([fiveHour, weekly, opus].leadBy(nil).first == opus)
        #expect([gemini, opus].leadBy(.weekly).first == opus)
    }

    @Test func aReadingIsOldAfterTwoMissedRefreshesLaterInLowPowerMode() {
        #expect(content(record(minutesOld: 89)).status == .ok)
        #expect(content(record(minutesOld: 91)).status == .stale)
        #expect(content(record(minutesOld: 91), lowPower: true).status == .ok)
        #expect(content(record(minutesOld: 151), lowPower: true).status == .stale)
    }

    @Test func aReadingFromBeforeTheLimitsResetIsOldNotZero() {
        let content = content(record(minutesOld: 5, Meter(window: .fiveHour, percent: 30, resetsAt: now - 60)))
        #expect(content.status == .stale)
        #expect(content.main?.percent == 30)
    }

    @Test(arguments: [(UsageError.signIn, Status.signIn), (.offline, .offline), (.unavailable, .failed), (.onServer, .failed)])
    func failuresKeepTheLastFigures(error: UsageError, status: Status) {
        let content = content(record(error: error))
        #expect(content.status == status)
        #expect(content.main == weekly)
    }

    @Test func nothingReadYetAndNotConnected() {
        #expect(content(UsageRecord()).status == .loading)
        #expect(widgetContent(AppState(), config, lowPower: false, now: now) == [ProviderContent(provider: .zai, status: .notConnected)])
    }

    @Test func withoutAChoiceAWidgetShowsWhatIsConnected() {
        let state = state([.zai: record(), .deepSeek: record(), .claude: record()])
        #expect(WidgetConfig(kind: .bar).shownProviders(state) == [.claude])
        #expect(WidgetConfig(kind: .list).shownProviders(state) == [.claude, .deepSeek, .zai])
        #expect(WidgetConfig(kind: .list, providers: [.zai, .claude, .zai]).shownProviders(state) == [.zai, .claude])
        #expect(WidgetConfig(kind: .list).shownProviders(AppState()).isEmpty)
    }

    @Test func whatChangesByItselfIsDrawnAhead() {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = .gmt
        func changes(_ config: WidgetConfig, _ record: UsageRecord) -> [Date] {
            widgetChanges(state([.zai: record]), config, lowPower: false, now: now, calendar: utc)
        }
        let old = now - 60 + 90 * 60 + 1
        let midnight = date("2026-12-24T00:00:00Z")
        // The weekly limit leads and resets in days; a bar also shows the 5-hour one.
        #expect(changes(config, record()) == [old, midnight])
        #expect(changes(WidgetConfig(kind: .bar, providers: [.zai], allLimits: true), record()) == [now + 3600, old, midnight])
        // At each of those times the widget says something else.
        let later = widgetContent(state([.zai: record()]), config, lowPower: false, now: old)
        #expect(later[0].status == .stale)
        // Two at about the same time become one.
        #expect(changes(config, record(Meter(window: .daily, percent: 1, resetsAt: midnight + 60))) == [old, midnight + 60])
    }
}

struct RefreshPolicyTests {
    private func widget(_ minutes: Int, _ providers: ProviderId...) -> WidgetConfig {
        WidgetConfig(kind: .list, providers: providers, intervalMinutes: minutes)
    }

    @Test func lowPowerModeDoublesTheInterval() {
        #expect(RefreshPolicy.interval(widget(30), lowPower: false) == 1800)
        #expect(RefreshPolicy.interval(widget(30), lowPower: true) == 3600)
    }

    @Test func aProviderIsDueWhenItsIntervalHasAboutPassed() {
        func due(_ minutes: Double, lowPower: Bool = false) -> Bool {
            !RefreshPolicy.due(state([.zai: record(minutesOld: minutes)]), widget(15, .zai), lowPower: lowPower, now: now).isEmpty
        }
        #expect(!due(5))
        #expect(due(12))
        #expect(!due(15, lowPower: true))
        #expect(due(30, lowPower: true))
        // The clock was set back.
        #expect(due(-60))
    }

    @Test func theNextReloadFollowsTheReadingThatIsThere() {
        let state = state([.zai: record(minutesOld: 10), .deepSeek: record(minutesOld: 20)])
        #expect(RefreshPolicy.nextReload(state, widget(30, .zai), lowPower: false, now: now) == now + 20 * 60)
        #expect(RefreshPolicy.nextReload(state, widget(30, .zai, .deepSeek), lowPower: false, now: now) == now + 10 * 60)
        #expect(RefreshPolicy.nextReload(state, widget(30, .zai), lowPower: true, now: now) == now + 50 * 60)
        // Never sooner than iOS allows.
        #expect(RefreshPolicy.nextReload(state, widget(15, .deepSeek), lowPower: false, now: now) == now + 5 * 60)
    }

    @Test func nothingIsPolledWithoutAnAccountOrAWorkingKey() {
        #expect(RefreshPolicy.nextReload(AppState(), widget(15, .zai), lowPower: false, now: now) == nil)
        let rejected = state([.zai: record(minutesOld: 600, error: .signIn)])
        #expect(RefreshPolicy.due(rejected, widget(15, .zai), lowPower: false, now: now).isEmpty)
        #expect(RefreshPolicy.nextReload(rejected, widget(15, .zai), lowPower: false, now: now) == nil)
    }
}

struct FormatsTests {
    private let formats = Formats(now: now, locale: Locale(identifier: "en_GB"), timeZone: .gmt)

    @Test func percentagesNeverRoundToNothingOrToAll() {
        #expect([0, 0.2, 42.4, 99.7, 100, 120].map(formats.percent) == ["0%", "1%", "42%", "99%", "100%", "120%"])
    }

    @Test func amountsHaveTheirUnit() {
        #expect(formats.amount(Amount(value: 1240)) == "1,240 cr")
        #expect(formats.amount(Amount(value: 12.4, currency: "GBP")) == "£12.40")
        #expect(formats.amount(Amount(value: 1240.5, currency: "GBP")).contains(".") == false)
        #expect(formats.value(Meter(window: .weekly)) == "–")
    }

    @Test func timesSayTheDayWhenItIsNotToday() {
        #expect(formats.time(now + 7200) == "14:00")
        #expect(formats.time(now + 3 * 86_400) == "Sat 12:00")
        #expect(formats.time(now + 9 * 86_400) == "1 Jan")
        #expect(formats.reset(weekly) == "Resets Sat 12:00")
        #expect(formats.resetDay(weekly) == "Resets Sat")
        #expect(formats.resetDay(fiveHour) == "Resets 13:00")
        #expect(formats.reset(Meter(window: .weekly, resetsAt: now - 1)) == nil)
    }

    @Test func labelsSayWhatAFigureCovers() {
        #expect(formats.label(Meter(window: .monthly, percent: 1, toolsOnly: true)) == "Tools, Monthly")
        #expect(formats.label(Meter(window: .weekly, percent: 1, scope: "Gemini")) == "Gemini · Weekly")
        #expect(formats.label(Meter(window: .monthly, amount: Amount(value: 1, isUsed: true))) == "Used this month")
    }

    @Test func compactResetShowsMinutesHoursOrDays() {
        func reset(_ seconds: TimeInterval) -> String? {
            formats.resetDuration(Meter(window: .weekly, resetsAt: now + seconds))
        }
        #expect(reset(144 * 3600) == "6d")
        #expect(reset(4 * 24 * 3600) == "4d")
        #expect(reset(60 * 3600) == "3d")
        #expect(reset(60 * 3600 - 60) == "2d")
        #expect(reset(36 * 3600 + 1) == "2d")
        #expect(reset(36 * 3600) == "36h")
        #expect(reset(25 * 3600) == "25h")
        #expect(reset(12 * 3600) == "12h")
        #expect(reset(60 * 60) == "1h")
        #expect(reset(59 * 60 + 1) == "1h")
        #expect(reset(59 * 60) == "59m")
        #expect(reset(32 * 60 + 1) == "33m")
        #expect(reset(1) == "1m")
        #expect(reset(0) == nil)
        #expect(reset(-1) == nil)
        #expect(formats.resetDuration(Meter(window: .weekly)) == nil)
    }

    @Test func quotaWindowsHaveShortLabels() {
        let windows: [UsageWindow] = [.fiveHour, .daily, .weekly, .monthly, .balance]
        #expect(windows.map(formats.windowShort) == ["5h", "day", "wk", "mo", "bal"])
    }

    @Test func aStatusSaysHowOldTheFiguresAre() {
        var content = ProviderContent(provider: .zai, status: .offline, meters: [weekly], fetchedAt: now - 3600)
        #expect(formats.status(content) == "Offline, from 11:00")
        #expect(formats.spoken(content, weekly) == "Z.ai, Weekly, 70%, Offline, from 11:00")
        content.status = .ok
        #expect(formats.status(content) == nil)
        #expect(formats.spoken(content, weekly) == "Z.ai, Weekly, 70%, Resets Sat 12:00")
        content.meters = []
        content.status = .failed
        #expect(formats.status(content) == "Can't refresh")
    }

    @Test func compactDetailKeepsTheCachedBalanceAlongsideItsStatus() {
        let balance = Meter(window: .balance, amount: Amount(value: 12.4, currency: "GBP"))
        var content = ProviderContent(provider: .deepSeek, status: .ok, meters: [balance], fetchedAt: now - 3600)
        #expect(formats.compactValueOrStatus(content) == "£12.40")
        for (status, detail) in [(Status.stale, "Old"), (.offline, "Offline"), (.failed, "Can't refresh")] {
            content.status = status
            #expect(formats.compactValueOrStatus(content) == "£12.40 · \(detail), from 11:00")
        }
        content.meters = []
        #expect(formats.compactValueOrStatus(content) == "Can't refresh")
        content.status = .ok
        content.meters = [weekly]
        #expect(formats.compactValueOrStatus(content) == nil)
    }
}

struct WidgetPaletteTests {
    @Test func widgetAppearanceDefaultsKeepLogosAndOnlyGlassRims() {
        for kind in [WidgetKind.square, .bar, .list] {
            var config = WidgetConfig(kind: kind)
            #expect(config.avatarStyle == .logo)
            #expect(config.logoColorMode == .monochrome)
            #expect(config.borderStyle == .standard)
            #expect(!config.showsGlassRim)
            config.theme = .glass
            #expect(config.showsGlassRim)
            for border in [BorderStyle.black, .none] {
                config.borderStyle = border
                #expect(!config.showsGlassRim)
            }
        }
    }

    @Test func avatarStyleUsesLogosOnlyWhenRequestedAndAvailable() {
        var info = ProviderInfo[.claude]
        #expect(info.avatarLogo(.logo) == "provider_claude")
        #expect(info.avatarLogo(.initials) == nil)
        info.logo = nil
        #expect(info.avatarLogo(.logo) == nil)
    }

    @Test func logoColorUsesTheWidgetPaletteOrTheProviderColor() {
        let info = ProviderInfo[.openrouter]
        let monochrome = WidgetPalette(WidgetConfig(kind: .list), dark: false)
        let colored = WidgetPalette(WidgetConfig(kind: .list, logoColorMode: .colored), dark: false)
        #expect(monochrome.logoColors(info).tint == monochrome.onTrack)
        #expect(monochrome.logoColors(info).background == monochrome.track)
        #expect(colored.logoColors(info).tint == RGB(info.defaultColor))
    }

    @Test func coloredLogosContrastWithTheirBadgeAcrossWidgetBackgrounds() {
        let backgrounds: [Int?] = [nil, 0x101014, 0xFFFFFF]
        for theme in WidgetTheme.allCases {
            for background in backgrounds {
                for dark in [false, true] {
                    let config = WidgetConfig(kind: .list, theme: theme, background: background, logoColorMode: .colored)
                    let palette = WidgetPalette(config, dark: dark)
                    for info in ProviderInfo.all {
                        let colors = palette.logoColors(info)
                        #expect(colors.tint.contrast(on: colors.background.over(palette.fill)) >= 3)
                    }
                }
            }
        }
    }

    /// 4.5:1 is the accessibility minimum for normal text, 3:1 for large text and shapes.
    @Test func everyCombinationIsReadable() {
        let backgrounds: [Int?] = [nil] + WidgetBackground.allCases.compactMap(\.rgb)
        for theme in WidgetTheme.allCases {
            for background in backgrounds {
                for transparency in stride(from: 0, through: 100, by: 10) {
                    for dark in [false, true] {
                        let config = WidgetConfig(kind: .square, theme: theme, background: background, transparency: transparency)
                        let palette = WidgetPalette(config, dark: dark)
                        // The sheen is at its brightest at the top, where the provider's name is.
                        let top = RGB.white.opacity(palette.sheen).over(palette.fill)
                        for fill in [palette.fill, top] {
                            let name: Comment = "\(theme) \(String(background ?? -1, radix: 16)) \(transparency)% dark \(dark)"
                            #expect(palette.text.contrast(on: fill) >= 4.5, name)
                            #expect(palette.textSecondary.contrast(on: fill) >= 4.5, name)
                            for color in [palette.accent, palette.high, palette.critical] { #expect(color.contrast(on: fill) >= 3, name) }
                        }
                    }
                }
            }
        }
    }

    /// 3:1 for a bar or a pie, and 4.5:1 for the number of a Square, which is text.
    @Test func everyProviderColorIsReadable() {
        let backgrounds = WidgetBackground.allCases.compactMap(\.rgb)
        // The colors people can choose are the backgrounds too, so each one also meets itself.
        let chosen = ProviderInfo.all.map { ($0.id, $0.defaultColor) } + (backgrounds + [0x000000]).map { (ProviderId.claude, $0) }
        for theme in WidgetTheme.allCases {
            for background in [nil] + backgrounds {
                for transparency in stride(from: 0, through: 100, by: 10) {
                    for dark in [false, true] {
                        for (style, minimum) in [(SquareStyle.pie, 3.0), (.number, 4.5)] {
                            let config = WidgetConfig(
                                kind: .square, style: style, theme: theme, background: background, transparency: transparency,
                                barColorMode: .provider
                            )
                            for (id, rgb) in chosen {
                                let palette = WidgetPalette(config, dark: dark, providerColors: [id: rgb])
                                let top = RGB.white.opacity(palette.sheen).over(palette.fill)
                                let color = palette.barColor(68, provider: id)
                                let contrast = min(color.contrast(on: palette.fill), color.contrast(on: top))
                                let name: Comment = "\(id) \(String(rgb, radix: 16)) on \(theme) \(String(background ?? -1, radix: 16)) \(transparency)% dark \(dark) \(style)"
                                #expect(contrast >= minimum, name)
                                #expect(color == RGB(rgb) || color == palette.text, name)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test func warningColorsStartWhereALimitGetsClose() {
        let palette = WidgetPalette(WidgetConfig(kind: .bar), dark: false)
        #expect([79, 80, 94.9, 95, 120].map(palette.level) == [palette.accent, palette.high, palette.high, palette.critical, palette.critical])
    }

    @Test func widgetColorsChangeAtEachUsageThreshold() {
        let palette = WidgetPalette(WidgetConfig(kind: .list), dark: false, providerColors: [.claude: 0x123456])
        let usage: [Double] = [0, 49.9, 50, 74.9, 75, 89.9, 90, 120]
        let colors = [0x237244, 0x237244, 0x775B00, 0x775B00, 0x8A4600, 0x8A4600, 0xB3151C, 0xB3151C]
        #expect(usage.map { palette.barColor($0, provider: .claude) } == colors.map { RGB($0) })
    }

    @Test func providerColorsUseAnOverrideOrTheProviderDefault() {
        let config = WidgetConfig(kind: .list, barColorMode: .provider)
        let palette = WidgetPalette(config, dark: false, providerColors: [.claude: 0x123456])
        #expect(palette.barColor(0, provider: .claude) == RGB(0x123456))
        #expect(palette.barColor(100, provider: .claude) == RGB(0x123456))
        #expect(palette.barColor(100, provider: .chatgpt) == RGB(ProviderInfo[.chatgpt].defaultColor))
        #expect(WidgetPalette.system.barColor(100, provider: .chatgpt) == .white)
    }

    @Test func widgetDefaultsAndSavedProviderColorsAreBackwardCompatible() throws {
        let config = WidgetConfig(kind: .list)
        #expect(config.listStyle == .standard)
        #expect(config.barColorMode == .usage)
        var state = try JSONDecoder().decode(AppState.self, from: Data(#"{"accounts":{},"usage":{}}"#.utf8))
        #expect(state.providerColors.isEmpty)
        state.providerColors[.claude] = 0x123456
        let saved = try JSONEncoder().encode(state)
        #expect(try JSONDecoder().decode(AppState.self, from: saved) == state)
    }

    @Test func matchingProviderColorFallsBackToReadableText() {
        let config = WidgetConfig(kind: .square, style: .number, background: 0x000000, barColorMode: .provider)
        let palette = WidgetPalette(config, dark: true, providerColors: [.claude: 0x000000, .chatgpt: 0xFFFF00])
        let resolved = palette.barColor(68, provider: .claude)
        #expect(resolved == palette.text)
        #expect(resolved.contrast(on: palette.fill) >= 4.5)
        #expect(palette.barColor(68, provider: .chatgpt) == RGB(0xFFFF00))
    }

    @Test func squareNumbersRequireMoreContrastThanThePie() {
        let providerColors: [ProviderId: Int] = [.claude: 0x666666]
        let pie = WidgetConfig(kind: .square, style: .pie, background: 0x000000, barColorMode: .provider)
        let number = WidgetConfig(kind: .square, style: .number, background: 0x000000, barColorMode: .provider)
        #expect(WidgetPalette(pie, dark: true, providerColors: providerColors).barColor(68, provider: .claude) == RGB(0x666666))
        #expect(WidgetPalette(number, dark: true, providerColors: providerColors).barColor(68, provider: .claude) == .white)
    }
}

struct AppLinkTests {
    @Test func linksOpenWhatTheyName() throws {
        func link(_ text: String) throws -> AppLink? { AppLink(try #require(URL(string: text))) }
        #expect(try link("aiglances://server") == .server(nil))
        #expect(try link("aiglances://server?url=nas&token=t") == .server(SetupLink("aiglances://server?url=nas&token=t")))
        #expect(try link("aiglances://provider/zai") == .provider(.zai))
        #expect(try link("aiglances://provider/other") == nil)
        #expect(try link("https://server") == nil)
    }

    @Test func aTapOnAWidgetLeadsToWhatNeedsFixing() {
        var state = state([.zai: record(error: .signIn), .claude: record()])
        let config = WidgetConfig(kind: .list)
        func link() -> String? { AppLink.widget(state, widgetContent(state, config, lowPower: false, now: now))?.absoluteString }
        #expect(link() == "aiglances://provider/zai")
        state.accounts[.zai]?.fromServer = true
        #expect(link() == "aiglances://server")
        state.usage[.zai]?.error = .unavailable
        #expect(link() == nil)
    }
}
