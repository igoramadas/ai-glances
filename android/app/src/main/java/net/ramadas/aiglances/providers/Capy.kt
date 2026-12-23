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

/**
 * Official: https://docs.capy.ai/api-reference/usage/get-usage-balance, with an API key that can reach the whole
 * organization. Credits are one balance in dollars, from the plan and from purchases. The answer doesn't tell the two
 * apart, so the percentage is of both.
 */
object Capy : UsageAdapter {
    private const val URL = "https://api.capy.ai/api/v1/usage/balance"

    /** The included allowances this version knows, by "feature". Named like on the companion server. */
    private val INCLUDED = mapOf("machine_minutes" to "Machine time", "review_credits" to "Reviews")

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        val root = http.getJson(URL, request.key)
        val included = root.array("included") ?: unreadable()
        if (root.boolean("unlimited") != true && "remainingDollars" !in root) unreadable()
        val meters = buildList {
            credits(root)?.let(::add)
            included.filterIsInstance<JsonObject>().mapNotNullTo(this, ::meter)
            root.number("remainingDollars")?.let {
                add(Meter(UsageWindow.BALANCE, amount = Amount(it, root.text("currency") ?: "USD")))
            }
        }
        if (meters.isEmpty()) throw UsageException(UsageError.NO_ACCESS)
        return UsageReport(meters)
    }

    /** Credits that never reset are only a balance, so there is no window for them. */
    private fun credits(root: JsonObject): Meter? {
        val granted = root.number("grantedDollars")?.takeIf { it > 0 } ?: return null
        val used = root.number("usedDollars") ?: return null
        val resetsAt = root["resetsAt"].asInstant() ?: return null
        return Meter(UsageWindow.MONTHLY, percent = used / granted * 100, resetsAt = resetsAt, scope = "Credits")
    }

    /** Capy says new kinds can appear. They are left out rather than mislabelled. */
    private fun meter(row: JsonObject): Meter? {
        val scope = INCLUDED[row.text("feature")] ?: return null
        val granted = row.number("granted") ?: unreadable()
        if (granted <= 0) return null
        val used = row.number("used") ?: unreadable()
        return Meter(UsageWindow.MONTHLY, percent = used / granted * 100, resetsAt = row["resetsAt"].asInstant(), scope = scope)
    }
}
