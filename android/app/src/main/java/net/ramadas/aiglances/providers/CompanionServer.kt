package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.getJson

/** What the server says about one provider. [report] can be older than [error]. */
data class ServerReading(
    val report: UsageReport?,
    val readAt: Long = 0,
    val error: UsageError? = null,
    val message: String? = null,
    /** The provider isn't set up on the server. */
    val isMissing: Boolean = false,
)

/** The companion server in this repository. Its answer is described in companion/README.md. */
object CompanionServer {
    private const val VERSION = 1.0
    private const val MAX_TEXT = 200

    private val IDS = mapOf(
        "claude" to ProviderId.CLAUDE,
        "chatgpt" to ProviderId.CHATGPT,
        "antigravity" to ProviderId.ANTIGRAVITY,
        "meta" to ProviderId.META,
        "copilot" to ProviderId.COPILOT,
        "opencode-go" to ProviderId.OPENCODE_GO,
        "command-code" to ProviderId.COMMAND_CODE,
        "deepseek" to ProviderId.DEEPSEEK,
        "zai" to ProviderId.ZAI,
        "devin" to ProviderId.DEVIN,
        "capy" to ProviderId.CAPY,
        "grok" to ProviderId.GROK,
        "openrouter" to ProviderId.OPENROUTER,
    )
    private val WINDOWS = mapOf(
        "5h" to UsageWindow.FIVE_HOUR,
        "daily" to UsageWindow.DAILY,
        "weekly" to UsageWindow.WEEKLY,
        "monthly" to UsageWindow.MONTHLY,
        "balance" to UsageWindow.BALANCE,
    )

    /**
     * One request for all providers. Those this version doesn't know are left out. With [isRelay], [url] is the relay and
     * [token] a relay code. The relay has no way to ask the computer for fresh figures.
     */
    suspend fun fetch(url: String, token: String, isRelay: Boolean, now: Long, http: Http, force: Boolean = false): Map<ProviderId, ServerReading> {
        val (root, age) = if (isRelay) {
            Relay.fetch(url, token, http)
        } else {
            http.getJson("$url/v1/usage${if (force) "?refresh=1" else ""}", token) to 0L
        }
        if (root.number("version") != VERSION) unreadable()
        val generatedAt = root["generatedAt"].asInstant() ?: unreadable()
        return (root.array("providers") ?: unreadable()).filterIsInstance<JsonObject>().mapNotNull { provider ->
            val id = IDS[provider.text("id")] ?: return@mapNotNull null
            // The server's clock may be off, so only the age of a reading counts.
            val readAt = provider["readAt"].asInstant()?.let { now - age * 1000 - (generatedAt - it).coerceAtLeast(0) }
            id to reading(provider, readAt)
        }.toMap()
    }

    private fun reading(provider: JsonObject, readAt: Long?): ServerReading {
        val meters = provider.array("limits").orEmpty().filterIsInstance<JsonObject>().mapNotNull(::meter)
        val report = if (readAt != null && meters.isNotEmpty()) UsageReport(meters) else null
        val error = provider.obj("error")
        val code = error?.text("code")
        return ServerReading(
            report = report,
            readAt = readAt ?: 0,
            error = when {
                error == null -> if (report == null) UsageError.UNREADABLE else null
                code == "sign_in" || code == "outdated" || code == "not_configured" -> UsageError.ON_SERVER
                code == "no_access" -> UsageError.NO_ACCESS
                code == "rate_limited" -> UsageError.RATE_LIMITED
                code == "unreadable" -> UsageError.UNREADABLE
                else -> UsageError.UNAVAILABLE
            },
            message = error?.text("message")?.take(MAX_TEXT),
            isMissing = code == "not_configured",
        )
    }

    private fun meter(limit: JsonObject): Meter? {
        val percent = limit.number("usedPercent")
        val amount = limit.obj("amount")?.let { amount ->
            val unit = amount.text("unit")
            Amount(amount.number("value") ?: return null, unit.takeIf { it != "credits" }, isUsed = amount.text("kind") == "used")
        }
        if (percent == null && amount == null) return null
        return Meter(
            window = WINDOWS[limit.text("window")] ?: return null,
            percent = percent,
            amount = amount,
            resetsAt = limit["resetsAt"].asInstant(),
            toolsOnly = limit.boolean("toolsOnly") == true,
            scope = limit.text("scope")?.take(MAX_TEXT),
        )
    }
}
