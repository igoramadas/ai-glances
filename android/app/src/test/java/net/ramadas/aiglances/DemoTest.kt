package net.ramadas.aiglances

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.CredentialStore
import net.ramadas.aiglances.data.DEMO_ADDRESS
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.Server
import net.ramadas.aiglances.data.SetupLink
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.keyName
import net.ramadas.aiglances.data.serverUrl
import net.ramadas.aiglances.refresh.RefreshPolicy
import net.ramadas.aiglances.refresh.UsageRepository
import net.ramadas.aiglances.refresh.withDemo
import net.ramadas.aiglances.refresh.withNextDemoReadings
import net.ramadas.aiglances.refresh.withoutServer
import net.ramadas.aiglances.widget.widgetContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE
private const val URL = "http://192.168.1.20:8377"
private const val START = 1_798_000_000_000L

private val LENGTHS = mapOf(UsageWindow.FIVE_HOUR to 5 * HOUR, UsageWindow.DAILY to 24 * HOUR, UsageWindow.WEEKLY to 168 * HOUR, UsageWindow.MONTHLY to 720 * HOUR)

class DemoTest {
    private class MemoryStore : DataStore<AppState> {
        override val data = MutableStateFlow(AppState())
        override suspend fun updateData(transform: suspend (t: AppState) -> AppState): AppState =
            transform(data.value).also { data.value = it }
    }

    private class MemoryCredentials : CredentialStore {
        val keys = mutableMapOf<String, String>()
        override fun get(name: String) = keys[name]
        override fun set(name: String, key: String) { keys[name] = key }
        override fun remove(name: String) { keys -= name }
    }

    private val store = MemoryStore()
    private val credentials = MemoryCredentials()
    private val requested = mutableListOf<String>()
    private var online = true
    private var time = START
    private val state get() = store.data.value

    private fun TestScope.repository() = UsageRepository(
        store, credentials,
        Http { url, _, _ ->
            requested += url
            HttpResult(200, """{"version":1,"generatedAt":"2026-12-23T12:00:00Z","providers":[
                {"id":"claude","readAt":"2026-12-23T12:00:00Z","limits":[{"window":"5h","usedPercent":11}],"error":null},
                {"id":"zai","readAt":null,"limits":[],"error":{"code":"unavailable","message":"Real problem."}}]}""")
        },
        this, { online }, { time },
        { { _, _ -> UsageReport(listOf(Meter(UsageWindow.WEEKLY, 99.0))) } },
    )

    private fun meters(state: AppState) = state.usage.flatMap { (id, record) -> record.report!!.meters.mapIndexed { index, meter -> (id to index) to meter } }.toMap()

    @Test
    fun `only the word demo starts it, a server with that name needs its full address`() {
        for (typed in listOf("demo", "Demo", "DEMO", "  demo ", "demo\n")) assertEquals(typed, DEMO_ADDRESS, serverUrl(typed))
        val servers = mapOf(
            "http://demo:8377" to "http://demo:8377", "http://demo" to "http://demo", "demo:8377" to "http://demo:8377",
            "demo/" to "http://demo:8377", "demo.local" to "http://demo.local:8377", "demo.example.com" to "https://demo.example.com",
            "demos" to "http://demos:8377",
        )
        servers.forEach { (typed, url) -> assertEquals(typed, url, serverUrl(typed)) }
        assertNull(SetupLink.parse("demo"))
    }

    @Test
    fun `it starts, refreshes and ends offline, without a request or a token`() = runTest {
        online = false
        val repository = repository()
        assertNull(repository.connectServer(DEMO_ADDRESS, ""))
        assertEquals(11, state.accounts.size)
        assertEquals(setOf(ProviderId.META), state.server?.missing?.keys)
        assertTrue(ProviderId.entries.all { it in state.accounts == state.isDemo(it) })

        val before = state
        time += 15 * MINUTE
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(null, state.server?.error)
        // One refresh moves on all providers together, so all widgets agree.
        assertEquals(setOf(time), state.usage.values.map { it.attemptedAt }.toSet())
        assertTrue(meters(before) != meters(state))
        val widgets = WidgetKind.entries.map { WidgetConfig(it, listOf(ProviderId.CLAUDE), intervalMinutes = 15) }
        assertEquals(1, widgets.map { widgetContent(state, it, false, time) }.toSet().size)
        assertTrue(widgets.all { config -> widgetContent(state, config, false, time).all { it.isDemo } })
        val placed = state.copy(widgets = widgets.withIndex().associate { it.index to it.value })
        assertEquals(emptySet<ProviderId>(), RefreshPolicy.due(placed, false, time + MINUTE))

        repository.disconnectServer()
        assertEquals(AppState(), state)
        assertEquals(emptyList<String>(), requested)
        assertEquals(emptyMap<String, String>(), credentials.keys)
    }

    @Test
    fun `every color and kind of limit is there from the start`() {
        repeat(200) { seed ->
            val state = AppState().withDemo(START, Random(seed))
            val meters = state.usage.values.flatMap { it.report!!.meters }
            assertEquals(UsageWindow.entries.toSet(), meters.map { it.window }.toSet())
            val fullest = state.usage.mapNotNull { (_, record) -> record.report!!.meters.mapNotNull { it.percent }.maxOrNull() }
            for (level in listOf(0.0..49.0, 50.0..74.0, 75.0..89.0, 90.0..99.0)) assertTrue("$level", fullest.any { it in level })
            assertEquals(1, state.usage.values.count { it.error != null })
        }
        assertTrue(AppState().withDemo(START, Random(1)).usage != AppState().withDemo(START, Random(2)).usage)
    }

