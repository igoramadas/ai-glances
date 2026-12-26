package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson

/** Official: https://openrouter.ai/docs/api/api-reference/api-keys/get-current-key. */
object OpenRouter : UsageAdapter {
    private val windows = mapOf("daily" to UsageWindow.DAILY, "weekly" to UsageWindow.WEEKLY, "monthly" to UsageWindow.MONTHLY)

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        val data = http.getJson("https://openrouter.ai/api/v1/key", request.key).obj("data") ?: unreadable()
        val rawBudgets = data.array("budgets").orEmpty().filterIsInstance<JsonObject>()
        val effective = data.obj("effective_budget")
        val budgets = rawBudgets.mapNotNull(::budget).ifEmpty { listOfNotNull(effective?.let(::budget)) }
        val meters = windows.values.mapNotNull { window ->
            budgets.filter { it.meter.window == window }
                .minWithOrNull(compareByDescending<Budget> { it.meter.percent }.thenBy { it.remaining })?.meter
        }
        if (meters.isNotEmpty()) return UsageReport(meters)

        val lifetime = (rawBudgets + listOfNotNull(effective)).mapNotNull(::lifetimeRemaining).minOrNull()
        if (lifetime != null) return UsageReport(listOf(Meter(UsageWindow.BALANCE, amount = Amount(lifetime, "USD"))))

        val cap = data.number("limit")
        val remaining = if (cap == 0.0) 0.0 else data.number("limit_remaining")
        if (cap != null && cap >= 0 && remaining != null) {
            if (data["limit_reset"] == JsonNull) {
                return UsageReport(listOf(Meter(UsageWindow.BALANCE, amount = Amount(remaining, "USD"))))
            }
            val window = windows[data.text("limit_reset")]
            val spend = if (cap == 0.0) zeroCapSpend(data) else cap - remaining
            if (window != null) used(window, cap, spend)?.let { return UsageReport(listOf(it)) }
        }
        val monthly = data.number("usage_monthly") ?: unreadable()
        return UsageReport(listOf(Meter(UsageWindow.MONTHLY, amount = Amount(monthly, "USD", isUsed = true))))
    }

    private data class Budget(val meter: Meter, val remaining: Double)

    /** Spend against a $0 key limit. The documented limit_remaining stops at 0, so it comes from the reset window's usage. */
    private fun zeroCapSpend(data: JsonObject): Double {
        val remaining = data.number("limit_remaining") ?: 0.0
        if (remaining < 0) return -remaining
        val window = data.text("limit_reset")
        val byok = if (data.boolean("include_byok_in_limit") == true) data.number("byok_usage_$window") else null
        return (data.number("usage_$window") ?: 0.0) + (byok ?: 0.0)
    }

    private fun lifetimeRemaining(raw: JsonObject): Double? {
        val cap = raw.number("limit_usd") ?: return null
        if (raw["reset_interval"] != JsonNull || cap < 0) return null
        return if (cap == 0.0) 0.0 else raw.number("remaining_usd")
    }

    private fun budget(raw: JsonObject): Budget? {
        val window = windows[raw.text("reset_interval")] ?: return null
        val cap = raw.number("limit_usd") ?: return null
        val spend = raw.number("spend_usd") ?: if (cap == 0.0) 0.0 else return null
        val meter = used(window, cap, spend, raw["resets_at"].asInstant()) ?: return null
        return Budget(meter, raw.number("remaining_usd") ?: cap - spend)
    }

    private fun used(window: UsageWindow, cap: Double, spend: Double, resetsAt: Long? = null): Meter? {
        if (cap < 0) return null
        val percent = if (cap == 0.0) 100.0 else (spend / cap * 100).takeIf { it.isFinite() } ?: return null
        return Meter(window, percent, Amount(spend, "USD", isUsed = true), resetsAt)
    }
}
