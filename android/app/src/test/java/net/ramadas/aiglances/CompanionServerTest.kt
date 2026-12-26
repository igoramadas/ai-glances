package net.ramadas.aiglances

import androidx.datastore.core.DataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.Amount
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.CleartextException
import net.ramadas.aiglances.data.CredentialStore
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.PlatformHttp
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SetupLink
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.isPrivate
import net.ramadas.aiglances.data.serverUrl
import net.ramadas.aiglances.providers.CompanionServer
import net.ramadas.aiglances.providers.ServerReading
import net.ramadas.aiglances.refresh.RefreshPolicy
import net.ramadas.aiglances.refresh.UsageRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.time.Instant

private const val MINUTE = 60_000L
private const val URL = "http://192.168.1.20:8377"

private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

private fun limit(window: String, percent: Double?, more: String = "") =
    """{"window":"$window","usedPercent":$percent,"amount":null,"resetsAt":null,"scope":null,"toolsOnly":false$more}"""

private fun provider(id: String, limits: String = "", error: String? = null, readAt: String? = "2026-12-23T11:58:00Z") =
    """{"id":"$id","name":"$id","readAt":${readAt?.let { "\"$it\"" }},"limits":[$limits],
        "error":${error?.let { "{\"code\":\"$it\",\"message\":\"About $it.\"}" }}}"""

private fun answer(vararg providers: String, version: Int = 1) =
    """{"version":$version,"generatedAt":"2026-12-23T12:00:00Z","providers":[${providers.joinToString()}]}"""

/** The answer's shape is the one in companion/README.md. */
class CompanionServerTest {
    // The phone's clock is an hour ahead of the server's.
    private val now = millis("2026-12-23T13:00:00Z")

    private fun read(body: String, status: Int = 200): Map<ProviderId, ServerReading> = runBlocking {
        CompanionServer.fetch(URL, "token", isRelay = false, now, Http { url, headers, _ ->
            assertEquals("$URL/v1/usage", url)
            assertEquals("Bearer token", headers["Authorization"])
            HttpResult(status, body)
        })
    }

    private fun failure(body: String, status: Int = 200) = assertThrows(UsageException::class.java) { read(body, status) }.error

    @Test
    fun `limits keep what they cover, and their age whatever the clocks say`() {
        val readings = read(
            answer(
                provider("claude", """{"window":"5h","usedPercent":42.5,"amount":null,"resetsAt":"2026-12-23T15:00:00Z","scope":null,"toolsOnly":false}"""),
                provider("antigravity", """{"window":"weekly","usedPercent":61,"amount":null,"resetsAt":null,"scope":"Gemini","toolsOnly":false}"""),
                provider("deepseek", """{"window":"balance","usedPercent":null,"amount":{"value":12.4,"unit":"USD","kind":"left"},"resetsAt":null}"""),
                provider("copilot", """{"window":"monthly","usedPercent":null,"amount":{"value":120,"unit":"credits","kind":"used"},"resetsAt":null}"""),
            ),
        )
        val readAt = now - 2 * MINUTE
        fun reading(meter: Meter) = ServerReading(UsageReport(listOf(meter)), readAt)
        assertEquals(
            mapOf(
                ProviderId.CLAUDE to reading(Meter(UsageWindow.FIVE_HOUR, 42.5, resetsAt = millis("2026-12-23T15:00:00Z"))),
                ProviderId.ANTIGRAVITY to reading(Meter(UsageWindow.WEEKLY, 61.0, scope = "Gemini")),
                ProviderId.DEEPSEEK to reading(Meter(UsageWindow.BALANCE, amount = Amount(12.4, "USD"))),
                ProviderId.COPILOT to reading(Meter(UsageWindow.MONTHLY, amount = Amount(120.0, isUsed = true))),
            ),
            readings,
        )
    }

    @Test
    fun `each provider has its own error, next to its last figures`() {
        val readings = read(
            answer(
                provider("claude", limit("5h", 42.0), error = "sign_in"),
                provider("zai", error = "rate_limited", readAt = null),
                provider("meta", error = "not_configured", readAt = null),
                provider("chatgpt", error = "some_new_code", readAt = null),
            ),
        )
        val old = UsageReport(listOf(Meter(UsageWindow.FIVE_HOUR, 42.0)))
        assertEquals(ServerReading(old, now - 2 * MINUTE, UsageError.ON_SERVER, "About sign_in."), readings[ProviderId.CLAUDE])
        assertEquals(ServerReading(null, 0, UsageError.RATE_LIMITED, "About rate_limited."), readings[ProviderId.ZAI])
        assertEquals(true, readings[ProviderId.META]?.isMissing)
        assertEquals(UsageError.UNAVAILABLE, readings[ProviderId.CHATGPT]?.error)
    }

