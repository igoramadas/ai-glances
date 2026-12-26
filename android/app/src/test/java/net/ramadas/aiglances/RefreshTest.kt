package net.ramadas.aiglances

import androidx.datastore.core.DataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.CredentialStore
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.Meter
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.UsageWindow
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.data.keyName
import net.ramadas.aiglances.providers.UsageAdapter
import net.ramadas.aiglances.refresh.RefreshPolicy
import net.ramadas.aiglances.refresh.UsageRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val MINUTE = 60_000L

private fun widget(minutes: Int, vararg providers: ProviderId) =
    WidgetConfig(WidgetKind.LIST, providers.toList(), intervalMinutes = minutes)

class RefreshPolicyTest {
    private val zai = ProviderId.ZAI
    private val deepSeek = ProviderId.DEEPSEEK
    private val accounts = mapOf(zai to Account(0), deepSeek to Account(0))

    private fun state(vararg widgets: WidgetConfig, usage: Map<ProviderId, UsageRecord> = emptyMap()) =
        AppState(accounts, usage, widgets.withIndex().associate { it.index to it.value })

    @Test
    fun `battery saver doubles the interval`() {
        assertEquals(30, RefreshPolicy.effectiveMinutes(30, batterySaver = false))
        assertEquals(60, RefreshPolicy.effectiveMinutes(30, batterySaver = true))
        val state = state(widget(15, zai), widget(60, deepSeek))
        assertEquals(15, RefreshPolicy.periodMinutes(state, batterySaver = false))
        assertEquals(30, RefreshPolicy.periodMinutes(state, batterySaver = true))
        assertEquals(mapOf(zai to 30, deepSeek to 120), RefreshPolicy.intervals(state, batterySaver = true))
    }

    @Test
    fun `widgets that share a provider use the shortest interval`() {
        val state = state(widget(60, zai, deepSeek), widget(15, zai))
        assertEquals(mapOf(zai to 15, deepSeek to 60), RefreshPolicy.intervals(state, batterySaver = false))
    }

    @Test
    fun `nothing is polled without widgets, accounts or a working key`() {
        assertNull(RefreshPolicy.periodMinutes(state(), batterySaver = false))
        assertNull(RefreshPolicy.periodMinutes(state(widget(15)), batterySaver = false))
        assertNull(RefreshPolicy.periodMinutes(state(widget(15, ProviderId.COPILOT)), batterySaver = false))
        val rejected = mapOf(zai to UsageRecord(error = UsageError.SIGN_IN))
        assertNull(RefreshPolicy.periodMinutes(state(widget(15, zai), usage = rejected), batterySaver = false))
    }

    @Test
    fun `a provider is due when its interval has about passed`() {
        val now = 1_000 * MINUTE
        fun due(minutesAgo: Int, batterySaver: Boolean = false): Boolean {
            val usage = mapOf(zai to UsageRecord(attemptedAt = now - minutesAgo * MINUTE))
            return zai in RefreshPolicy.due(state(widget(15, zai), usage = usage), batterySaver, now)
        }
        assertEquals(false, due(5))
        // JobScheduler may run a 15-minute job a quarter early.
        assertEquals(true, due(12))
        assertEquals(true, due(15))
        // The first run after battery saver was switched on comes at the old pace and has to wait.
        assertEquals(false, due(15, batterySaver = true))
        assertEquals(true, due(30, batterySaver = true))
        // The clock was set back.
        assertEquals(true, due(-60))
    }

    @Test
    fun `each provider keeps its own pace`() {
        val now = 1_000 * MINUTE
        val usage = listOf(zai, deepSeek).associateWith { UsageRecord(attemptedAt = now - 15 * MINUTE) }
        val state = state(widget(15, zai), widget(60, deepSeek), usage = usage)
        assertEquals(setOf(zai), RefreshPolicy.due(state, batterySaver = false, now))
    }
}

class UsageRepositoryTest {
    private val zai = ProviderId.ZAI
    private val report = UsageReport(listOf(Meter(UsageWindow.WEEKLY, 10.0)))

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

    private val store = MemoryStore(AppState(accounts = mapOf(zai to Account(connectedAt = 1))))
    private val credentials = MemoryCredentials().apply { keys[zai.keyName] = "secret" }
    private var online = true
    private var time = 1_000_000L

    private fun TestScope.repository(adapter: UsageAdapter) = UsageRepository(
        store, credentials, Http { _, _, _ -> HttpResult(200, "{}") }, this, { online }, { time }, { adapter },
    )

