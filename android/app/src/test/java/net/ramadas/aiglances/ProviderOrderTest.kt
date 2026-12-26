package net.ramadas.aiglances

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId.CLAUDE
import net.ramadas.aiglances.data.ProviderId.COPILOT
import net.ramadas.aiglances.data.ProviderId.DEVIN
import net.ramadas.aiglances.data.ProviderId.ZAI
import net.ramadas.aiglances.data.StateSerializer
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.refresh.withDemo
import net.ramadas.aiglances.refresh.withNextDemoReadings
import net.ramadas.aiglances.widget.widgetContent
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class ProviderOrderTest {
    private val now = 1_798_000_000_000L
    private val config = WidgetConfig(WidgetKind.LIST, listOf(CLAUDE, COPILOT, ZAI))

    @Test
    fun `moves a provider to any place`() {
        assertEquals(listOf(ZAI, CLAUDE, COPILOT), config.move(ZAI, 0).providers)
        assertEquals(listOf(COPILOT, CLAUDE, ZAI), config.move(CLAUDE, 1).providers)
        assertEquals(listOf(COPILOT, ZAI, CLAUDE), config.move(CLAUDE, 2).providers)
        assertEquals(config, config.move(COPILOT, 1))
    }

    @Test
    fun `a place outside the list is its nearest end`() {
        assertEquals(listOf(ZAI, CLAUDE, COPILOT), config.move(ZAI, -1).providers)
        assertEquals(listOf(COPILOT, ZAI, CLAUDE), config.move(CLAUDE, 9).providers)
    }

    @Test
    fun `a provider that was taken out during a drag doesn't come back`() {
        assertEquals(config, config.move(DEVIN, 0))
    }

    @Test
    fun `adding and removing keep the order of the others`() {
        val moved = config.move(ZAI, 0)
        assertEquals(listOf(ZAI, CLAUDE, COPILOT, DEVIN), moved.toggle(DEVIN).providers)
        assertEquals(listOf(ZAI, COPILOT), moved.toggle(CLAUDE).providers)
        assertEquals(listOf(ZAI, COPILOT, CLAUDE), moved.toggle(CLAUDE).toggle(CLAUDE).providers)
    }

    @Test
    fun `the order survives saving, and widgets from before keep theirs`() = runTest {
        val state = AppState(widgets = mapOf(7 to config.move(ZAI, 0)))
        val file = ByteArrayOutputStream().also { StateSerializer.writeTo(state, it) }.toByteArray()
        assertEquals(state, StateSerializer.readFrom(file.inputStream()))
        // The editor's draft and the request to place a new widget use this form.
        val draft = Json.encodeToString(WidgetConfig.serializer(), config.move(ZAI, 0))
        assertEquals(listOf(ZAI, CLAUDE, COPILOT), Json.decodeFromString(WidgetConfig.serializer(), draft).providers)

        val before = """{"widgets":{"7":{"kind":"LIST","providers":["COPILOT","ZAI","CLAUDE"]}}}"""
        assertEquals(listOf(COPILOT, ZAI, CLAUDE), StateSerializer.readFrom(before.byteInputStream()).widgets.getValue(7).providers)
    }

    @Test
    fun `the widget shows the order, also in the demo and after a refresh`() {
        val moved = config.move(ZAI, 0)
        assertEquals(moved.providers, widgetContent(AppState(), moved, false, now).map { it.provider })
        val demo = AppState().withDemo(now, Random(1))
        assertEquals(moved.providers, widgetContent(demo, moved, false, now).map { it.provider })
        val refreshed = demo.withNextDemoReadings(now + 60_000, Random(2))
        assertEquals(moved.providers, widgetContent(refreshed, moved, false, now).map { it.provider })
    }
}