    @Test
    fun `what this version doesn't know is left out, never shown as zero`() {
        val readings = read(answer(provider("claude", limit("yearly", 1.0) + "," + limit("5h", null)), provider("newcomer", limit("5h", 1.0))))
        assertEquals(mapOf(ProviderId.CLAUDE to ServerReading(null, now - 2 * MINUTE, UsageError.UNREADABLE)), readings)
    }

    @Test
    fun `devin and capy come from a server that has them, and are only absent from an older one`() {
        val capy = """{"window":"monthly","usedPercent":58,"amount":null,"resetsAt":null,"scope":"Machine time","toolsOnly":false}"""
        val newer = read(answer(provider("claude", limit("5h", 1.0)), provider("devin", limit("daily", 28.0)), provider("capy", capy)))
        assertEquals(listOf(Meter(UsageWindow.DAILY, 28.0)), newer[ProviderId.DEVIN]?.report?.meters)
        assertEquals(listOf(Meter(UsageWindow.MONTHLY, 58.0, scope = "Machine time")), newer[ProviderId.CAPY]?.report?.meters)
        assertEquals(setOf(ProviderId.CLAUDE), read(answer(provider("claude", limit("5h", 1.0)))).keys)
    }

    @Test
    fun `grok has the plan's limit, and apart from it what is paid for on top`() {
        val paid = """{"window":"monthly","usedPercent":24,"amount":{"value":12,"unit":"USD","kind":"used"},"resetsAt":null,"scope":"Pay as you go","toolsOnly":false}"""
        val meters = read(answer(provider("grok", limit("weekly", 57.0) + "," + paid)))[ProviderId.GROK]?.report?.meters
        assertEquals(
            listOf(Meter(UsageWindow.WEEKLY, 57.0), Meter(UsageWindow.MONTHLY, 24.0, Amount(12.0, "USD", isUsed = true), scope = "Pay as you go")),
            meters,
        )
    }

    @Test
    fun `an answer from something else is an error`() {
        assertEquals(UsageError.UNREADABLE, failure(answer(version = 2)))
        assertEquals(UsageError.UNREADABLE, failure("<html>"))
        assertEquals(UsageError.UNREADABLE, failure("{}"))
        assertEquals(UsageError.SIGN_IN, failure("{}", 401))
        assertEquals(UsageError.NO_ACCESS, failure("{}", 404))
    }
}

class ServerAddressTest {
    @Test
    fun `typed addresses are completed`() {
        val expected = mapOf(
            "192.168.1.20" to URL,
            " 192.168.1.20:8377/ " to URL,
            "100.101.1.2:9000" to "http://100.101.1.2:9000",
            "nas" to "http://nas:8377",
            "studio.local:80" to "http://studio.local:80",
            "[fd00::5]" to "http://[fd00::5]:8377",
            "pc.tailnet.ts.net" to "https://pc.tailnet.ts.net",
            "example.com/usage" to "https://example.com/usage",
            "8.8.8.8" to "https://8.8.8.8",
            "http://example.com" to "http://example.com",
            "HTTPS://example.com:444/a/" to "https://example.com:444/a",
        )
        expected.forEach { (typed, url) -> assertEquals(typed, url, serverUrl(typed)) }
    }

    @Test
    fun `what can't be an address is refused`() {
        listOf(
            "", "  ", "my server", "ftp://nas", "http://", "http://me:pw@nas", "http://nas?token=1", "http://nas#1",
            "aiglances://server", "192.168.1.20:0", "192.168.1.20:83777", "http://192.168.1.20:65536",
        ).forEach { assertNull(it, serverUrl(it)) }
    }

    @Test
    fun `the setup link is read as the server writes it`() {
        val link = SetupLink.parse("aiglances://server?url=http%3A%2F%2F192.168.1.20%3A8377&token=abc_DEF-123")
        assertEquals(Triple(URL, "abc_DEF-123", false), link?.let { Triple(it.url, it.token, it.isRelay) })
        listOf("aiglances://server", "aiglances://server?url=a", "aiglances://provider/ZAI?url=a&token=b", "https://server?url=a&token=b", "%", "aiglances://server?url=%zz&token=a")
            .forEach { assertNull(it, SetupLink.parse(it)) }
    }

