package net.ramadas.aiglances

import kotlinx.coroutines.runBlocking
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.providers.Capy
import net.ramadas.aiglances.providers.CommandCode
import net.ramadas.aiglances.providers.Copilot
import net.ramadas.aiglances.providers.DeepSeek
import net.ramadas.aiglances.providers.Devin
import net.ramadas.aiglances.providers.OpenCodeGo
import net.ramadas.aiglances.providers.OpenRouter
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.providers.Route
import net.ramadas.aiglances.providers.UsageAdapter
import net.ramadas.aiglances.providers.UsageRequest
import net.ramadas.aiglances.providers.Zai
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.time.Instant

/** Response shapes come from the providers' docs, or from recorded answers in open-source trackers where noted. */
class AdaptersTest {
    private val requested = mutableListOf<String>()
    private val posted = mutableListOf<String>()

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun UsageAdapter.read(
        vararg answers: Pair<String, String>,
        status: Int = 200,
        identity: String? = null,
        allowance: Int? = null,
        now: String = "2026-12-23T12:00:00Z",
    ): UsageReport = runBlocking {
        val http = Http { url, headers, body ->
            requested += url
            body?.let { posted += it }
            // A key goes in the header or in the body, never both.
            assertEquals(if (body == null) "Bearer secret" else null, headers["Authorization"])
            val answer = answers.firstOrNull { it.first in url }?.second
            if (answer == null) HttpResult(500, "") else HttpResult(status, answer)
        }
        fetch(UsageRequest("secret", millis(now), identity, allowance), http)
    }

    private fun failure(block: () -> Unit): UsageError = assertThrows(UsageException::class.java) { block() }.error

    private fun openRouter(data: String, status: Int = 200) =
        OpenRouter.read("https://openrouter.ai/api/v1/key" to """{"data":$data}""", status = status).meters

    @Test
    fun `openrouter keeps the tightest recurring budget per window`() {
        val meters = openRouter("""{"budgets":[
            {"reset_interval":"weekly","limit_usd":50,"spend_usd":10},
            {"reset_interval":"daily","limit_usd":20,"spend_usd":10,"remaining_usd":10},
            {"reset_interval":"daily","limit_usd":10,"spend_usd":5,"remaining_usd":5,"resets_at":"2026-12-24T00:00:00Z"},
            {"reset_interval":"monthly","limit_usd":100,"spend_usd":75},
            {"reset_interval":"weekly","limit_usd":10,"spend_usd":3},
            {"reset_interval":"weekly","limit_usd":0,"spend_usd":0},
            {"reset_interval":"never","limit_usd":5,"spend_usd":5}]}""")
        assertEquals(
            listOf(
                Meter(UsageWindow.DAILY, 50.0, Amount(5.0, "USD", isUsed = true), millis("2026-12-24T00:00:00Z")),
                Meter(UsageWindow.WEEKLY, 100.0, Amount(0.0, "USD", isUsed = true)),
                Meter(UsageWindow.MONTHLY, 75.0, Amount(75.0, "USD", isUsed = true)),
            ),
            meters,
        )
    }

    @Test
    fun `openrouter falls back to the effective budget key limit balance or monthly spend`() {
        assertEquals(listOf(Meter(UsageWindow.WEEKLY, 25.0, Amount(5.0, "USD", isUsed = true))),
            openRouter("""{"budgets":[],"effective_budget":{"reset_interval":"weekly","limit_usd":20,"spend_usd":5}}"""))
        assertEquals(listOf(Meter(UsageWindow.DAILY, 25.0, Amount(5.0, "USD", isUsed = true))),
            openRouter("""{"limit":20,"limit_remaining":15,"limit_reset":"daily"}"""))
        assertEquals(listOf(Meter(UsageWindow.BALANCE, amount = Amount(15.0, "USD"))),
            openRouter("""{"limit":20,"limit_remaining":15,"limit_reset":null}"""))
        assertEquals(listOf(Meter(UsageWindow.MONTHLY, amount = Amount(0.0, "USD", isUsed = true))),
            openRouter("""{"usage_monthly":0}"""))
        assertEquals(UsageError.UNREADABLE, failure { openRouter("""{"budgets":[]}""") })
        assertEquals(UsageError.SIGN_IN, failure { openRouter("{}", status = 401) })
    }

