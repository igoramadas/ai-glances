package net.ramadas.aiglances.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.widget.ProviderContent
import net.ramadas.aiglances.widget.Status
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Currency
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** One number with one unit: minutes, from 1 hour on hours, and above 36 hours the nearest number of days. */
fun shortDuration(millis: Long): String {
    val minutes = (millis + 59_999) / 60_000
    return when {
        minutes < 60 -> "${minutes}m"
        minutes <= 36 * 60 -> "${minutes / 60}h"
        else -> "${(minutes + 12 * 60) / (24 * 60)}d"
    }
}

/** Texts shared by the app and the widgets. */
class Formats(private val context: Context, private val now: Long = System.currentTimeMillis()) {

    fun window(window: UsageWindow): String = context.getString(
        when (window) {
            UsageWindow.FIVE_HOUR -> R.string.window_five_hour
            UsageWindow.DAILY -> R.string.window_daily
            UsageWindow.WEEKLY -> R.string.window_weekly
            UsageWindow.MONTHLY -> R.string.window_monthly
            UsageWindow.BALANCE -> R.string.window_balance
        },
    )

    fun windowShort(window: UsageWindow): String = context.getString(
        when (window) {
            UsageWindow.FIVE_HOUR -> R.string.window_short_five_hour
            UsageWindow.DAILY -> R.string.window_short_daily
            UsageWindow.WEEKLY -> R.string.window_short_weekly
            UsageWindow.MONTHLY -> R.string.window_short_monthly
            UsageWindow.BALANCE -> R.string.window_short_balance
        },
    )

    /** "5-hour", or what an amount means: "Used this month". */
    fun label(meter: Meter): String = when {
        meter.toolsOnly -> context.getString(R.string.window_tools, window(meter.window))
        meter.scope != null -> context.getString(R.string.window_scoped, meter.scope, window(meter.window))
        meter.percent == null && meter.window == UsageWindow.MONTHLY ->
            context.getString(if (meter.amount?.isUsed == true) R.string.used_this_month else R.string.left_this_month)
        else -> window(meter.window)
    }

    /** "68%", "$12.40" or "1,240 cr". */
    fun value(meter: Meter): String = meter.percent?.let(::percent) ?: meter.amount?.let(::amount) ?: "–"

    fun percent(value: Double): String {
        // Rounding must not say "0%" when something was used, or "100%" when something is left.
        val whole = when {
            value > 0 && value < 1 -> 1.0
            value < 100 && value > 99 -> 99.0
            else -> value
        }
        return NumberFormat.getPercentInstance().format(whole / 100)
    }

    fun amount(amount: Amount): String {
        val code = amount.currency
            ?: return context.getString(R.string.credits, NumberFormat.getIntegerInstance().format(amount.value))
        val format = NumberFormat.getCurrencyInstance()
        runCatching { Currency.getInstance(code) }.onSuccess { format.currency = it }
        if (abs(amount.value) >= 1000) format.maximumFractionDigits = 0
        return format.format(amount.value)
    }

    /** "Resets 14:30", with the day when it isn't today. Null when unknown or already past. */
    fun reset(meter: Meter): String? =
        meter.resetsAt?.takeIf { it > now }?.let { context.getString(R.string.resets_at, time(it)) }

    /** "59m", "25h" or "4d" until the reset, for compact rows. */
    fun resetDuration(meter: Meter): String? = meter.resetsAt?.takeIf { it > now }?.let { shortDuration(it - now) }

    /** A shorter [reset] for narrow places: only the day, unless that is today. */
    fun resetDay(meter: Meter): String? = meter.resetsAt?.takeIf { it > now }?.let {
        val day = if (days(it) in 1..6) DateFormat.format(pattern("EEE"), it).toString() else time(it)
        context.getString(R.string.resets_at, day)
    }

    /** An absolute time stays true on a widget that isn't redrawn; "5 minutes ago" would not. */
    fun time(at: Long): String {
        val days = days(at)
        val clock = DateFormat.getTimeFormat(context).format(Date(at))
        return when {
            days == 0L -> clock
            abs(days) < 7 -> DateFormat.format(pattern("EEE"), at).toString() + " " + clock
            else -> DateFormat.format(pattern("MMMd"), at).toString()
        }
    }

    private fun days(at: Long): Long {
        val zone = ZoneId.systemDefault()
        fun date(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
        return ChronoUnit.DAYS.between(date(now), date(at))
    }

    fun updated(at: Long): String = context.getString(R.string.updated_at, time(at))

    /** The line that explains a provider's status, or null when all is well. */
    fun status(content: ProviderContent): String? {
        val from = content.fetchedAt.takeIf { content.meters.isNotEmpty() }?.let(::time)
        return when (content.status) {
            Status.OK -> null
            Status.LOADING -> context.getString(R.string.status_loading)
            Status.NOT_CONNECTED -> context.getString(R.string.status_not_connected)
            Status.SIGN_IN -> context.getString(R.string.status_sign_in)
            Status.STALE -> context.getString(R.string.status_stale, from)
            Status.OFFLINE ->
                if (from == null) context.getString(R.string.status_offline)
                else context.getString(R.string.status_offline_from, from)
            Status.FAILED ->
                if (from == null) context.getString(R.string.status_failed)
                else context.getString(R.string.status_failed_from, from)
        }
    }

    fun interval(minutes: Int): String =
        if (minutes < 60) context.resources.getQuantityString(R.plurals.minutes, minutes, minutes)
        else context.resources.getQuantityString(R.plurals.hours, minutes / 60, minutes / 60)

    fun ago(at: Long): String =
        DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString()

    private fun pattern(skeleton: String) = DateFormat.getBestDateTimePattern(Locale.getDefault(), skeleton)
}
