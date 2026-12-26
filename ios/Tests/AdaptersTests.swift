import Foundation
import Testing
@testable import AIGlances

/// Response shapes come from the providers' docs, or from recorded answers in open-source trackers where noted. They are
/// the same ones as in the Android app's tests.
struct AdaptersTests {
    private let requested = Box<[String]>([])
    private let posted = Box<[String]>([])

    private func read(
        _ adapter: UsageAdapter, _ answers: [String: String], status: Int = 200, identity: String? = nil, allowance: Int? = nil,
        now: String = "2026-12-23T12:00:00Z"
    ) async throws -> UsageReport {
        let http = StubHttp { [requested, posted] url, headers, body in
            requested.change { $0.append(url) }
            if let body { posted.change { $0.append(String(decoding: body, as: UTF8.self)) } }
            // A key goes in the header or in the body, never both.
            #expect(headers["Authorization"] == (body == nil ? "Bearer secret" : nil))
            guard let answer = answers.first(where: { url.contains($0.key) })?.value else { return HttpResult(500, "") }
            return HttpResult(status, answer)
        }
        return try await adapter(UsageRequest(key: "secret", now: date(now), identity: identity, monthlyAllowance: allowance), http)
    }

    private func openRouter(_ data: String, status: Int = 200) async throws -> [Meter] {
        try await read(OpenRouter.fetch, ["https://openrouter.ai/api/v1/key": #"{"data":\#(data)}"#], status: status).meters
    }

    @Test func openRouterKeepsTheTightestRecurringBudgetPerWindow() async throws {
        let meters = try await openRouter("""
            {"budgets":[
              {"reset_interval":"weekly","limit_usd":50,"spend_usd":10},
              {"reset_interval":"daily","limit_usd":20,"spend_usd":10,"remaining_usd":10},
              {"reset_interval":"daily","limit_usd":10,"spend_usd":5,"remaining_usd":5,"resets_at":"2026-12-24T00:00:00Z"},
              {"reset_interval":"monthly","limit_usd":100,"spend_usd":75},
              {"reset_interval":"weekly","limit_usd":10,"spend_usd":3},
              {"reset_interval":"weekly","limit_usd":0,"spend_usd":0},
              {"reset_interval":"never","limit_usd":5,"spend_usd":5}]}
            """)
        #expect(meters == [
            Meter(window: .daily, percent: 50, amount: Amount(value: 5, currency: "USD", isUsed: true), resetsAt: date("2026-12-24T00:00:00Z")),
            Meter(window: .weekly, percent: 100, amount: Amount(value: 0, currency: "USD", isUsed: true)),
            Meter(window: .monthly, percent: 75, amount: Amount(value: 75, currency: "USD", isUsed: true)),
        ])
    }

