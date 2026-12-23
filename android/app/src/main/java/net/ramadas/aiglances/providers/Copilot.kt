package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

/**
 * Official: https://docs.github.com/en/rest/billing/usage, with a fine-grained token that has the "Plan" read
 * permission. GitHub reports the AI credits used this month but not the plan's allowance, so there is a percentage
 * only when the user typed that in. Seats paid by an organisation are not included.
 */
object Copilot : UsageAdapter {
    private const val BASE = "https://api.github.com"
    private val HEADERS = mapOf("X-GitHub-Api-Version" to "2026-03-10")

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        val login = request.identity
            ?: http.getJson("$BASE/user", request.key, HEADERS).text("login")
            ?: unreadable()
        // GitHub counts in UTC months. Asking for the month explicitly keeps the figure and its reset in step.
        val month = YearMonth.from(Instant.ofEpochMilli(request.now).atZone(ZoneOffset.UTC))
        val url = "$BASE/users/$login/settings/billing/ai_credit/usage?year=${month.year}&month=${month.monthValue}"
        val items = http.getJson(url, request.key, HEADERS).array("usageItems") ?: unreadable()
        val used = items.filterIsInstance<JsonObject>()
            .filter { it.text("unitType").equals("ai-credits", ignoreCase = true) }
            .sumOf { it.number("grossQuantity") ?: unreadable() }
        return UsageReport(
            meters = listOf(
                Meter(
                    UsageWindow.MONTHLY,
                    percent = request.monthlyAllowance?.takeIf { it > 0 }?.let { used / it * 100 },
                    amount = Amount(used, isUsed = true),
                    resetsAt = month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                ),
            ),
            identity = login,
        )
    }
}