    @Test
    fun `plain http stays in private networks`() {
        listOf("127.0.0.1", "10.0.2.2", "172.31.0.1", "192.168.1.20", "169.254.1.1", "100.64.0.1", "100.127.255.1", "::1", "fd7a::1", "fe80::1")
            .forEach { assertEquals(it, true, InetAddress.getByName(it).isPrivate) }
        listOf("8.8.8.8", "172.32.0.1", "100.63.0.1", "100.128.0.1", "192.169.0.1", "2001:db8::1", "0.0.0.0")
            .forEach { assertEquals(it, false, InetAddress.getByName(it).isPrivate) }
        assertThrows(CleartextException::class.java) { runBlocking { PlatformHttp.request("http://8.8.8.8/v1/usage", emptyMap(), null) } }
    }
}

class ServerRefreshTest {
    private class MemoryStore(initial: AppState) : DataStore<AppState> {
        override val data = MutableStateFlow(initial)
        override suspend fun updateData(transform: suspend (t: AppState) -> AppState): AppState =
            transform(data.value).also { data.value = it }
    }

    private class MemoryCredentials : CredentialStore {
        val keys = mutableMapOf<String, String>()
        override fun get(name: String) = keys[name]
        override fun set(name: String, key: String) { keys[name] = key }
        override fun remove(name: String) { keys -= name }
    }

    private val store = MemoryStore(AppState())
    private val credentials = MemoryCredentials()
    private var time = 100 * MINUTE
    private val requested = mutableListOf<String>()
    private var body = answer(provider("claude", limit("5h", 42.0)), provider("zai", limit("weekly", 10.0)), provider("meta", error = "not_configured"))
    private var status = 200

    private val state get() = store.data.value
    private fun percent(id: ProviderId) = state.usage[id]?.report?.meters?.single()?.percent

    private fun TestScope.repository(gate: CompletableDeferred<Unit> = CompletableDeferred(Unit)) = UsageRepository(
        store, credentials,
        Http { url, _, _ -> requested += url; gate.await(); HttpResult(status, body) },
        this, { true }, { time },
        // Providers with their own key.
        { { _, _ -> UsageReport(listOf(Meter(UsageWindow.WEEKLY, 99.0))) } },
    )

    @Test
    fun `connecting brings all of the server's providers`() = runTest {
        val repository = repository()
        assertNull(repository.connectServer(URL, "token"))
        assertEquals(setOf(ProviderId.CLAUDE, ProviderId.ZAI), state.accounts.keys)
        assertEquals(true, state.accounts.values.all { it.fromServer })
        assertEquals(mapOf(ProviderId.META to "About not_configured."), state.server?.missing)
        assertEquals(mapOf("server $URL" to "token"), credentials.keys)

        repository.disconnectServer()
        assertEquals(AppState(), state)
        assertEquals(emptyMap<String, String>(), credentials.keys)
    }

    @Test
    fun `a server that doesn't answer isn't saved`() = runTest {
        status = 401
        assertEquals(UsageError.SIGN_IN, repository().connectServer(URL, "wrong"))
        assertEquals(AppState(), state)
        assertEquals(emptyMap<String, String>(), credentials.keys)
    }

    @Test
    fun `one request serves every provider and widget`() = runTest {
        repository().connectServer(URL, "token")
        requested.clear()
        val gate = CompletableDeferred<Unit>()
        val repository = repository(gate)
        val calls = listOf(
            async { repository.refresh(listOf(ProviderId.CLAUDE, ProviderId.ZAI)) },
            async { repository.refresh(listOf(ProviderId.ZAI)) },
        )
        runCurrent()
        assertEquals(setOf(ProviderId.CLAUDE, ProviderId.ZAI, ProviderId.META), repository.refreshing.value)
        gate.complete(Unit)
        calls.forEach { it.await() }
        assertEquals(listOf("$URL/v1/usage"), requested)
        assertEquals(emptySet<ProviderId>(), repository.refreshing.value)

        // Both were read, so the widget with the longer interval has nothing left to do.
        val widgets = mapOf(1 to ProviderId.CLAUDE, 2 to ProviderId.ZAI)
            .mapValues { (id, provider) -> WidgetConfig(WidgetKind.BAR, listOf(provider), intervalMinutes = id * 15) }
        assertEquals(emptySet<ProviderId>(), RefreshPolicy.due(state.copy(widgets = widgets), false, time + MINUTE))
    }