    @Test
    fun `openrouter reports the tightest lifetime balance only without a recurring budget`() {
        val effective = """{"reset_interval":null,"limit_usd":10,"remaining_usd":3}"""
        val budgets = """{"reset_interval":null,"limit_usd":5,"remaining_usd":-2},{"limit_usd":5,"remaining_usd":-9}"""
        fun balance(value: Double) = listOf(Meter(UsageWindow.BALANCE, amount = Amount(value, "USD")))
        assertEquals(balance(3.0), openRouter("""{"effective_budget":$effective,"usage_monthly":42}"""))
        assertEquals(balance(-2.0), openRouter("""{"budgets":[$budgets],"effective_budget":$effective,"usage_monthly":42}"""))
        assertEquals(balance(-2.0), openRouter("""{"limit":5,"limit_remaining":-2,"limit_reset":null}"""))
        assertEquals(listOf(Meter(UsageWindow.WEEKLY, 30.0, Amount(3.0, "USD", isUsed = true))),
            openRouter("""{"budgets":[$budgets,{"reset_interval":"weekly","limit_usd":10,"spend_usd":3}],"effective_budget":$effective}"""))
    }

    @Test
    fun `openrouter reports zero-dollar caps as exhausted`() {
        fun exhausted(window: UsageWindow, value: Double) = listOf(Meter(window, 100.0, Amount(value, "USD", isUsed = true)))
        assertEquals(exhausted(UsageWindow.DAILY, 4.0),
            openRouter("""{"effective_budget":{"reset_interval":"daily","limit_usd":0,"spend_usd":4}}"""))
        assertEquals(exhausted(UsageWindow.MONTHLY, 0.0),
            openRouter("""{"budgets":[{"reset_interval":"monthly","limit_usd":0}]}"""))
        assertEquals(exhausted(UsageWindow.DAILY, 0.0), openRouter("""{"limit":0,"limit_reset":"daily"}"""))
        val balance = listOf(Meter(UsageWindow.BALANCE, amount = Amount(0.0, "USD")))
        assertEquals(balance, openRouter("""{"budgets":[{"reset_interval":null,"limit_usd":0,"remaining_usd":-3}]}"""))
        assertEquals(balance, openRouter("""{"limit":0,"limit_reset":null,"limit_remaining":10}"""))
        assertEquals(UsageError.UNREADABLE, failure { openRouter("""{"limit":-1,"limit_reset":null,"limit_remaining":0}""") })
    }

    @Test
    fun `openrouter reports the reset window's spend against a zero-dollar key limit`() {
        val usage = """"usage_daily":1,"usage_weekly":2,"usage_monthly":3,"usage":9"""
        val byok = """"byok_usage_daily":10,"byok_usage_weekly":20,"byok_usage_monthly":30"""
        listOf(UsageWindow.DAILY to 1.0, UsageWindow.WEEKLY to 2.0, UsageWindow.MONTHLY to 3.0).forEach { (window, spend) ->
            fun exhausted(value: Double) = listOf(Meter(window, 100.0, Amount(value, "USD", isUsed = true)))
            val key = """"limit":0,"limit_reset":"${window.name.lowercase()}""""
            assertEquals(exhausted(spend), openRouter("""{$key,"limit_remaining":0,$usage,$byok}"""))
            assertEquals(exhausted(spend), openRouter("""{$key,$usage}"""))
            assertEquals(exhausted(spend * 11),
                openRouter("""{$key,"limit_remaining":0,"include_byok_in_limit":true,$usage,$byok}"""))
            assertEquals(exhausted(4.0), openRouter("""{$key,"limit_remaining":-4,$usage}"""))
            assertEquals(exhausted(0.0), openRouter("""{$key,"limit_remaining":0}"""))
        }
    }

    // OpenCode Go: https://opencode.ai/docs/go/

    @Test
    fun `opencode go reports its three windows`() {
        val report = OpenCodeGo.read(
            "/inference/go/v1/usage" to """{"usage":{
                "rolling": { "status": "ok", "percent": 30, "resetsAt": "2026-11-21T15:00:00.000Z" },
                "weekly": { "status": "rate-limited", "percent": 100, "resetsAt": "2026-11-23T00:00:00.000Z" },
                "monthly": { "status": "ok", "percent": 50, "resetsAt": "2026-12-01T00:00:00.000Z" }}}""",
        )
        assertEquals(
            listOf(
                Meter(UsageWindow.FIVE_HOUR, 30.0, resetsAt = millis("2026-11-21T15:00:00Z")),
                Meter(UsageWindow.WEEKLY, 100.0, resetsAt = millis("2026-11-23T00:00:00Z")),
                Meter(UsageWindow.MONTHLY, 50.0, resetsAt = millis("2026-12-01T00:00:00Z")),
            ),
            report.meters,
        )
    }