    @Test func openRouterFallsBackToTheEffectiveBudgetKeyLimitBalanceOrMonthlySpend() async throws {
        let weekly = #"{"budgets":[],"effective_budget":{"reset_interval":"weekly","limit_usd":20,"spend_usd":5}}"#
        #expect(try await openRouter(weekly) == [Meter(window: .weekly, percent: 25, amount: Amount(value: 5, currency: "USD", isUsed: true))])
        #expect(try await openRouter(#"{"limit":20,"limit_remaining":15,"limit_reset":"daily"}"#) ==
            [Meter(window: .daily, percent: 25, amount: Amount(value: 5, currency: "USD", isUsed: true))])
        #expect(try await openRouter(#"{"limit":20,"limit_remaining":15,"limit_reset":null}"#) ==
            [Meter(window: .balance, amount: Amount(value: 15, currency: "USD"))])
        #expect(try await openRouter(#"{"usage_monthly":0}"#) ==
            [Meter(window: .monthly, amount: Amount(value: 0, currency: "USD", isUsed: true))])
        #expect(await failure { _ = try await openRouter(#"{"budgets":[]}"#) } == .unreadable)
        #expect(await failure { _ = try await openRouter("{}", status: 401) } == .signIn)
    }

    @Test func openRouterReportsTheTightestLifetimeBalanceOnlyWithoutARecurringBudget() async throws {
        let effective = #"{"reset_interval":null,"limit_usd":10,"remaining_usd":3}"#
        let budgets = #"{"reset_interval":null,"limit_usd":5,"remaining_usd":-2},{"limit_usd":5,"remaining_usd":-9}"#
        func balance(_ value: Double) -> [Meter] { [Meter(window: .balance, amount: Amount(value: value, currency: "USD"))] }
        #expect(try await openRouter(#"{"effective_budget":\#(effective),"usage_monthly":42}"#) == balance(3))
        #expect(try await openRouter(#"{"budgets":[\#(budgets)],"effective_budget":\#(effective),"usage_monthly":42}"#) == balance(-2))
        #expect(try await openRouter(#"{"limit":5,"limit_remaining":-2,"limit_reset":null}"#) == balance(-2))
        #expect(try await openRouter(
            #"{"budgets":[\#(budgets),{"reset_interval":"weekly","limit_usd":10,"spend_usd":3}],"effective_budget":\#(effective)}"#
        ) == [Meter(window: .weekly, percent: 30, amount: Amount(value: 3, currency: "USD", isUsed: true))])
    }

    @Test func openRouterReportsZeroDollarCapsAsExhausted() async throws {
        func exhausted(_ window: UsageWindow, _ value: Double) -> [Meter] {
            [Meter(window: window, percent: 100, amount: Amount(value: value, currency: "USD", isUsed: true))]
        }
        #expect(try await openRouter(#"{"effective_budget":{"reset_interval":"daily","limit_usd":0,"spend_usd":4}}"#) ==
            exhausted(.daily, 4))
        #expect(try await openRouter(#"{"budgets":[{"reset_interval":"monthly","limit_usd":0}]}"#) == exhausted(.monthly, 0))
        #expect(try await openRouter(#"{"limit":0,"limit_reset":"daily"}"#) == exhausted(.daily, 0))
        let balance = [Meter(window: .balance, amount: Amount(value: 0, currency: "USD"))]
        #expect(try await openRouter(#"{"budgets":[{"reset_interval":null,"limit_usd":0,"remaining_usd":-3}]}"#) == balance)
        #expect(try await openRouter(#"{"limit":0,"limit_reset":null,"limit_remaining":10}"#) == balance)
        #expect(await failure { _ = try await openRouter(#"{"limit":-1,"limit_reset":null,"limit_remaining":0}"#) } == .unreadable)
    }

    @Test func openRouterReportsTheResetWindowsSpendAgainstAZeroDollarKeyLimit() async throws {
        let usage = #""usage_daily":1,"usage_weekly":2,"usage_monthly":3,"usage":9"#
        let byok = #""byok_usage_daily":10,"byok_usage_weekly":20,"byok_usage_monthly":30"#
        let windows: [(String, UsageWindow, Double)] = [("daily", .daily, 1), ("weekly", .weekly, 2), ("monthly", .monthly, 3)]
        for (name, window, spend) in windows {
            func exhausted(_ value: Double) -> [Meter] {
                [Meter(window: window, percent: 100, amount: Amount(value: value, currency: "USD", isUsed: true))]
            }
            let key = #""limit":0,"limit_reset":"\#(name)""#
            #expect(try await openRouter(#"{\#(key),"limit_remaining":0,\#(usage),\#(byok)}"#) == exhausted(spend))
            #expect(try await openRouter(#"{\#(key),\#(usage)}"#) == exhausted(spend))
            #expect(try await openRouter(#"{\#(key),"limit_remaining":0,"include_byok_in_limit":true,\#(usage),\#(byok)}"#) ==
                exhausted(spend * 11))
            #expect(try await openRouter(#"{\#(key),"limit_remaining":-4,\#(usage)}"#) == exhausted(4))
            #expect(try await openRouter(#"{\#(key),"limit_remaining":0}"#) == exhausted(0))
        }
    }

    // OpenCode Go: https://opencode.ai/docs/go/

    @Test func openCodeGoReportsItsThreeWindows() async throws {
        let report = try await read(OpenCodeGo.fetch, ["/inference/go/v1/usage": """
            {"usage":{"rolling":{"status":"ok","percent":30,"resetsAt":"2026-11-21T15:00:00.000Z"},
            "weekly":{"status":"rate-limited","percent":100,"resetsAt":"2026-11-23T00:00:00.000Z"},
            "monthly":{"status":"ok","percent":50,"resetsAt":"2026-12-01T00:00:00.000Z"}}}
            """])
        #expect(report.meters == [
            Meter(window: .fiveHour, percent: 30, resetsAt: date("2026-11-21T15:00:00Z")),
            Meter(window: .weekly, percent: 100, resetsAt: date("2026-11-23T00:00:00Z")),
            Meter(window: .monthly, percent: 50, resetsAt: date("2026-12-01T00:00:00Z")),
        ])
    }

    @Test func openCodeGoShowsOnlyTheWindowsItGot() async throws {
        let report = try await read(OpenCodeGo.fetch, ["usage": #"{"usage":{"weekly":{"status":"ok","percent":7,"resetsAt":"soon"}}}"#])
        #expect(report.meters == [Meter(window: .weekly, percent: 7)])
    }

    @Test(arguments: [#"{"usage":{}}"#, #"{"usage":{"weekly":{"status":"ok"}}}"#, "{}", "[]", "<html>", ""])
    func anAnswerWithoutUsableFiguresIsUnreadableNeverZero(body: String) async {
        #expect(await failure { _ = try await read(OpenCodeGo.fetch, ["usage": body]) } == .unreadable)
    }

    @Test(arguments: [
        (401, UsageError.signIn), (403, .noAccess), (404, .noAccess), (429, .rateLimited), (302, .unavailable), (503, .unavailable),
    ])
    func httpStatusesBecomeErrorsTheUserCanActOn(status: Int, error: UsageError) async {
        #expect(await failure { _ = try await read(OpenCodeGo.fetch, ["usage": "{}"], status: status) } == error)
    }

    @Test(arguments: ["", "sk-abc\ndef", "sk-abc…", "Bearer sk-abc"])
    func keysWithInvalidCharactersNeverReachTheNetwork(key: String) async {
        let calls = Box(0)
        let http = StubHttp { _, _, _ in
            calls.change { $0 += 1 }
            return HttpResult(200, "{}")
        }
        for adapter in [OpenCodeGo.fetch, Devin.fetch] {
            #expect(await failure { _ = try await adapter(UsageRequest(key: key, now: .now), http) } == .signIn)
        }
        #expect(calls.value == 0)
    }

    // DeepSeek: https://api-docs.deepseek.com/api/get-user-balance

    @Test func deepSeekReportsABalanceAndNoPercentage() async throws {
        let report = try await read(DeepSeek.fetch, ["/user/balance": """
            {"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"110.00","granted_balance":"10.00"}]}
            """])
        #expect(report.meters == [Meter(window: .balance, amount: Amount(value: 110, currency: "CNY"))])
    }

    @Test func deepSeekLeadsWithTheCurrencyThatHasMoney() async throws {
        let report = try await read(DeepSeek.fetch, ["balance": """
            {"balance_infos":[{"currency":"CNY","total_balance":"0.00"},{"currency":"USD","total_balance":"4.20"}]}
            """])
        #expect(report.meters.map(\.amount?.currency) == ["USD", "CNY"])
    }

    // Z.ai: recorded answers in ai-usagebar and CodexBar

    @Test func zaiTellsItsWindowsApartByUnitWhateverTheirOrder() async throws {
        let report = try await read(Zai.fetch, ["/quota/limit": """
            {"code":200,"success":true,"data":{"level":"pro","limits":[
            {"type":"TIME_LIMIT","unit":5,"number":1,"usage":1000,"percentage":22,"nextResetTime":1779964969979},
            {"type":"TOKENS_LIMIT","unit":6,"number":1,"percentage":9,"nextResetTime":1779792169974},
            {"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":25}]}}
            """])
        #expect(report.meters == [
            Meter(window: .fiveHour, percent: 25),
            Meter(window: .weekly, percent: 9, resetsAt: Date(timeIntervalSince1970: 1_779_792_169.974)),
            Meter(window: .monthly, percent: 22, resetsAt: Date(timeIntervalSince1970: 1_779_964_969.979), toolsOnly: true),
        ])
    }

    @Test func zaiLeavesOutWhatItDoesNotKnow() async throws {
        let report = try await read(Zai.fetch, ["limit": """
            {"code":200,"success":true,"data":{"limits":[
            {"type":"CREDIT_LIMIT","unit":3,"number":5,"percentage":5},{"type":"CREDIT_LIMIT","unit":1,"number":1,"percentage":12},
            {"type":"CREDIT_LIMIT","unit":3,"number":9,"percentage":80},{"type":"SOMETHING_NEW","unit":6,"number":1,"percentage":99}]}}
            """])
        #expect(report.meters.map(\.window) == [.fiveHour, .daily])
    }

    @Test(arguments: [
        (#"{"code":401,"msg":"token expired or incorrect","success":false}"#, UsageError.signIn),
        (#"{"code":1001,"success":false}"#, .signIn), (#"{"code":1302,"success":false}"#, .rateLimited),
        (#"{"code":500,"success":false}"#, .unavailable), (#"{"code":200,"success":true,"data":{"limits":[]}}"#, .noAccess),
    ])
    func zaiFailuresInsideAnHttp200AreRecognised(body: String, error: UsageError) async {
        #expect(await failure { _ = try await read(Zai.fetch, ["limit": body]) } == error)
    }

    // Command Code: recorded answers in ai-usagebar and CodexBar

    private let commandCode = [
        "/billing/credits": """
            {"credits":{"monthlyCredits":42,"monthlyCreditsGranted":70},"windowLimits":{"limited":true,
            "fiveHour":{"used":3.5,"cap":14,"resetAt":1787860800000},"weekly":{"used":10.5,"cap":35,"resetAt":1788307200000}}}
            """,
        "/billing/subscriptions": #"{"success":true,"data":{"currentPeriodEnd":"2026-09-19T16:39:05.000Z"}}"#,
    ]

    @Test func commandCodeTurnsDollarsOfACapIntoPercentages() async throws {
        let answers = commandCode.merging(["/whoami": #"{"org":null,"user":{"id":"user_example"}}"#]) { $1 }
        let report = try await read(CommandCode.fetch, answers)
        #expect(report.meters == [
            Meter(window: .fiveHour, percent: 25, resetsAt: Date(timeIntervalSince1970: 1_787_860_800)),
            Meter(window: .weekly, percent: 30, resetsAt: Date(timeIntervalSince1970: 1_788_307_200)),
            Meter(window: .monthly, percent: 40, resetsAt: date("2026-09-19T16:39:05Z")),
        ])
        #expect(report.identity == "")
        #expect(!requested.value.contains { $0.contains("orgId") })
    }

    @Test func commandCodeScopesATeamMembersFiguresAndLooksTheTeamUpOnce() async throws {
        let answers = commandCode.merging(["/whoami": #"{"org":{"id":"org-42"}}"#]) { $1 }
        let first = try await read(CommandCode.fetch, answers)
        #expect(first.identity == "org-42")
        #expect(requested.value.contains { $0.hasSuffix("/billing/credits?orgId=org-42") })
        requested.value = []
        _ = try await read(CommandCode.fetch, answers, identity: first.identity)
        #expect(!requested.value.contains { $0.contains("whoami") })
    }

    @Test func withoutTheSizeOfTheGrantCommandCodeShowsTheMoneyLeft() async throws {
        let report = try await read(
            CommandCode.fetch,
            ["/billing/credits": #"{"credits":{"monthlyCredits":8.78},"windowLimits":{"weekly":{"used":1,"cap":4,"resetAt":0}}}"#],
            identity: ""
        )
        // The subscription call failed, which only costs the reset time.
        #expect(report.meters == [
            Meter(window: .weekly, percent: 25), Meter(window: .monthly, amount: Amount(value: 8.78, currency: "USD")),
        ])
    }

    // Copilot: https://docs.github.com/en/rest/billing/usage

    private func credits(_ quantities: Int...) -> [String: String] {
        let items = quantities.map { #"{"unitType":"ai-credits","grossQuantity":\#($0),"netQuantity":\#($0)}"# }
        return ["/ai_credit/usage": #"{"usageItems":[\#(items.joined(separator: ","))]}"#]
    }

    @Test func copilotAddsUpThisMonthAndResetsOnTheFirstInUtc() async throws {
        let answers = credits(100, 250).merging(["api.github.com/user": #"{"login":"mona-lisa"}"#]) { $1 }
        // The more specific address has to win, whatever the dictionary's order.
        let http = StubHttp { [requested] url, _, _ in
            requested.change { $0.append(url) }
            return HttpResult(200, answers[url.contains("ai_credit") ? "/ai_credit/usage" : "api.github.com/user"]!)
        }
        let report = try await Copilot.fetch(UsageRequest(key: "secret", now: date("2026-12-31T23:30:00Z")), http)
        #expect(report == UsageReport(
            meters: [Meter(window: .monthly, amount: Amount(value: 350, isUsed: true), resetsAt: date("2027-01-01T00:00:00Z"))],
            identity: "mona-lisa"
        ))
        #expect(requested.value.last == "https://api.github.com/users/mona-lisa/settings/billing/ai_credit/usage?year=2026&month=12")
    }

    @Test func copilotHasAPercentageOnlyWithTheUsersOwnAllowance() async throws {
        #expect(try await read(Copilot.fetch, credits(350), identity: "monalisa").meters[0].percent == nil)
        #expect(try await read(Copilot.fetch, credits(350), identity: "monalisa", allowance: 7000).meters[0].percent == 5)
        // Paid extra use goes past the allowance and is not cut off.
        #expect(try await read(Copilot.fetch, credits(1800), identity: "monalisa", allowance: 1500).meters[0].percent == 120)
        #expect(try await read(Copilot.fetch, credits(), identity: "monalisa").meters[0].amount?.value == 0)
    }

    // Devin: answers in tokscale and ai-usagebar

    private func devin(_ planStatus: String, status: Int = 200) async throws -> [Meter] {
        try await read(Devin.fetch, ["/GetUserStatus": #"{"userStatus":{"planStatus":\#(planStatus)}}"#], status: status).meters
    }

    private let devinResets = #""dailyQuotaResetAtUnix":"1798012800","weeklyQuotaResetAtUnix":"1798358400""#
    private let daily = date("2026-12-23T08:00:00Z")
    private let weekly = date("2026-12-27T08:00:00Z")

    @Test func devinTurnsWhatRemainsIntoWhatIsUsedAndSaysWhoAsks() async throws {
        let meters = try await devin("""
            {"planInfo":{"billingStrategy":"BILLING_STRATEGY_QUOTA"},"dailyQuotaRemainingPercent":72,
            "weeklyQuotaRemainingPercent":86,\(devinResets),"overageBalanceMicros":"12500000"}
            """)
        #expect(meters == [
            Meter(window: .daily, percent: 28, resetsAt: daily), Meter(window: .weekly, percent: 14, resetsAt: weekly),
            Meter(window: .balance, amount: Amount(value: 12.5, currency: "USD")),
        ])
        let body = try #require(posted.value.first)
        #expect(body.contains(#""apiKey":"secret""#))
        #expect(body.contains(#""ideName":"ai-glances""#))
    }

    @Test func devinLeavesOutAZeroSoAResetWithoutAFigureIsAUsedUpQuota() async throws {
        #expect(try await devin(#"{"weeklyQuotaRemainingPercent":50,\#(devinResets)}"#) == [
            Meter(window: .daily, percent: 100, resetsAt: daily), Meter(window: .weekly, percent: 50, resetsAt: weekly),
        ])
    }

    @Test func devinPlansWithoutADailyLimitOrWithOnlyCredits() async throws {
        let max = #"{"planInfo":{"hideDailyQuota":true},"dailyQuotaRemainingPercent":100,"weeklyQuotaRemainingPercent":85,\#(devinResets)}"#
        #expect(try await devin(max) == [Meter(window: .weekly, percent: 15, resetsAt: weekly)])
        let teams = #"{"planInfo":{"billingStrategy":"BILLING_STRATEGY_OTHER"},\#(devinResets),"overageBalanceMicros":"80000000"}"#
        #expect(try await devin(teams) == [Meter(window: .balance, amount: Amount(value: 80, currency: "USD"))])
    }

    @Test func devinWithoutUsableFiguresIsNeverZero() async {
        #expect(await failure { _ = try await devin(#"{"planInfo":{"planName":"Enterprise"}}"#) } == .noAccess)
        #expect(await failure { _ = try await devin(#"{"dailyQuotaRemainingPercent":"NaN"}"#) } == .unreadable)
        #expect(await failure { _ = try await read(Devin.fetch, ["GetUserStatus": "{}"]) } == .unreadable)
        #expect(await failure { _ = try await devin("{}", status: 401) } == .signIn)
    }

    // Capy: https://docs.capy.ai/api-reference/usage/get-usage-balance

    private let machines = #"{"feature":"machine_minutes","granted":6000,"used":1500,"resetsAt":"2027-01-03T00:00:00.000Z"}"#
    private let reviews = #"{"feature":"review_credits","granted":250,"used":25,"resetsAt":null}"#

    private func capy(_ figures: String, _ included: String...) async throws -> [Meter] {
        try await read(Capy.fetch, ["/api/v1/usage/balance": #"{"currency":"USD",\#(figures),"included":[\#(included.joined(separator: ","))]}"#]).meters
    }

    private let capyCredits = #""grantedDollars":200,"usedDollars":50,"remainingDollars":150,"unlimited":false,"resetsAt":"2027-01-03T00:00:00.000Z""#

    @Test func capyReportsCreditsWhatThePlanIncludesAndTheBalance() async throws {
        let reset = date("2027-01-03T00:00:00Z")
        let meters = try await capy(capyCredits, machines, reviews, #"{"feature":"something_new","granted":1,"used":1}"#)
        #expect(meters == [
            Meter(window: .monthly, percent: 25, resetsAt: reset, scope: "Credits"),
            Meter(window: .monthly, percent: 25, resetsAt: reset, scope: "Machine time"),
            Meter(window: .monthly, percent: 10, scope: "Reviews"),
            Meter(window: .balance, amount: Amount(value: 150, currency: "USD")),
        ])
    }

    @Test func capyHasAPercentageOfCreditsOnlyWhenTheyReset() async throws {
        let noReset = #""grantedDollars":200,"usedDollars":202.5,"remainingDollars":-2.5,"resetsAt":null"#
        #expect(try await capy(noReset) == [Meter(window: .balance, amount: Amount(value: -2.5, currency: "USD"))])
        // The free plan has no credits, only reviews.
        #expect(try await capy(#""remainingDollars":null"#, reviews) == [Meter(window: .monthly, percent: 10, scope: "Reviews")])
    }

    @Test func capyWithoutUsableFiguresIsNeverZero() async {
        #expect(await failure { _ = try await capy(#""unlimited":true"#) } == .noAccess)
        #expect(await failure { _ = try await capy(capyCredits, machines.replacingOccurrences(of: "1500", with: "\"NaN\"")) } == .unreadable)
        #expect(await failure { _ = try await read(Capy.fetch, ["balance": #"{"unlimited":false,"included":[]}"#]) } == .unreadable)
    }

    // The list of providers

    @Test func keysOnlyGoToTheHostNamedInTheApp() async throws {
        let direct = ProviderInfo.all.filter { $0.adapter != nil }
        #expect(direct.count == 8)
        for info in direct {
            requested.value = []
            _ = try? await read(info.adapter!, ["api.github.com/user": #"{"login":"monalisa"}"#])
            #expect(!requested.value.isEmpty)
            for url in requested.value { #expect(url.hasPrefix("https://\(info.host)/")) }
        }
    }

    @Test func everyProviderIsDescribed() {
        #expect(ProviderInfo.all.map(\.id) == ProviderId.allCases)
        for info in ProviderInfo.all { #expect((info.route == .serverOnly) == (info.adapter == nil), "\(info.name)") }
    }
}
