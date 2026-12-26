package net.ramadas.aiglances

import android.app.Activity
import android.content.Context
import android.os.Bundle
import androidx.core.content.edit
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.ui.MainActivity
import java.time.Duration
import java.time.Instant

/**
 * Sample accounts for debug builds, to try the app without real keys. Only the servers are replaced: storage, adapters,
 * refreshes and widgets are the real ones. Start it with
 * `adb shell am start -n net.ramadas.aiglances/.DemoActivity`. To use a companion server that runs with `--demo` instead
 * of sample keys, add `--es url http://10.0.2.2:8377 --es token …`.
 */
object Demo {
    private val PROVIDERS = listOf(
        ProviderId.OPENCODE_GO, ProviderId.ZAI, ProviderId.COMMAND_CODE, ProviderId.COPILOT, ProviderId.DEEPSEEK,
        ProviderId.DEVIN, ProviderId.CAPY, ProviderId.OPENROUTER,
    )

    private fun prefs(context: Context) = context.getSharedPreferences("demo", Context.MODE_PRIVATE)

    fun isOn(context: Context) = prefs(context).getBoolean("on", false)

    suspend fun start(app: App) {
        prefs(app).edit { putBoolean("on", true) }
        // The app doesn't connect a provider while offline, and a device that just started may still be.
        withTimeoutOrNull(60_000) { while (!app.jobs.isOnline) delay(500) }
        PROVIDERS.forEach { id ->
            val error = app.usage.connect(id, "demo-key", if (id == ProviderId.COPILOT) 7_000 else null)
            check(error == null) { "The demo could not connect $id: $error" }
        }
        app.accountsChanged()
    }

    /** Starts over with only the server. */
    suspend fun startWithServer(app: App, url: String, token: String) {
        clear(app)
        withTimeoutOrNull(60_000) { while (!app.jobs.isOnline) delay(500) }
        val error = app.usage.connectServer(url, token)
        check(error == null) { "The demo could not connect the server: $error" }
        app.accountsChanged()
    }

    suspend fun clear(app: App) {
        prefs(app).edit { putBoolean("on", true) }
        app.usage.disconnectServer()
        PROVIDERS.forEach { app.usage.disconnect(it) }
        app.accountsChanged()
    }
}

/** Turns the demo on, then opens the app. */
class DemoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as App
        app.scope.launch {
            val url = intent.getStringExtra("url")
            if (url == null) Demo.start(app) else Demo.startWithServer(app, url, intent.getStringExtra("token").orEmpty())
            startActivity(MainActivity.intent(this@DemoActivity))
            finish()
        }
    }
}