    @Test
    fun `opencode go shows only the windows it got`() {
        val report = OpenCodeGo.read("usage" to """{"usage":{"weekly":{"status":"ok","percent":7,"resetsAt":"soon"}}}""")
        assertEquals(listOf(Meter(UsageWindow.WEEKLY, 7.0)), report.meters)
    }

    @Test
    fun `an answer without usable figures is unreadable, never zero`() {
        listOf("""{"usage":{}}""", """{"usage":{"weekly":{"status":"ok"}}}""", "{}", "[]", "<html>").forEach { body ->
            assertEquals(body, UsageError.UNREADABLE, failure { OpenCodeGo.read("usage" to body) })
        }
    }

    @Test
    fun `http statuses become errors the user can act on`() {
        val expected = mapOf(
            401 to UsageError.SIGN_IN,
            403 to UsageError.NO_ACCESS,
            404 to UsageError.NO_ACCESS,
            429 to UsageError.RATE_LIMITED,
            302 to UsageError.UNAVAILABLE,
            503 to UsageError.UNAVAILABLE,
        )
        expected.forEach { (status, error) ->
            assertEquals(error, failure { OpenCodeGo.read("usage" to "{}", status = status) })
        }
    }

    @Test
    fun `keys with invalid header characters are rejected before reaching the network`() {
        var calls = 0
        val http = Http { _, _, _ -> calls++; HttpResult(200, "{}") }
        for (adapter in listOf(OpenCodeGo, Devin)) {
            listOf("", "sk-abc\ndef", "sk-abc…", "Bearer sk-abc").forEach { badKey ->
                assertEquals(
                    UsageError.SIGN_IN,
                    failure { runBlocking { adapter.fetch(UsageRequest(badKey, millis("2026-12-23T12:00:00Z")), http) } },
                )
            }
        }
        assertEquals(0, calls)
    }

    // DeepSeek: https://api-docs.deepseek.com/api/get-user-balance

    @Test
    fun `deepseek reports a balance and no percentage`() {
        val report = DeepSeek.read(
            "/user/balance" to """{"is_available": true, "balance_infos": [{"currency": "CNY",
                "total_balance": "110.00", "granted_balance": "10.00", "topped_up_balance": "100.00"}]}""",
        )
        assertEquals(listOf(Meter(UsageWindow.BALANCE, amount = Amount(110.0, "CNY"))), report.meters)
    }

    @Test
    fun `deepseek leads with the currency that has money`() {
        val report = DeepSeek.read(
            "balance" to """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"0.00"},
                {"currency":"USD","total_balance":"4.20"}]}""",
        )
        assertEquals(listOf("USD", "CNY"), report.meters.map { it.amount?.currency })
    }

    @Test
    fun `an empty deepseek balance is shown as zero money`() {
        val report = DeepSeek.read(
            "balance" to """{"is_available":false,"balance_infos":[{"currency":"USD","total_balance":"0.00"}]}""",
        )
        assertEquals(0.0, report.meters.single().amount!!.value, 0.0)
    }

    // Z.ai: recorded answers in ai-usagebar and CodexBar

    @Test
    fun `zai tells its windows apart by unit, whatever their order`() {
        val report = Zai.read(
            "/quota/limit" to """{"code":200,"msg":"Operation successful","success":true,"data":{"level":"pro","limits":[
                {"type":"TIME_LIMIT","unit":5,"number":1,"usage":1000,"currentValue":224,"remaining":776,"percentage":22,
                 "nextResetTime":1779964969979,"usageDetails":[{"modelCode":"search-prime","usage":210}]},
                {"type":"TOKENS_LIMIT","unit":6,"number":1,"percentage":9,"nextResetTime":1779792169974},
                {"type":"TOKENS_LIMIT","unit":3,"number":5,"percentage":25}]}}""",
        )
        assertEquals(
            listOf(
                Meter(UsageWindow.FIVE_HOUR, 25.0),
                Meter(UsageWindow.WEEKLY, 9.0, resetsAt = 1779792169974),
                Meter(UsageWindow.MONTHLY, 22.0, resetsAt = 1779964969979, toolsOnly = true),
            ),
            report.meters,
        )
    }

