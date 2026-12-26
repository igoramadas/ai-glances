package net.ramadas.aiglances.refresh

import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.providers.ServerReading
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * Stands in for a companion server while "demo" is its address: made-up figures, without any request. They start near
 * those of the real server's own demo, and every refresh moves them on: limits fill up until they reset, balances fall.
 */
object DemoServer {
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val TOP_UP = 20.0

    private val LENGTHS = mapOf(
        UsageWindow.FIVE_HOUR to 5 * HOUR, UsageWindow.DAILY to 24 * HOUR,
        UsageWindow.WEEKLY to 7 * 24 * HOUR, UsageWindow.MONTHLY to 30 * 24 * HOUR,
    )

    /** Where a limit starts, give or take [spread]. [allowance] is what 100% stands for, when the provider says so. */
    private class Limit(
        val window: UsageWindow,
        val percent: Int,
        val hoursLeft: Double,
        val scope: String? = null,
        val allowance: Amount? = null,
        val spread: Int = 8,
    )

    private val LIMITS = mapOf(
        ProviderId.CLAUDE to listOf(Limit(UsageWindow.FIVE_HOUR, 42, 2.2), Limit(UsageWindow.WEEKLY, 68, 72.0)),
        ProviderId.CHATGPT to listOf(Limit(UsageWindow.FIVE_HOUR, 87, 1.3, spread = 2), Limit(UsageWindow.WEEKLY, 34, 120.0)),
        ProviderId.ANTIGRAVITY to listOf(
            Limit(UsageWindow.FIVE_HOUR, 12, 3.4, "Gemini"), Limit(UsageWindow.WEEKLY, 23, 96.0, "Gemini"),
            Limit(UsageWindow.FIVE_HOUR, 35, 3.4, "Claude and GPT"), Limit(UsageWindow.WEEKLY, 61, 96.0, "Claude and GPT"),
        ),
        ProviderId.COPILOT to listOf(Limit(UsageWindow.MONTHLY, 96, 200.0, allowance = Amount(7000.0, isUsed = true), spread = 3)),
        ProviderId.OPENCODE_GO to listOf(
            Limit(UsageWindow.FIVE_HOUR, 18, 2.8), Limit(UsageWindow.WEEKLY, 51, 60.0), Limit(UsageWindow.MONTHLY, 44, 290.0),
        ),
        ProviderId.COMMAND_CODE to listOf(
            Limit(UsageWindow.FIVE_HOUR, 12, 3.3), Limit(UsageWindow.WEEKLY, 23, 96.0), Limit(UsageWindow.MONTHLY, 18, 456.0),
        ),
        ProviderId.DEEPSEEK to listOf(),
        ProviderId.ZAI to listOf(Limit(UsageWindow.FIVE_HOUR, 45, 4.2), Limit(UsageWindow.WEEKLY, 34, 120.0)),
        ProviderId.DEVIN to listOf(Limit(UsageWindow.DAILY, 73, 11.0), Limit(UsageWindow.WEEKLY, 41, 59.0)),
        ProviderId.CAPY to listOf(
            Limit(UsageWindow.MONTHLY, 36, 250.0, "Credits"), Limit(UsageWindow.MONTHLY, 58, 250.0, "Machine time"),
            Limit(UsageWindow.MONTHLY, 12, 250.0, "Reviews"),
        ),
        ProviderId.GROK to listOf(
            Limit(UsageWindow.WEEKLY, 57, 101.0),
            Limit(UsageWindow.MONTHLY, 24, 290.0, "Pay as you go", Amount(50.0, "USD", isUsed = true)),
        ),
        ProviderId.OPENROUTER to listOf(
            Limit(UsageWindow.DAILY, 40, 14.0, allowance = Amount(5.0, "USD", isUsed = true)),
            Limit(UsageWindow.WEEKLY, 54, 82.0, allowance = Amount(25.0, "USD", isUsed = true)),
            Limit(UsageWindow.MONTHLY, 63, 260.0, allowance = Amount(100.0, "USD", isUsed = true)),
        ),
    )

