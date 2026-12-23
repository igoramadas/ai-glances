package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import net.ramadas.aiglances.BuildConfig
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.isSendable
import net.ramadas.aiglances.data.postJson

/**
 * Unofficial: the key is a documented personal access token, but this address is only used by Devin's own CLI and
 * desktop app and is not in its docs. The documented consumption API is for Enterprise plans only. The answer's shape
 * was observed in tokscale and ai-usagebar, December 2026. Reading it starts no session and uses no quota.
 */
object Devin : UsageAdapter {
    private const val URL = "https://server.codeium.com/exa.seat_management_pb.SeatManagementService/GetUserStatus"
    private const val QUOTA = "BILLING_STRATEGY_QUOTA"

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        if (!request.key.isSendable) throw UsageException(UsageError.SIGN_IN)
        val status = http.postJson(URL, question(request.key)).obj("userStatus")?.obj("planStatus") ?: unreadable()
        val plan = status.obj("planInfo")
        val meters = buildList {
            if ((plan?.text("billingStrategy") ?: QUOTA) == QUOTA) {
                // Max has no daily limit, although the answer still has a figure for it.
                if (plan?.boolean("hideDailyQuota") != true) status.quota(UsageWindow.DAILY, "dailyQuota")?.let(::add)
                status.quota(UsageWindow.WEEKLY, "weeklyQuota")?.let(::add)
            }
            // Paid for on top of the plan, for use past the quota. Teams plans have only this.
            status.number("overageBalanceMicros")?.let {
                add(Meter(UsageWindow.BALANCE, amount = Amount(it / 1_000_000, "USD")))
            }
        }
        if (meters.isEmpty()) throw UsageException(UsageError.NO_ACCESS)
        return UsageReport(meters)
    }

    /** The request needs a client name and version. This says who really asks. */
    private fun question(key: String) = buildJsonObject {
        putJsonObject("metadata") {
            put("apiKey", key)
            put("ideName", "ai-glances")
            put("ideVersion", BuildConfig.VERSION_NAME)
            put("extensionName", "ai-glances")
            put("extensionVersion", BuildConfig.VERSION_NAME)
            put("locale", "en")
        }
    }

    /** The format leaves out a figure that is zero, so a reset time without one means that nothing remains. */
    private fun JsonObject.quota(window: UsageWindow, name: String): Meter? {
        val field = "${name}RemainingPercent"
        val resetsAt = number("${name}ResetAtUnix")?.takeIf { it > 0 }?.let { (it * 1000).toLong() }
        if (field !in this && resetsAt == null) return null
        val remaining = if (field in this) number(field) ?: unreadable() else 0.0
        return Meter(window, percent = (100 - remaining).coerceAtLeast(0.0), resetsAt = resetsAt)
    }
}
