import Foundation

/// Texts shared by the app and the widgets.
struct Formats: Sendable {
    var now = Date()
    var locale = Locale.autoupdatingCurrent
    var timeZone = TimeZone.autoupdatingCurrent

    func window(_ window: UsageWindow) -> String {
        switch window {
        case .fiveHour: "5-hour"
        case .daily: "Daily"
        case .weekly: "Weekly"
        case .monthly: "Monthly"
        case .balance: "Balance"
        }
    }

    func windowShort(_ window: UsageWindow) -> String {
        switch window {
        case .fiveHour: "5h"
        case .daily: "day"
        case .weekly: "wk"
        case .monthly: "mo"
        case .balance: "bal"
        }
    }

    /// "5-hour", or what an amount means: "Used this month".
    func label(_ meter: Meter) -> String {
        if meter.toolsOnly { return "Tools, \(window(meter.window))" }
        if let scope = meter.scope { return "\(scope) · \(window(meter.window))" }
        if meter.percent == nil && meter.window == .monthly { return meter.amount?.isUsed == true ? "Used this month" : "Left this month" }
        return window(meter.window)
    }

    /// How widgets mark made-up figures.
    static let demo = "Demo"

    /// Ways to write `label` in the demo, from long to short. Outside the demo there is only one.
    func labels(_ content: ProviderContent, _ meter: Meter) -> [String] {
        guard content.isDemo else { return [label(meter)] }
        let names = meter.scope == nil ? [label(meter)] : [label(meter), window(meter.window)]
        return names.map { "\(Self.demo) · \($0)" } + [Self.demo]
    }

    /// "68%", "$12.40" or "1,240 cr".
    func value(_ meter: Meter) -> String { meter.percent.map(percent) ?? meter.amount.map(amount) ?? "–" }

    func percent(_ value: Double) -> String {
        // Rounding must not say "0%" when something was used, or "100%" when something is left.
        let whole = value > 0 && value < 1 ? 1 : value > 99 && value < 100 ? 99 : value
        return (whole / 100).formatted(.percent.precision(.fractionLength(0)).locale(locale))
    }

    func amount(_ amount: Amount) -> String {
        guard let code = amount.currency else {
            return amount.value.formatted(.number.precision(.fractionLength(0)).locale(locale)) + " cr"
        }
        let style = FloatingPointFormatStyle<Double>.Currency(code: code, locale: locale)
        return amount.value.formatted(abs(amount.value) >= 1000 ? style.precision(.fractionLength(0)) : style)
    }

    /// "Resets 14:30", with the day when it isn't today. Nil when unknown or already past.
    func reset(_ meter: Meter) -> String? { meter.resetsAt.flatMap { $0 > now ? "Resets \(time($0))" : nil } }

    /// "59m", "25h" or "4d" until the reset, for compact rows. One number with one unit: minutes, from 1 hour on hours, and
    /// above 36 hours the nearest number of days.
    func resetDuration(_ meter: Meter) -> String? {
        guard let at = meter.resetsAt, at > now else { return nil }
        let minutes = Int(ceil(at.timeIntervalSince(now) / 60))
        return switch minutes {
        case ..<60: "\(minutes)m"
        case ...(36 * 60): "\(minutes / 60)h"
        default: "\((minutes + 12 * 60) / (24 * 60))d"
        }
    }

    /// A shorter `reset` for narrow places: only the day, unless that is today.
    func resetDay(_ meter: Meter) -> String? {
        guard let at = meter.resetsAt, at > now else { return nil }
        return "Resets \((1...6).contains(days(at)) ? at.formatted(style.weekday(.abbreviated)) : time(at))"
    }

    /// An absolute time stays true on a widget that isn't redrawn; "5 minutes ago" would not.
    func time(_ at: Date) -> String {
        let clock = at.formatted(style.hour().minute())
        return switch abs(days(at)) {
        case 0: clock
        case 1..<7: "\(at.formatted(style.weekday(.abbreviated))) \(clock)"
        default: at.formatted(style.month(.abbreviated).day())
        }
    }

    func updated(_ at: Date) -> String { "Updated \(time(at))" }

    /// The line that explains a provider's status, or nil when all is well.
    func status(_ content: ProviderContent) -> String? {
        let from = content.meters.isEmpty ? nil : content.fetchedAt.map(time)
        return switch content.status {
        case .ok: nil
        case .loading: "Loading…"
        case .notConnected: "Tap to connect"
        case .signIn: "Key rejected, tap to fix"
        case .stale: "Old, from \(from ?? "–")"
        case .offline: from.map { "Offline, from \($0)" } ?? "Offline"
        case .failed: from.map { "Can't refresh, from \($0)" } ?? "Can't refresh"
        }
    }

    func compactValueOrStatus(_ content: ProviderContent) -> String? {
        let status = status(content)
        guard let meter = content.main, meter.percent == nil else { return status }
        return [value(meter), status].compactMap { $0 }.joined(separator: " · ")
    }

    /// What VoiceOver says about one limit of a provider.
    func spoken(_ content: ProviderContent, _ meter: Meter?) -> String {
        [
            ProviderInfo[content.provider].name, content.isDemo ? Self.demo : nil, meter.map(label), meter.map(value),
            status(content) ?? meter.flatMap(reset),
        ].compactMap { $0 }.joined(separator: ", ")
    }

    static func interval(_ minutes: Int) -> String {
        minutes < 60 ? "\(minutes) min" : minutes == 60 ? "1 hour" : "\(minutes / 60) hours"
    }

    private var style: Date.FormatStyle { Date.FormatStyle(locale: locale, calendar: calendar, timeZone: timeZone) }

    private var calendar: Calendar {
        var calendar = locale.calendar
        calendar.timeZone = timeZone
        return calendar
    }

    private func days(_ at: Date) -> Int {
        calendar.dateComponents([.day], from: calendar.startOfDay(for: now), to: calendar.startOfDay(for: at)).day ?? 0
    }
}
