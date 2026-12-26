package net.ramadas.aiglances

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.CredentialStore
import net.ramadas.aiglances.data.DEMO_ADDRESS
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.SetupLink
import net.ramadas.aiglances.data.StateSerializer
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.providers.CompanionServer
import net.ramadas.aiglances.providers.Relay
import net.ramadas.aiglances.refresh.UsageRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant

/** The code, token and upload were made by companion/src/relay.ts. */
private const val CODE = "relay_AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
private const val TOKEN = "aFVZil-FBTqq7X1OltkEdHC0kQ8LGbe2hjkvqy178H8"
private const val SEALED = "LybxUt7ggf_RUR8k6JQMs1MpMqZxwvuCxZ1j8hCSMZBPc941_5mIzOk5fz8cMZicSN2YlKGaKEbBXR-zKXc6mTYdnwsuimk0JZ1UQBWzeHghgUASQq0vml6jXD0GsIXjn-oVRJXUd9qHCHiNqeZafusPdWGPXdifH9jWG7K6Y14nWaEwCyen8A8gsrAZM4pLQ6NvlQ0AtJHZwXr2iuey_Y3PccY8Q6ZtPu2bKuOqXA2qmQZkwYZBjsEQBXrxA6YtDNEP7SvfCgmUP08k20k7fB8090NE"

class RelayTest {
    private val now = Instant.parse("2026-12-23T13:00:00Z").toEpochMilli()

    private fun relay(age: Int = 60, data: String = SEALED, status: Int = 200) = Http { url, headers, _ ->
        assertEquals("${Relay.URL}/v1/usage", url)
        assertEquals("Bearer $TOKEN", headers["Authorization"])
        HttpResult(status, """{"version":1,"age":$age,"data":"$data"}""")
    }

    private suspend fun failure(http: Http, code: String = CODE): UsageError? = try {
        CompanionServer.fetch(Relay.URL, code, isRelay = true, now, http)
        null
    } catch (e: UsageException) {
        e.error
    }

    @Test
    fun opensTheUploadAndCountsItsAge() = runTest {
        // Forcing has no meaning here: the address stays the same.
        val reading = CompanionServer.fetch(Relay.URL, CODE, isRelay = true, now, relay(), force = true).getValue(ProviderId.CLAUDE)
        assertEquals(42.0, reading.report!!.meters.single().percent!!, 0.0)
        assertEquals(now - 3 * 60_000, reading.readAt)
    }

    @Test
    fun refusesWhatItCannotTrust() = runTest {
        assertEquals(UsageError.UNAVAILABLE, failure(relay(status = 404)))
        assertEquals(UsageError.UNAVAILABLE, failure(relay(age = 3601)))
        assertEquals(UsageError.UNREADABLE, failure(relay(data = SEALED.replaceRange(40, 41, "A"))))
        assertEquals(UsageError.UNREADABLE, failure(relay(data = "AAAA")))
        assertEquals(UsageError.SIGN_IN, failure(relay(), code = "relay_short"))
        assertEquals(true, Relay.isValid(CODE))
        assertEquals(false, Relay.isValid(CODE.removePrefix("relay_")))
    }

    @Test
    fun onlyTheLinkSaysThatItIsForTheRelay() {
        fun isRelay(more: String) = SetupLink.parse("aiglances://server?url=nas&token=$CODE$more")?.isRelay
        assertEquals(true, isRelay("&mode=relay"))
        assertEquals(false, isRelay(""))
        // From a newer server. Guessing could send the token where it must not go.
        listOf("&mode=", "&mode=direct", "&mode=RELAY", "&mode=%zz").forEach { assertNull(it, isRelay(it)) }
    }
}

/** How a saved server is asked depends on its saved mode, never on what its token looks like. */
class RelayModeTest {
    private val store = object : DataStore<AppState> {
        override val data = MutableStateFlow(AppState())
        override suspend fun updateData(transform: suspend (t: AppState) -> AppState): AppState = transform(data.value).also { data.value = it }
    }
    private val credentials = object : CredentialStore {
        val keys = mutableMapOf<String, String>()
        override fun get(name: String) = keys[name]
        override fun set(name: String, key: String) { keys[name] = key }
        override fun remove(name: String) { keys -= name }
    }
    private val now = Instant.parse("2026-12-23T13:00:00Z").toEpochMilli()
    private val requested = mutableListOf<Pair<String, String?>>()
    private val state get() = store.data.value

    /** Answers a derived token like the relay does, and any other one like a server. */
    private fun TestScope.repository() = UsageRepository(store, credentials, Http { url, headers, _ ->
        requested += url to headers["Authorization"]?.removePrefix("Bearer ")
        HttpResult(
            200,
            if (requested.last().second == TOKEN) """{"version":1,"age":60,"data":"$SEALED"}"""
            else """{"version":1,"generatedAt":"2026-12-23T12:00:00Z","providers":[]}""",
        )
    }, this, { true }, { now })

    private suspend fun saved(): AppState =
        StateSerializer.readFrom(ByteArrayOutputStream().also { StateSerializer.writeTo(state, it) }.toByteArray().inputStream())

    @Test
    fun aServersOwnTokenIsSentAsItIs() = runTest {
        for (token in listOf(CODE, "relay_my-own-token-of-32-characters-or-more")) {
            requested.clear()
            val repository = repository()
            assertNull(repository.connectServer("http://nas:8377", token))
            repository.refreshServer(force = true)
            assertEquals(listOf("http://nas:8377/v1/usage" to token, "http://nas:8377/v1/usage?refresh=1" to token), requested)
            assertEquals(false, saved().server?.isRelay)
            assertEquals(now, state.server?.fetchedAt)
        }
    }

    @Test
    fun theRelayStaysOneInTheFileAndAfterTheDemo() = runTest {
        val url = "https://relay.example.com"
        val repository = repository()
        assertNull(repository.connectServer(url, CODE, isRelay = true))
        val real = state
        assertEquals(true, real.server?.isRelay)
        assertEquals(now - 3 * 60_000, real.server?.fetchedAt)
        assertEquals(real, saved())
        repository.connectServer(DEMO_ADDRESS, "")
        assertEquals(false, state.server?.isRelay)
        assertEquals(state, saved())
        repository.leaveDemo()
        assertEquals(real, state)
        repository.refreshServer(force = true)
        assertEquals(List(2) { "$url/v1/usage" to TOKEN }, requested)
        assertEquals(now - 3 * 60_000, state.server?.fetchedAt)
    }

    @Test
    fun ourRelayNeverGetsTheCodeItself() = runTest {
        val repository = repository()
        assertEquals(UsageError.SIGN_IN, repository.connectServer(Relay.URL, "relay_my-own-token-of-32-characters-or-more"))
        assertNull(repository.connectServer(Relay.URL, CODE))
        assertEquals(listOf("${Relay.URL}/v1/usage" to TOKEN), requested)
        assertEquals(true, state.server?.isRelay)
    }

    @Test
    fun aServerFromBeforeTheRelayIsReadAsItWas() = runTest {
        val server = """{"url":"http://nas:8377","connectedAt":1,"fetchedAt":2,"missing":{"META":"Why"}}"""
        val old = StateSerializer.readFrom("""{"server":$server,"paused":{"server":$server,"accounts":{},"usage":{}}}""".byteInputStream())
        for (read in listOf(old.server, old.paused?.server)) {
            assertEquals("http://nas:8377", read?.url)
            assertEquals(mapOf(ProviderId.META to "Why"), read?.missing)
            assertEquals(false, read?.isRelay)
        }
    }
}
