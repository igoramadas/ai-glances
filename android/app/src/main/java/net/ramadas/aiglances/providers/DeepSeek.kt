package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson

/**
 * Official: https://api-docs.deepseek.com/api/get-user-balance. DeepSeek is pay-as-you-go, so there are no usage
 * windows, only the money left.
 */
object DeepSeek : UsageAdapter {
    private const val URL = "https://api.deepseek.com/user/balance"

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        val balances = http.getJson(URL, request.key).array("balance_infos") ?: unreadable()
        val meters = balances.filterIsInstance<JsonObject>().map { balance ->
            Meter(
                UsageWindow.BALANCE,
                amount = Amount(
                    value = balance.number("total_balance") ?: unreadable(),
                    currency = balance.text("currency") ?: unreadable(),
                ),
            )
        }
        if (meters.isEmpty()) unreadable()
        // An account can hold two currencies; the one with money in it comes first.
        return UsageReport(meters.sortedByDescending { it.amount!!.value > 0 })
    }
}
