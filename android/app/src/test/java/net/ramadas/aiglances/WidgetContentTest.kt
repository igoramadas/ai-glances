package net.ramadas.aiglances

import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.widget.Status
import net.ramadas.aiglances.widget.leadBy
import net.ramadas.aiglances.widget.widgetContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetContentTest {
    private val minute = 60_000L
    private val now = 10_000 * minute
    private val id = ProviderId.OPENCODE_GO
    private val fiveHour = Meter(UsageWindow.FIVE_HOUR, 30.0, resetsAt = now + 60 * minute)
    private val weekly = Meter(UsageWindow.WEEKLY, 70.0, resetsAt = now + 5_000 * minute)
    private val config = WidgetConfig(WidgetKind.SQUARE, listOf(id), intervalMinutes = 30)

    private fun content(record: UsageRecord?, batterySaver: Boolean = false, config: WidgetConfig = this.config) =
        widgetContent(
            AppState(mapOf(id to Account(0)), record?.let { mapOf(id to it) }.orEmpty()), config, batterySaver, now,
        ).single()

    private fun record(ageMinutes: Long, error: UsageError? = null, vararg meters: Meter = arrayOf(fiveHour, weekly)) =
        UsageRecord(UsageReport(meters.toList()), fetchedAt = now - ageMinutes * minute, attemptedAt = now, error = error)

    @Test
    fun `leads with the limit closest to running out, unless one is chosen`() {
        assertEquals(weekly, content(record(1)).main)
        assertEquals(fiveHour, content(record(1), config = config.copy(window = UsageWindow.FIVE_HOUR)).main)
        // Not reported by this provider: the default, under its own name.
        assertEquals(weekly, content(record(1), config = config.copy(window = UsageWindow.DAILY)).main)
    }

    @Test
    fun `a tools allowance doesn't pass for the plan's limit`() {
        val tools = Meter(UsageWindow.MONTHLY, 95.0, toolsOnly = true)
        assertEquals(fiveHour, listOf(fiveHour, tools).leadBy(null).first())
        assertEquals(fiveHour, listOf(fiveHour, tools).leadBy(UsageWindow.MONTHLY).first())
        assertEquals(tools, listOf(tools).leadBy(null).first())
    }

    @Test
    fun `the limit for the whole plan leads its window, and else the fullest`() {
        val opus = weekly.copy(percent = 90.0, scope = "Opus")
        assertEquals(weekly, listOf(fiveHour, opus, weekly).leadBy(UsageWindow.WEEKLY).first())
        assertEquals(opus, listOf(fiveHour, weekly, opus).leadBy(null).first())
        val gemini = weekly.copy(percent = 20.0, scope = "Gemini")
        assertEquals(opus, listOf(gemini, opus).leadBy(UsageWindow.WEEKLY).first())
    }

    @Test
    fun `a balance needs no percentage`() {
        val balance = Meter(UsageWindow.BALANCE, amount = Amount(12.4, "USD"))
        val content = content(record(1, null, balance))
        assertEquals(Status.OK, content.status)
        assertEquals(balance, content.main)
    }

    @Test
    fun `a reading is old after two missed refreshes, later on battery saver`() {
        assertEquals(Status.OK, content(record(74)).status)
        assertEquals(Status.STALE, content(record(76)).status)
        assertEquals(Status.OK, content(record(76), batterySaver = true).status)
        assertEquals(Status.STALE, content(record(151), batterySaver = true).status)
    }

    @Test
    fun `a reading from before the limit's reset is old, not zero`() {
        val content = content(record(5, null, fiveHour.copy(resetsAt = now - minute)))
        assertEquals(Status.STALE, content.status)
        assertEquals(30.0, content.main!!.percent!!, 0.0)
    }

    @Test
    fun `failures keep the last figures`() {
        mapOf(
            UsageError.SIGN_IN to Status.SIGN_IN,
            UsageError.OFFLINE to Status.OFFLINE,
            UsageError.UNAVAILABLE to Status.FAILED,
            UsageError.NO_ACCESS to Status.FAILED,
        ).forEach { (error, status) ->
            val content = content(record(5, error))
            assertEquals(status, content.status)
            assertEquals(weekly, content.main)
        }
    }

    @Test
    fun `nothing read yet, and not connected`() {
        assertEquals(Status.LOADING, content(UsageRecord()).status)
        assertEquals(Status.NOT_CONNECTED, content(null).status)
        assertNull(content(null).main)
    }

    @Test
    fun `new widgets start with what is connected`() {
        val state = AppState(mapOf(ProviderId.ZAI to Account(2), ProviderId.DEEPSEEK to Account(1)))
        assertEquals(listOf(ProviderId.DEEPSEEK), state.defaultConfig(WidgetKind.BAR).providers)
        assertEquals(listOf(ProviderId.DEEPSEEK, ProviderId.ZAI), state.defaultConfig(WidgetKind.LIST).providers)
        assertEquals(emptyList<ProviderId>(), AppState().defaultConfig(WidgetKind.SQUARE).providers)
    }
}