    @Test
    fun `zai credit plans use the same windows, and unknown ones are left out`() {
        val report = Zai.read(
            "limit" to """{"code":200,"success":true,"data":{"level":"lite","limits":[
                {"type":"CREDIT_LIMIT","unit":3,"number":5,"usage":2000,"currentValue":100,"percentage":5,"nextResetTime":1786073946574},
                {"type":"CREDIT_LIMIT","unit":1,"number":1,"percentage":12},
                {"type":"CREDIT_LIMIT","unit":3,"number":9,"percentage":80},
                {"type":"SOMETHING_NEW","unit":6,"number":1,"percentage":99}]}}""",
        )
        assertEquals(listOf(UsageWindow.FIVE_HOUR, UsageWindow.DAILY), report.meters.map { it.window })
    }

    @Test
    fun `zai failures inside an http 200 are recognised`() {
        // Both answers seen from the live server on 2026-12-23.
        assertEquals(
            UsageError.SIGN_IN,
            failure { Zai.read("limit" to """{"code":401,"msg":"token expired or incorrect","success":false}""") },
        )
        assertEquals(
            UsageError.SIGN_IN,
            failure { Zai.read("limit" to """{"code":1001,"msg":"Authentication parameter not received","success":false}""") },
        )
        assertEquals(UsageError.UNAVAILABLE, failure { Zai.read("limit" to """{"code":500,"success":false}""") })
        assertEquals(
            UsageError.NO_ACCESS,
            failure { Zai.read("limit" to """{"code":200,"success":true,"data":{"limits":[]}}""") },
        )
    }

    // Command Code: recorded answers in ai-usagebar and CodexBar

    private val creditsAnswer = """{"credits":{"belowThreshold":false,"creditThreshold":0,"monthlyCredits":42,
        "monthlyCreditsGranted":70,"purchasedCredits":0,"freeCredits":0},
        "windowLimits":{"limited":true,"exceeded":null,
        "fiveHour":{"used":3.5,"cap":14,"exceeded":false,"resetAt":1787860800000},
        "weekly":{"used":10.5,"cap":35,"exceeded":false,"resetAt":1788307200000}}}"""
    private val subscriptionAnswer =
        """{"success":true,"data":{"planId":"individual-goat","currentPeriodEnd":"2026-09-19T16:39:05.000Z"}}"""

    @Test
    fun `command code turns dollars of a cap into percentages`() {
        val report = CommandCode.read(
            "/whoami" to """{"org":null,"user":{"id":"user_example"}}""",
            "/billing/credits" to creditsAnswer,
            "/billing/subscriptions" to subscriptionAnswer,
        )
        assertEquals(
            listOf(
                Meter(UsageWindow.FIVE_HOUR, 25.0, resetsAt = 1787860800000),
                Meter(UsageWindow.WEEKLY, 30.0, resetsAt = 1788307200000),
                Meter(UsageWindow.MONTHLY, 40.0, resetsAt = millis("2026-09-19T16:39:05Z")),
            ),
            report.meters,
        )
        assertEquals("", report.identity)
        assertTrue(requested.none { "orgId" in it })
    }

    @Test
    fun `command code scopes a team member's figures and looks the team up once`() {
        val answers = arrayOf(
            "/whoami" to """{"org":{"id":"org-42"}}""",
            "/billing/credits" to creditsAnswer,
            "/billing/subscriptions" to subscriptionAnswer,
        )
        val first = CommandCode.read(*answers)
        assertEquals("org-42", first.identity)
        assertTrue(requested.any { it.endsWith("/billing/credits?orgId=org-42") })

        requested.clear()
        CommandCode.read(*answers, identity = first.identity)
        assertTrue(requested.none { "whoami" in it })
    }

    @Test
    fun `without the size of the grant command code shows the money left`() {
        val report = CommandCode.read(
            "/billing/credits" to """{"credits":{"monthlyCredits":8.78},"windowLimits":{"weekly":{"used":1,"cap":4,"resetAt":0}}}""",
            identity = "",
        )
        assertEquals(
            listOf(
                Meter(UsageWindow.WEEKLY, 25.0),
                // The subscription call failed, which only costs the reset time.
                Meter(UsageWindow.MONTHLY, amount = Amount(8.78, "USD")),
            ),
            report.meters,
        )
    }