    private val BALANCES = mapOf(ProviderId.DEEPSEEK to 12.4, ProviderId.DEVIN to 18.5)

    /** What a refresh at [now] brings, after what the [previous] one did. */
    fun readings(previous: Map<ProviderId, UsageRecord>, now: Long, random: Random): Map<ProviderId, ServerReading> =
        LIMITS.mapValues { (id, limits) ->
            val record = previous[id]
            when {
                id != ProviderId.ZAI -> ServerReading(report(id, limits, record, now, random), now)
                // One provider shows what a problem looks like. Its last figures stay as they were.
                else -> ServerReading(
                    report(id, limits, null, now, random).takeIf { record?.report == null }, now - 2 * HOUR,
                    UsageError.ON_SERVER, "An example of a problem: the key on the server was rejected.",
                )
            }
        } + (ProviderId.META to ServerReading(
            null, error = UsageError.ON_SERVER, message = "An example of a provider that isn't set up.", isMissing = true,
        ))

    private fun report(id: ProviderId, limits: List<Limit>, record: UsageRecord?, now: Long, random: Random): UsageReport {
        val old = record?.report?.meters.orEmpty()
        val resets = mutableMapOf<UsageWindow, Long>()
        val meters = limits.mapIndexed { index, limit ->
            val length = LENGTHS.getValue(limit.window)
            val before = old.getOrNull(index)?.takeIf { it.window == limit.window }
            val reset = resets.getOrPut(limit.window) { reset(limit, length, before?.resetsAt, now, random) }
            val percent = percent(limit, length, before, reset, record?.attemptedAt ?: now, now, random).roundToInt().coerceIn(0, 100)
            Meter(limit.window, percent.toDouble(), limit.allowance?.run { copy(value = value * percent / 100) }, reset, scope = limit.scope)
        }
        val balance = when (id) {
            // Paid with the same credits as its first limit counts.
            ProviderId.CAPY -> 100 - meters.first().percent!!
            else -> BALANCES[id]?.let { start -> balance(start, old.lastOrNull()?.amount?.value, random) }
        } ?: return UsageReport(meters)
        return UsageReport(meters + Meter(UsageWindow.BALANCE, amount = Amount(balance, "USD")))
    }

    /** The end of the period that [now] is in. A provider's limits for the same window share it. */
    private fun reset(limit: Limit, length: Long, before: Long?, now: Long, random: Random): Long {
        val at = before ?: (now + (limit.hoursLeft * HOUR * random.nextDouble(0.9, 1.1)).toLong()).let { it - it % (10 * MINUTE) }
        // Also right after the clock was changed.
        return if (at in now + 1..now + length) at else at + (Math.floorDiv(now - at, length) + 1) * length
    }

    private fun percent(limit: Limit, length: Long, before: Meter?, reset: Long, last: Long, now: Long, random: Random): Double {
        // How full it is at its reset, when it goes on like it started.
        val end = min(100.0, limit.percent / (1 - limit.hoursLeft * HOUR / length))
        val old = before?.percent ?: return (limit.percent + random.nextInt(-limit.spread, limit.spread + 1)).toDouble()
        if (before.resetsAt != reset) return end * (length - (reset - now)) / length * random.nextDouble(0.6, 1.0)
        val step = when (limit.window) {
            UsageWindow.FIVE_HOUR -> random.nextInt(1, 4)
            UsageWindow.DAILY -> random.nextInt(0, 3)
            else -> random.nextInt(0, 2)
        }
        val passed = (now - last).coerceAtLeast(0).toDouble() / (reset - min(last, now))
        return old + step + (end - old).coerceAtLeast(0.0) * passed * random.nextDouble(0.5, 1.5)
    }

    private fun balance(start: Double, before: Double?, random: Random): Double {
        val value = if (before == null) start + random.nextDouble(-2.0, 2.0) else before - random.nextDouble(0.05, 0.6)
        return ((if (value < 1) value + TOP_UP else value) * 100).roundToLong() / 100.0
    }
}