    @Test
    fun `figures and reset times fit together, however often and late it is refreshed`() {
        for (seed in 0..20) {
            val random = Random(seed)
            var now = START
            var state = AppState().withDemo(now, random)
            repeat(400) { round ->
                val before = meters(state)
                // Taps in a row, the usual interval, and a phone that was off for weeks. Once the clock was set back.
                now += when { round == 300 -> -40 * 24 * HOUR; round % 50 == 0 -> 20 * 24 * HOUR; round % 3 == 0 -> 1_000; else -> 30 * MINUTE }
                state = state.withNextDemoReadings(now, random)
                val after = meters(state)
                assertEquals(before.keys, after.keys)
                assertTrue("Nothing changed", before.filterKeys { it.first != ProviderId.ZAI } != after.filterKeys { it.first != ProviderId.ZAI })
                for ((key, meter) in after) {
                    if (key.first == ProviderId.ZAI) continue
                    val old = before.getValue(key)
                    meter.amount?.let { assertTrue("$key $it", it.value >= 0) }
                    val percent = meter.percent ?: continue
                    assertTrue("$key $percent", percent in 0.0..100.0)
                    val left = meter.resetsAt!! - now
                    assertTrue("$key $left", left in 1..LENGTHS.getValue(meter.window))
                    if (meter.resetsAt == old.resetsAt) assertTrue("$key fell", percent >= old.percent!!)
                    else assertTrue("$key is full right after its reset", percent <= 100.0 * (1 - left.toDouble() / LENGTHS.getValue(meter.window)) + 1)
                }
                assertEquals(100 - after.getValue(ProviderId.CAPY to 0).percent!!, after.getValue(ProviderId.CAPY to 3).amount!!.value, 0.0)
                assertEquals(1, listOf(0, 2).map { after.getValue(ProviderId.ANTIGRAVITY to it).resetsAt }.toSet().size)
            }
        }
    }

    @Test
    fun `the real server comes back as it was, with its token and figures`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        val real = state
        requested.clear()
        time += MINUTE
        repository.connectServer(DEMO_ADDRESS, "")
        // Nothing real is left in what the demo shows, not even behind the provider with a problem.
        assertTrue(state.usage.getValue(ProviderId.CLAUDE).report!!.meters.size == 2)
        assertTrue(state.usage.getValue(ProviderId.ZAI).message!!.startsWith("An example"))
        // Starting it once more keeps the server too, and so does the state file.
        repository.connectServer(DEMO_ADDRESS, "")
        repository.refresh(listOf(ProviderId.CLAUDE))
        repository.refreshServer(force = true)
        assertEquals(state, Json.decodeFromString(AppState.serializer(), Json.encodeToString(AppState.serializer(), state)))
        assertEquals(mapOf("server $URL" to "token"), credentials.keys)
        assertEquals(emptyList<String>(), requested)
        repository.disconnectServer()
        assertEquals(real, state)
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(listOf("$URL/v1/usage"), requested)
    }

    @Test
    fun `leaving the demo twice keeps the restored real server and its token`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        val real = state
        requested.clear()
        repository.connectServer(DEMO_ADDRESS, "")
        repository.leaveDemo()
        repository.leaveDemo()
        assertEquals(real, state)
        assertEquals(mapOf("server $URL" to "token"), credentials.keys)
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(listOf("$URL/v1/usage"), requested)
    }

    @Test
    fun `connecting another server ends the demo and forgets the one before it`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        repository.connectServer(DEMO_ADDRESS, "")
        repository.connectServer("http://10.0.0.9:8377", "other")
        assertEquals(mapOf("server http://10.0.0.9:8377" to "other"), credentials.keys)
        assertNull(state.paused)
        assertEquals(setOf(ProviderId.CLAUDE, ProviderId.ZAI), state.accounts.keys)
        // Not the demo's last figures.
        assertNull(state.usage.getValue(ProviderId.ZAI).report)
    }

    @Test
    fun `a provider with its own key stays real`() = runTest {
        val repository = repository()
        repository.connect(ProviderId.COPILOT, "key", null)
        repository.connectServer(DEMO_ADDRESS, "")
        repository.refresh(state.accounts.keys)
        assertEquals(false, state.isDemo(ProviderId.COPILOT))
        assertEquals(99.0, state.usage.getValue(ProviderId.COPILOT).report!!.meters.single().percent)
        val list = widgetContent(state, WidgetConfig(WidgetKind.LIST, listOf(ProviderId.COPILOT, ProviderId.CLAUDE)), false, time)
        assertEquals(listOf(false, true), list.map { it.isDemo })
        // One that is added during the demo stays as well.
        repository.connect(ProviderId.DEEPSEEK, "key", null)
        repository.disconnectServer()
        assertEquals(setOf(ProviderId.COPILOT, ProviderId.DEEPSEEK), state.accounts.keys)
        assertEquals(state.accounts.keys, state.usage.keys)
        assertEquals("key", credentials.get(ProviderId.COPILOT.keyName))
    }

    @Test
    fun `a key added during the demo wins over the server that comes back`() {
        val real = AppState(accounts = mapOf(ProviderId.ZAI to Account(1, fromServer = true)), server = Server(URL, 1))
        val demo = real.withDemo(START, Random(1))
        val withKey = demo.copy(accounts = demo.accounts + (ProviderId.ZAI to Account(2)))
        assertEquals(mapOf(ProviderId.ZAI to Account(2)), withKey.withoutServer().accounts)
    }
}
