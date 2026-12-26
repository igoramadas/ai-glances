import Foundation

/// Decides what a widget refreshes and when. iOS has the last word: it reloads widgets when it sees fit, often every 15 to
/// 60 minutes, and later for widgets that are rarely looked at.
enum RefreshPolicy {
    /// WidgetKit wants at least this between two reloads.
    static let shortest: TimeInterval = 5 * 60

    /// In Low Power Mode every interval doubles.
    static func interval(_ config: WidgetConfig, lowPower: Bool) -> TimeInterval {
        TimeInterval(config.intervalMinutes * 60 * (lowPower ? 2 : 1))
    }

    /// Those a refresh can help. The others wait for a new key or token.
    private static func pollable(_ state: AppState, _ config: WidgetConfig) -> [ProviderId] {
        config.shownProviders(state).filter { state.accounts[$0] != nil && state.usage[$0]?.error != .signIn }
    }

    /// Providers whose interval has about passed. A widget that is reloaded sooner, or right after another one that shows
    /// the same provider, uses the reading that is there.
    static func due(_ state: AppState, _ config: WidgetConfig, lowPower: Bool, now: Date) -> [ProviderId] {
        pollable(state, config).filter { id in
            guard let last = state.usage[id]?.attemptedAt else { return true }
            // A clock that was set back must not stop the refreshes.
            return now < last || now.timeIntervalSince(last) >= interval(config, lowPower: lowPower) * 0.7
        }
    }

    /// When to ask iOS for the next reload, or nil when there is nothing to refresh.
    static func nextReload(_ state: AppState, _ config: WidgetConfig, lowPower: Bool, now: Date) -> Date? {
        pollable(state, config).map { id in
            let last = min(state.usage[id]?.attemptedAt ?? now, now)
            return max(last + interval(config, lowPower: lowPower), state.usage[id]?.retryAt ?? now, now + shortest)
        }.min()
    }

    /// A reading is old after two missed refreshes. One late refresh is normal, and so are gaps of an hour.
    static func staleAfter(_ config: WidgetConfig, lowPower: Bool) -> TimeInterval {
        max(interval(config, lowPower: lowPower) * 2.5, 90 * 60)
    }
}

enum Status {
    case ok
    /// Connected, but nothing was read yet.
    case loading
    /// The reading is older than it should be, or its limit has reset since.
    case stale
    case signIn, offline, failed
    /// The provider was disconnected.
    case notConnected
}

/// What a widget says about one provider. `meters` holds the last good figures, whatever the `status`.
struct ProviderContent: Equatable, Sendable {
    var provider: ProviderId
    var status: Status
    /// The limit to lead with, then the others in order of length.
    var meters: [Meter] = []
    var fetchedAt: Date?
    /// The figures are made up.
    var isDemo = false

    var main: Meter? { meters.first }
    var needsAttention: Bool { [.signIn, .failed, .notConnected].contains(status) }
}

/// Turns the saved state into what `config`'s widget shows. An empty list means that nothing is connected.
func widgetContent(_ state: AppState, _ config: WidgetConfig, lowPower: Bool, now: Date) -> [ProviderContent] {
    config.shownProviders(state).map { id in
        guard state.accounts[id] != nil, let record = state.usage[id] else { return ProviderContent(provider: id, status: .notConnected) }
        let meters = (record.report?.meters ?? []).leadBy(config.window)
        let status: Status = switch record.error {
        case .signIn: .signIn
        case .offline: .offline
        case .some: .failed
        case nil:
            if let main = meters.first {
                if let reset = main.resetsAt, reset <= now { .stale }
                else if now.timeIntervalSince(record.fetchedAt ?? .distantPast) > RefreshPolicy.staleAfter(config, lowPower: lowPower) { .stale }
                else { .ok }
            } else { .loading }
        }
        return ProviderContent(provider: id, status: status, meters: meters, fetchedAt: record.fetchedAt, isDemo: state.isDemo(id))
    }
}

/// The times at which the same figures have to be shown differently: a limit resets, a reading gets old, or a new day
/// changes "Resets Sat 14:00". A widget can draw these ahead, so they cost no reload.
func widgetChanges(_ state: AppState, _ config: WidgetConfig, lowPower: Bool, now: Date, calendar: Calendar = .current) -> [Date] {
    let content = widgetContent(state, config, lowPower: lowPower, now: now)
    let midnight = calendar.nextDate(after: now, matching: DateComponents(hour: 0), matchingPolicy: .nextTime)
    let resets = content.flatMap { $0.meters.prefix(config.allLimits ? .max : 1) }.compactMap(\.resetsAt)
    let old = content.compactMap { $0.fetchedAt.map { $0 + RefreshPolicy.staleAfter(config, lowPower: lowPower) + 1 } }
    let times = (resets + old + [midnight].compactMap { $0 }).filter { $0 > now && $0 < now + 24 * 3600 }.sorted()
    return times.reduce(into: []) { kept, time in
        // Close ones are drawn together, at the later time, when both are true.
        if let last = kept.last, time.timeIntervalSince(last) < RefreshPolicy.shortest { kept[kept.count - 1] = time } else { kept.append(time) }
    }
}

extension [Meter] {
    /// Puts the meter for `window` first. Without a choice, or when the provider doesn't report that limit, it is the one
    /// closest to running out. When several limits are for that window, the one for the whole plan leads, or else the one
    /// closest to running out. A tools-only allowance leads only when there is nothing else.
    func leadBy(_ window: UsageWindow?) -> [Meter] {
        let asked = indices.filter { self[$0].window == window && !self[$0].toolsOnly }
        let forPlan = indices.filter { !self[$0].toolsOnly }
        let candidates = !asked.isEmpty ? asked : !forPlan.isEmpty ? forPlan : Array<Int>(indices)
        let fullest = candidates.reduce(nil as Int?) { best, index in
            guard let best else { return index }
            return (self[index].percent ?? -1) > (self[best].percent ?? -1) ? index : best
        }
        guard let main = asked.first(where: { self[$0].scope == nil }) ?? fullest else { return self }
        var rest = self
        return [rest.remove(at: main)] + rest
    }
}