    @Test
    fun `a forced server refresh follows an active cached read`() = runTest {
        repository().connectServer(URL, "token")
        requested.clear()
        val gate = CompletableDeferred<Unit>()
        val repository = repository(gate)
        val cached = async { repository.refresh(listOf(ProviderId.CLAUDE)) }
        runCurrent()
        val forced = async { repository.refresh(listOf(ProviderId.ZAI), force = true) }
        val another = async { repository.refresh(listOf(ProviderId.CLAUDE), force = true) }
        runCurrent()
        assertEquals(listOf("$URL/v1/usage"), requested)
        gate.complete(Unit)
        listOf(cached, forced, another).forEach { it.await() }
        assertEquals(listOf("$URL/v1/usage", "$URL/v1/usage?refresh=1"), requested)
    }

    @Test
    fun `a forced refresh of the server works before any of its providers is connected`() = runTest {
        body = answer(provider("claude", error = "not_configured", readAt = null))
        repository().connectServer(URL, "token")
        assertEquals(emptySet<ProviderId>(), state.accounts.keys)
        requested.clear()
        val gate = CompletableDeferred<Unit>()
        val repository = repository(gate)
        val cached = async { repository.refreshServer() }
        runCurrent()
        val taps = List(3) { async { repository.refreshServer(force = true) } }
        runCurrent()
        gate.complete(Unit)
        (taps + cached).forEach { it.await() }
        assertEquals(listOf("$URL/v1/usage", "$URL/v1/usage?refresh=1"), requested)
        repository.refreshServer()
        assertEquals("$URL/v1/usage", requested.last())
    }

    @Test
    fun `an unreachable server keeps the last figures`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        val before = state
        time += 30 * MINUTE
        status = 503
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(UsageError.UNAVAILABLE, state.server?.error)
        for (id in before.accounts.keys) {
            assertEquals(before.usage.getValue(id).copy(attemptedAt = time, error = UsageError.UNAVAILABLE), state.usage[id])
        }
        status = 200
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertNull(state.server?.error)
        assertNull(state.usage[ProviderId.ZAI]?.error)
    }

    @Test
    fun `a rejected token stops the polling, a problem on the server doesn't`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        val widgets = mapOf(1 to WidgetConfig(WidgetKind.BAR, listOf(ProviderId.CLAUDE), intervalMinutes = 15))
        body = answer(provider("claude", error = "sign_in", readAt = null))
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(UsageError.ON_SERVER, state.usage[ProviderId.CLAUDE]?.error)
        assertEquals("About sign_in.", state.usage[ProviderId.CLAUDE]?.message)
        // The restarted server has no figures, but this device still does.
        assertEquals(42.0, percent(ProviderId.CLAUDE))
        assertEquals(30, RefreshPolicy.periodMinutes(state.copy(widgets = widgets), batterySaver = true))
        status = 401
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertNull(RefreshPolicy.periodMinutes(state.copy(widgets = widgets), batterySaver = true))
    }

    @Test
    fun `providers come and go with the server`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        body = answer(provider("claude", error = "not_configured", readAt = null), provider("meta", limit("weekly", 5.0)))
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(setOf(ProviderId.META), state.accounts.keys)
        assertEquals(setOf(ProviderId.META), state.usage.keys)
        assertEquals(setOf(ProviderId.CLAUDE), state.server?.missing?.keys)
    }

    @Test
    fun `a key on this device wins until it is removed`() = runTest {
        val repository = repository()
        repository.connect(ProviderId.ZAI, "key", null)
        repository.connectServer(URL, "token")
        assertEquals(Account(connectedAt = time), state.accounts[ProviderId.ZAI])
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(99.0, percent(ProviderId.ZAI))
        repository.disconnect(ProviderId.ZAI)
        assertEquals(10.0, percent(ProviderId.ZAI))
        assertEquals(true, state.accounts[ProviderId.ZAI]?.fromServer)
    }

    @Test
    fun `an answer from a server that was disconnected is dropped`() = runTest {
        repository().connectServer(URL, "token")
        val gate = CompletableDeferred<Unit>()
        val repository = repository(gate)
        val call = async { repository.refresh(listOf(ProviderId.CLAUDE)) }
        runCurrent()
        repository.disconnectServer()
        gate.complete(Unit)
        call.await()
        assertEquals(AppState(), state)
    }

    @Test
    fun `a missing token is never sent as another one`() = runTest {
        val repository = repository()
        repository.connectServer(URL, "token")
        requested.clear()
        store.updateData { it.copy(server = it.server?.copy(url = "http://10.0.0.9:8377")) }
        repository.refresh(listOf(ProviderId.CLAUDE))
        assertEquals(emptyList<String>(), requested)
        assertEquals(UsageError.SIGN_IN, state.server?.error)
    }
}