    @Test
    fun `refreshes at the same time share one request`() = runTest {
        var requests = 0
        val answer = CompletableDeferred<Unit>()
        val repository = repository { _, _ ->
            requests++
            answer.await()
            report
        }
        val calls = List(3) { async { repository.refresh(listOf(zai)) } }
        runCurrent()
        assertEquals(setOf(zai), repository.refreshing.value)
        answer.complete(Unit)
        calls.forEach { it.await() }
        assertEquals(1, requests)
        assertEquals(report, store.data.value.usage[zai]?.report)
        assertEquals(emptySet<ProviderId>(), repository.refreshing.value)

        repository.refresh(listOf(zai))
        assertEquals(2, requests)
    }

    @Test
    fun `a failed refresh keeps the last good reading and its time`() = runTest {
        var error: UsageError? = null
        val repository = repository { _, _ -> error?.let { throw UsageException(it) } ?: report }
        repository.refresh(listOf(zai))
        time += 15 * MINUTE
        error = UsageError.UNAVAILABLE
        repository.refresh(listOf(zai))
        assertEquals(
            UsageRecord(report, fetchedAt = 1_000_000, attemptedAt = time, error = UsageError.UNAVAILABLE),
            store.data.value.usage[zai],
        )
        time += 15 * MINUTE
        error = null
        repository.refresh(listOf(zai))
        assertEquals(UsageRecord(report, fetchedAt = time, attemptedAt = time), store.data.value.usage[zai])
    }

    @Test
    fun `offline and missing keys don't reach the network`() = runTest {
        var requests = 0
        val repository = repository { _, _ -> requests++; report }
        online = false
        repository.refresh(listOf(zai))
        assertEquals(UsageError.OFFLINE, store.data.value.usage[zai]?.error)
        online = true
        credentials.keys.clear()
        repository.refresh(listOf(zai))
        assertEquals(UsageError.SIGN_IN, store.data.value.usage[zai]?.error)
        assertEquals(0, requests)
    }

    @Test
    fun `a connection that Android opens a moment later is used`() = runTest {
        val repository = UsageRepository(
            store, credentials, Http { _, _, _ -> HttpResult(200, "{}") }, this, { delay(500); true }, { time },
            { UsageAdapter { _, _ -> report } },
        )
        repository.refresh(listOf(zai))
        assertEquals(UsageRecord(report, fetchedAt = time, attemptedAt = time), store.data.value.usage[zai])
    }

    @Test
    fun `a pause the provider asked for is kept`() = runTest {
        var requests = 0
        val repository = repository { _, _ ->
            requests++
            throw UsageException(UsageError.RATE_LIMITED, retryAfterMillis = 10 * MINUTE)
        }
        repository.refresh(listOf(zai))
        time += 9 * MINUTE
        repository.refresh(listOf(zai))
        assertEquals(1, requests)
        time += MINUTE
        repository.refresh(listOf(zai))
        assertEquals(2, requests)
    }

    @Test
    fun `an answer for an account that is gone is dropped`() = runTest {
        val answer = CompletableDeferred<Unit>()
        val repository = repository { _, _ -> answer.await(); report }
        val call = async { repository.refresh(listOf(zai)) }
        runCurrent()
        repository.disconnect(zai)
        answer.complete(Unit)
        call.await()
        assertEquals(AppState(), store.data.value)
        assertNull(credentials.get(zai.keyName))
    }

    @Test
    fun `only a key that works is saved`() = runTest {
        val repository = repository { request, _ ->
            if (request.key == "good") report else throw UsageException(UsageError.SIGN_IN)
        }
        assertEquals(UsageError.SIGN_IN, repository.connect(ProviderId.DEEPSEEK, "bad", null))
        assertNull(credentials.get(ProviderId.DEEPSEEK.keyName))
        assertNull(repository.connect(ProviderId.DEEPSEEK, "good", null))
        assertEquals("good", credentials.get(ProviderId.DEEPSEEK.keyName))
        assertEquals(report, store.data.value.usage[ProviderId.DEEPSEEK]?.report)
    }

    @Test
    fun `the account's identity is looked up once per key`() = runTest {
        val seen = mutableListOf<String?>()
        val repository = repository { request, _ -> seen += request.identity; report.copy(identity = "monalisa") }
        repository.refresh(listOf(zai))
        repository.refresh(listOf(zai))
        repository.connect(zai, "other", null)
        assertEquals(listOf(null, "monalisa", null), seen)
    }
}