    // Copilot: https://docs.github.com/en/rest/billing/usage

    private val userAnswer = "api.github.com/user" to """{"login":"monalisa"}"""

    private fun creditItems(vararg quantities: Int) = "/ai_credit/usage" to quantities.joinToString(
        prefix = """{"timePeriod":{"year":2026},"user":"monalisa","usageItems":[""", postfix = "]}",
    ) {
        """{"product":"Copilot AI Credits","sku":"AI Credit","model":"GPT-5","unitType":"ai-credits","pricePerUnit":0.01,
        "grossQuantity":$it,"grossAmount":1.0,"discountQuantity":0,"discountAmount":0.0,"netQuantity":$it,"netAmount":1.0}"""
    }

    @Test
    fun `copilot adds up this month's credits and resets on the first in utc`() {
        val report = Copilot.read(creditItems(100, 250), userAnswer)
        assertEquals(
            Meter(
                UsageWindow.MONTHLY,
                amount = Amount(350.0, isUsed = true),
                resetsAt = millis("2027-01-01T00:00:00Z"),
            ),
            report.meters.single(),
        )
        assertEquals("monalisa", report.identity)
        assertEquals(
            "https://api.github.com/users/monalisa/settings/billing/ai_credit/usage?year=2026&month=12",
            requested.last(),
        )
    }

    @Test
    fun `copilot has a percentage only with the user's own allowance`() {
        assertNull(Copilot.read(creditItems(350), identity = "monalisa").meters.single().percent)
        val meter = Copilot.read(creditItems(350), identity = "monalisa", allowance = 7_000).meters.single()
        assertEquals(5.0, meter.percent!!, 0.0)
        // Paid extra use goes past the allowance and is not cut off.
        val over = Copilot.read(creditItems(1_800), identity = "monalisa", allowance = 1_500).meters.single()
        assertEquals(120.0, over.percent!!, 0.0)
    }

    @Test
    fun `a month without copilot use is zero credits`() {
        assertEquals(0.0, Copilot.read(creditItems(), identity = "monalisa").meters.single().amount!!.value, 0.0)
    }

    // Devin: answers in tokscale and ai-usagebar

    private fun devin(planStatus: String, status: Int = 200) =
        Devin.read("/GetUserStatus" to """{"userStatus":{"email":"someone@example.com","planStatus":$planStatus}}""", status = status).meters

    private val devinResets = """"dailyQuotaResetAtUnix":"1798012800","weeklyQuotaResetAtUnix":"1798358400""""
    private val daily = millis("2026-12-23T08:00:00Z")
    private val weekly = millis("2026-12-27T08:00:00Z")

