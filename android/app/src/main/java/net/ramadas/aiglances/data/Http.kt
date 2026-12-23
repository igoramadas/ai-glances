package net.ramadas.aiglances.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

class HttpResult(val status: Int, val body: String, val retryAfterSeconds: Long? = null)

fun interface Http {
    /** @throws IOException when there was no answer. */
    suspend fun get(url: String, headers: Map<String, String>): HttpResult
}

/** Plain HTTP was refused, because the address is outside private networks. */
class CleartextException : IOException("Plain HTTP is only for private networks")

/** Platform HTTP. Redirects are not followed, so a key can't end up at another host. */
object PlatformHttp : Http {
    /** Shorter than reading: away from home, a server on the home network doesn't answer at all. */
    private const val CONNECT_TIMEOUT = 8_000
    private const val READ_TIMEOUT = 15_000
    private const val MAX_BODY = 1_000_000

    override suspend fun get(url: String, headers: Map<String, String>): HttpResult = runInterruptible(Dispatchers.IO) {
        val target = URL(url)
        // Android can only allow plain HTTP for names known in advance (see network_security_config.xml), so the limit
        // to private networks is here. It is checked every time, because a name can move to another address.
        if (target.protocol != "https" && !InetAddress.getAllByName(target.host.trim('[', ']')).all { it.isPrivate }) {
            throw CleartextException()
        }
        val connection = target.openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT
        connection.readTimeout = READ_TIMEOUT
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        headers.forEach(connection::setRequestProperty)
        val status = connection.responseCode
        // Reading the body to its end and closing it, instead of disconnecting, lets the next call to the same
        // host reuse the connection.
        val body = (if (status < 400) connection.inputStream else connection.errorStream)?.use { stream ->
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                bytes.write(buffer, 0, count)
                if (bytes.size() > MAX_BODY) throw IOException("Response too large")
            }
            bytes.toByteArray().decodeToString()
        }
        HttpResult(status, body.orEmpty(), connection.getHeaderField("Retry-After")?.toLongOrNull())
    }
}

private val json = Json { ignoreUnknownKeys = true }

/** Gets [url] with [key] as the bearer token, turning every failure into a [UsageException]. */
suspend fun Http.getJson(url: String, key: String, headers: Map<String, String> = emptyMap()): JsonObject {
    if (key.isEmpty() || key.any { it !in '\u0021'..'\u007e' }) throw UsageException(UsageError.SIGN_IN)
    val result = try {
        get(
            url,
            mapOf(
                "Authorization" to "Bearer $key",
                "Accept" to "application/json",
                "User-Agent" to "AIGlances/${BuildConfig.VERSION_NAME}",
            ) + headers,
        )
    } catch (_: CleartextException) {
        throw UsageException(UsageError.INSECURE)
    } catch (_: IOException) {
        throw UsageException(UsageError.UNAVAILABLE)
    }
    when (result.status) {
        in 200..299 -> Unit
        401 -> throw UsageException(UsageError.SIGN_IN)
        403, 404 -> throw UsageException(UsageError.NO_ACCESS)
        429 -> throw UsageException(UsageError.RATE_LIMITED, result.retryAfterSeconds?.times(1000))
        else -> throw UsageException(UsageError.UNAVAILABLE)
    }
    return try {
        json.parseToJsonElement(result.body) as? JsonObject
    } catch (_: SerializationException) {
        null
    } ?: throw UsageException(UsageError.UNREADABLE)
}
