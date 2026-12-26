package net.ramadas.aiglances

import kotlinx.coroutines.test.runTest
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.HttpResult
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.providers.CompanionServer
import net.ramadas.aiglances.providers.Relay
import org.junit.Assert.assertEquals
import org.junit.Test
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
        CompanionServer.fetch(Relay.URL, code, now, http)
        null
    } catch (e: UsageException) {
        e.error
    }

    @Test
    fun opensTheUploadAndCountsItsAge() = runTest {
        // Forcing has no meaning here: the address stays the same.
        val reading = CompanionServer.fetch(Relay.URL, CODE, now, relay(), force = true).getValue(ProviderId.CLAUDE)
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
}
