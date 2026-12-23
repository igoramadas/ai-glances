package net.ramadas.aiglances.providers

import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson

/** Official: the "Usage" section of https://opencode.ai/docs/go/ documents this endpoint for use in other clients. */
object OpenCodeGo : UsageAdapter {
    private const val URL = "https://opencode.ai/inference/go/v1/usage"
    private val WINDOWS = listOf(
        "rolling" to UsageWindow.FIVE_HOUR,
        "weekly" to UsageWindow.WEEKLY,
        "monthly" to UsageWindow.MONTHLY,
    )

    override suspend fun fetch(request: UsageRequest, http: Http): UsageReport {
        val usage = http.getJson(URL, request.key).obj("usage") ?: unreadable()
        val meters = WINDOWS.mapNotNull { (name, window) ->
            val meter = usage.obj(name) ?: return@mapNotNull null
            Meter(window, percent = meter.number("percent") ?: unreadable(), resetsAt = meter["resetsAt"].asInstant())
        }
        if (meters.isEmpty()) unreadable()
        return UsageReport(meters)
    }
}