/** Answers in the shapes the providers use, see the adapters. */
object DemoHttp : Http {
    override suspend fun request(url: String, headers: Map<String, String>, body: String?): HttpResult {
        delay(400)
        if (headers["Authorization"] != "Bearer demo-key" && body?.contains("\"demo-key\"") != true) return HttpResult(401, "{}")
        val now = Instant.now()
        fun iso(after: Duration) = now.plus(after).toString()
        fun millis(after: Duration) = now.plus(after).toEpochMilli()
        fun seconds(after: Duration) = now.plus(after).epochSecond
        val answer = when {
            "opencode.ai" in url -> """
                {"usage":{
                  "rolling":{"status":"ok","percent":42,"resetsAt":"${iso(Duration.ofMinutes(130))}"},
                  "weekly":{"status":"ok","percent":68,"resetsAt":"${iso(Duration.ofDays(3))}"},
                  "monthly":{"status":"ok","percent":51,"resetsAt":"${iso(Duration.ofDays(12))}"}}}"""
            "api.z.ai" in url -> """
                {"code":200,"msg":"Operation successful","success":true,"data":{"level":"pro","limits":[
                  {"type":"CREDIT_LIMIT","unit":3,"number":5,"usage":12000,"currentValue":10440,"remaining":1560,
                   "percentage":87,"nextResetTime":${millis(Duration.ofMinutes(75))}},
                  {"type":"CREDIT_LIMIT","unit":6,"number":1,"usage":60000,"currentValue":20400,"remaining":39600,
                   "percentage":34,"nextResetTime":${millis(Duration.ofDays(5))}}]}}"""
            url.endsWith("/whoami") -> """{"org":null,"user":{"id":"user_example"}}"""
            "billing/credits" in url -> """
                {"credits":{"monthlyCredits":57.4,"monthlyCreditsGranted":70,"purchasedCredits":0,"freeCredits":0},
                 "windowLimits":{"limited":true,"exceeded":null,
                  "fiveHour":{"used":1.7,"cap":14,"exceeded":false,"resetAt":${millis(Duration.ofMinutes(200))}},
                  "weekly":{"used":8.05,"cap":35,"exceeded":false,"resetAt":${millis(Duration.ofDays(4))}}}}"""
            "billing/subscriptions" in url -> """
                {"success":true,"data":{"planId":"individual-goat","status":"active",
                 "currentPeriodEnd":"${iso(Duration.ofDays(19))}"}}"""
            url.endsWith("api.github.com/user") -> """{"login":"monalisa"}"""
            "ai_credit/usage" in url -> """
                {"timePeriod":{"year":2026},"user":"monalisa","usageItems":[
                  {"product":"Copilot AI Credits","sku":"AI Credit","model":"GPT-5","unitType":"ai-credits",
                   "pricePerUnit":0.01,"grossQuantity":6720,"grossAmount":67.2,"discountQuantity":6720,
                   "discountAmount":67.2,"netQuantity":0,"netAmount":0}]}"""
            "api.deepseek.com" in url -> """
                {"is_available":true,"balance_infos":[{"currency":"USD","total_balance":"12.40",
                 "granted_balance":"0.00","topped_up_balance":"12.40"}]}"""
            "openrouter.ai/api/v1/key" in url -> """
                {"data":{"budgets":[
                  {"scope":"workspace","limit_usd":5,"spend_usd":2,"remaining_usd":3,"reset_interval":"daily",
                   "resets_at":"${iso(Duration.ofHours(14))}"},
                  {"scope":"workspace","limit_usd":25,"spend_usd":13.5,"remaining_usd":11.5,"reset_interval":"weekly",
                   "resets_at":"${iso(Duration.ofHours(82))}"},
                  {"scope":"workspace","limit_usd":100,"spend_usd":63,"remaining_usd":37,"reset_interval":"monthly",
                   "resets_at":"${iso(Duration.ofHours(260))}"}]}}"""
            "GetUserStatus" in url -> """
                {"userStatus":{"planStatus":{"planInfo":{"planName":"Pro","billingStrategy":"BILLING_STRATEGY_QUOTA"},
                  "dailyQuotaRemainingPercent":27,"dailyQuotaResetAtUnix":"${seconds(Duration.ofHours(9))}",
                  "weeklyQuotaRemainingPercent":59,"weeklyQuotaResetAtUnix":"${seconds(Duration.ofDays(4))}",
                  "overageBalanceMicros":"18500000"}}}"""
            "api.capy.ai" in url -> """
                {"organization":{"id":"org_example","name":"Example"},"currency":"USD","grantedDollars":100,"usedDollars":36,
                 "remainingDollars":64,"unlimited":false,"resetsAt":"${iso(Duration.ofDays(11))}","included":[
                  {"feature":"machine_minutes","unit":"minutes","granted":150000,"used":87000,"remaining":63000,
                   "resetsAt":"${iso(Duration.ofDays(11))}"},
                  {"feature":"review_credits","unit":"credits","granted":1250,"used":150,"remaining":1100,
                   "resetsAt":"${iso(Duration.ofDays(11))}"}]}"""
            else -> return HttpResult(404, "{}")
        }
        return HttpResult(200, answer.trimIndent())
    }
}