    @Test
    fun `devin turns what remains into what is used, and says who asks`() {
        val meters = devin(
            """{"planInfo":{"planName":"Pro","billingStrategy":"BILLING_STRATEGY_QUOTA"},"dailyQuotaRemainingPercent":72,
                "weeklyQuotaRemainingPercent":86,$devinResets,"overageBalanceMicros":"12500000"}""",
        )
        assertEquals(
            listOf(
                Meter(UsageWindow.DAILY, 28.0, resetsAt = daily),
                Meter(UsageWindow.WEEKLY, 14.0, resetsAt = weekly),
                Meter(UsageWindow.BALANCE, amount = Amount(12.5, "USD")),
            ),
            meters,
        )
        assertTrue(""""apiKey":"secret"""" in posted.single())
        assertTrue(""""ideName":"ai-glances"""" in posted.single())
    }

    @Test
    fun `devin leaves out a zero, so a reset without a figure is a used up quota`() {
        assertEquals(
            listOf(Meter(UsageWindow.DAILY, 100.0, resetsAt = daily), Meter(UsageWindow.WEEKLY, 50.0, resetsAt = weekly)),
            devin("""{"weeklyQuotaRemainingPercent":50,$devinResets}"""),
        )
    }

    @Test
    fun `devin plans without a daily limit, or with only credits`() {
        assertEquals(
            listOf(Meter(UsageWindow.WEEKLY, 15.0, resetsAt = weekly)),
            devin("""{"planInfo":{"hideDailyQuota":true},"dailyQuotaRemainingPercent":100,"weeklyQuotaRemainingPercent":85,$devinResets}"""),
        )
        assertEquals(
            listOf(Meter(UsageWindow.BALANCE, amount = Amount(80.0, "USD"))),
            devin("""{"planInfo":{"billingStrategy":"BILLING_STRATEGY_OTHER"},$devinResets,"overageBalanceMicros":"80000000"}"""),
        )
    }

    @Test
    fun `devin without usable figures is never zero`() {
        assertEquals(UsageError.NO_ACCESS, failure { devin("""{"planInfo":{"planName":"Enterprise"}}""") })
        assertEquals(UsageError.UNREADABLE, failure { devin("""{"dailyQuotaRemainingPercent":"NaN"}""") })
        assertEquals(UsageError.UNREADABLE, failure { Devin.read("GetUserStatus" to "{}") })
        assertEquals(UsageError.SIGN_IN, failure { devin("{}", status = 401) })
    }

    // Capy: https://docs.capy.ai/api-reference/usage/get-usage-balance

    private val capyReset = "2027-01-03T00:00:00.000Z"
    private val machines = """{"feature":"machine_minutes","unit":"minutes","granted":6000,"used":1500,"remaining":4500,"resetsAt":"$capyReset"}"""
    private val reviews = """{"feature":"review_credits","unit":"credits","granted":250,"used":25,"remaining":225,"resetsAt":null}"""

    private fun capy(granted: Number?, used: Number?, left: Number?, resetsAt: String?, vararg included: String, unlimited: Boolean = false) =
        Capy.read(
            "/api/v1/usage/balance" to """{"organization":{"id":"org_1","name":"Example"},"currency":"USD","grantedDollars":$granted,
                "usedDollars":$used,"remainingDollars":$left,"unlimited":$unlimited,"resetsAt":${resetsAt?.let { "\"$it\"" }},
                "included":[${included.joinToString()}]}""",
        ).meters

    @Test
    fun `capy reports credits, what the plan includes and the balance`() {
        val unknown = """{"feature":"something_new","unit":"things","granted":1,"used":1,"remaining":0,"resetsAt":null}"""
        assertEquals(
            listOf(
                Meter(UsageWindow.MONTHLY, 25.0, resetsAt = millis(capyReset), scope = "Credits"),
                Meter(UsageWindow.MONTHLY, 25.0, resetsAt = millis(capyReset), scope = "Machine time"),
                Meter(UsageWindow.MONTHLY, 10.0, scope = "Reviews"),
                Meter(UsageWindow.BALANCE, amount = Amount(150.0, "USD")),
            ),
            capy(200, 50, 150, capyReset, machines, reviews, unknown),
        )
    }

    @Test
    fun `capy has a percentage of credits only when they reset`() {
        assertEquals(listOf(Meter(UsageWindow.BALANCE, amount = Amount(-2.5, "USD"))), capy(200, 202.5, -2.5, null))
        // The free plan has no credits, only reviews.
        assertEquals(listOf(Meter(UsageWindow.MONTHLY, 10.0, scope = "Reviews")), capy(null, null, null, null, reviews))
    }

    @Test
    fun `capy without usable figures is never zero`() {
        assertEquals(UsageError.NO_ACCESS, failure { capy(null, null, null, null, unlimited = true) })
        assertEquals(UsageError.UNREADABLE, failure { capy(200, 50, 150, capyReset, machines.replace("1500", "\"NaN\"")) })
        assertEquals(UsageError.UNREADABLE, failure { Capy.read("balance" to """{"unlimited":false,"included":[]}""") })
        assertEquals(UsageError.NO_ACCESS, failure { Capy.read("balance" to """{"_tag":"capy/Forbidden"}""", status = 403) })
    }

    // The list of providers

    @Test
    fun `keys only go to the host named in the app`() {
        val adapters = Providers.all.filter { it.adapter != null }
        assertEquals(8, adapters.size)
        adapters.forEach { info ->
            requested.clear()
            runCatching { info.adapter!!.read("api.github.com/user" to """{"login":"monalisa"}""") }
            assertTrue(requested.isNotEmpty())
            requested.forEach {
                assertEquals("https", URI(it).scheme)
                assertEquals(info.host, URI(it).host)
            }
        }
    }

    @Test
    fun `providers without a permitted route have no adapter`() {
        Providers.all.forEach { assertEquals(it.name, it.route == Route.SERVER_ONLY, it.adapter == null) }
    }
}
