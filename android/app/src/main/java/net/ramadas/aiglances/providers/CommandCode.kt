package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson
import java.net.URLEncoder

/**
 * Unofficial: the key is the documented API key, but these billing routes are only used by Command Code's own CLI and
 * are not in its docs. Observed in CodexBar and ai-usagebar, December 2026.
 */
object CommandCode : UsageAdapter {
    private const val BASE = "https://api.commandcode.ai/alpha"

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        // Team members' figures are scoped to an organisation; a personal account has none ("").
        val org = request.identity ?: http.getJson("$BASE/whoami", request.key).obj("org")?.text("id").orEmpty()
        val query = if (org.isEmpty()) "" else "?orgId=" + URLEncoder.encode(org, "UTF-8")

        val root = http.getJson("$BASE/billing/credits$query", request.key)
        val credits = root.obj("credits")
        val limits = root.obj("windowLimits") ?: credits?.obj("windowLimits")
        val meters = buildList {
            limits?.obj("fiveHour")?.let { add(spendMeter(UsageWindow.FIVE_HOUR, it)) }
            limits?.obj("weekly")?.let { add(spendMeter(UsageWindow.WEEKLY, it)) }
            credits?.number("monthlyCredits")?.let { left ->
                add(monthlyMeter(left, credits.number("monthlyCreditsGranted"), periodEnd(request, http, query)))
            }
        }
        if (meters.isEmpty()) unreadable()
        return UsageReport(meters, identity = org)
    }

    /** The limits are in dollars: used out of a cap. */
    private fun spendMeter(window: UsageWindow, limit: JsonObject): Meter {
        val used = limit.number("used") ?: unreadable()
        val cap = limit.number("cap")?.takeIf { it > 0 } ?: unreadable()
        return Meter(window, percent = used / cap * 100, resetsAt = limit["resetAt"].asInstant())
    }

    /** Without the size of the grant there is no honest percentage, only what is left. */
    private fun monthlyMeter(left: Double, granted: Double?, resetsAt: Long?) =
        if (granted != null && granted > 0) {
            Meter(UsageWindow.MONTHLY, percent = ((granted - left) / granted * 100).coerceAtLeast(0.0), resetsAt = resetsAt)
        } else {
            Meter(UsageWindow.MONTHLY, amount = Amount(left, "USD"), resetsAt = resetsAt)
        }

    /** Only adds the reset time, so a failure here doesn't spoil the reading. */
    private suspend fun periodEnd(request: UsageRequest, http: Http, query: String): Long? = try {
        http.getJson("$BASE/billing/subscriptions$query", request.key).obj("data")?.get("currentPeriodEnd").asInstant()
    } catch (e: UsageException) {
        if (e.error == UsageError.SIGN_IN) throw e
        null
    }
}
