import Foundation

extension AppState {
    /// Made-up figures for the widget gallery and the previews in the app, until something is connected.
    static func sample(_ now: Date) -> AppState {
        func used(_ window: UsageWindow, _ percent: Double, hours: Double) -> Meter {
            Meter(window: window, percent: percent, resetsAt: now + hours * 3600)
        }
        let reports: [ProviderId: [Meter]] = [
            .claude: [used(.weekly, 68, hours: 72), used(.fiveHour, 42, hours: 2)],
            .chatgpt: [used(.weekly, 34, hours: 120), used(.fiveHour, 87, hours: 1.5)],
            .copilot: [used(.monthly, 51, hours: 200)],
        ]
        return AppState(
            accounts: reports.mapValues { _ in Account(connectedAt: now) },
            usage: reports.mapValues { UsageRecord(report: UsageReport(meters: $0), fetchedAt: now, attemptedAt: now) }
        )
    }
}
