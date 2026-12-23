package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson

/**
 * Unofficial: the endpoint isn't in z.ai's API docs, but z.ai's own glm-plan-usage plugin for Claude Code calls it
 * with the same key (github.com/zai-org/zai-coding-plugins). It reads the quota without using any of it.
 */
object Zai : UsageAdapter {
    private const val URL = "https://api.z.ai/api/monitor/usage/quota/limit"
    private const val UNIT_DAY = 1
    private const val UNIT_HOUR = 3
    private const val UNIT_MONTH = 5
    private const val UNIT_WEEK = 6

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        val root = http.getJson(URL, request.key)
        if (root.boolean("success") != true) {
            // Failures come inside an HTTP 200. Codes: https://docs.z.ai/api-reference/api-code
            throw when (root.number("code")?.toInt()) {
                401, in 1000..1005 -> UsageException(UsageError.SIGN_IN)
                1302, 1305 -> UsageException(UsageError.RATE_LIMITED)
                403, 1220, 1309 -> UsageException(UsageError.NO_ACCESS)
                else -> UsageException(UsageError.UNAVAILABLE)
            }
        }
        val limits = root.obj("data")?.array("limits") ?: unreadable()
        val meters = limits.filterIsInstance<JsonObject>().mapNotNull(::meter).sortedBy { it.window }
        // A key without a coding plan gets an empty list.
        if (limits.isEmpty()) throw UsageException(UsageError.NO_ACCESS)
        if (meters.isEmpty()) unreadable()
        return UsageReport(meters)
    }

    /** Limits of a kind or length this version doesn't know are left out rather than mislabelled. */
    private fun meter(limit: JsonObject): Meter? {
        val unit = limit.number("unit")?.toInt()
        val count = limit.number("number")?.toInt()
        val toolsOnly = when (limit.text("type")) {
            "TOKENS_LIMIT", "CREDIT_LIMIT" -> false
            "TIME_LIMIT" -> true
            else -> return null
        }
        val window = when {
            unit == UNIT_HOUR && count == 5 -> UsageWindow.FIVE_HOUR
            unit == UNIT_DAY && count == 1 -> UsageWindow.DAILY
            unit == UNIT_WEEK && count == 1 -> UsageWindow.WEEKLY
            unit == UNIT_MONTH && count == 1 -> UsageWindow.MONTHLY
            else -> return null
        }
        return Meter(
            window,
            percent = limit.number("percentage") ?: unreadable(),
            resetsAt = limit["nextResetTime"].asInstant(),
            toolsOnly = toolsOnly,
        )
    }
}
