package net.ramadas.aiglances.providers

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.getJson
import java.security.GeneralSecurityException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The server's answer by way of the relay, which only has it encrypted. The token it gets and the key it doesn't are
 * both derived from the relay code, like in companion/src/relay.ts.
 */
object Relay {
    const val URL = "https://relay.aiglances.ramadas.net"
    private const val PREFIX = "relay_"

    /** A computer that is running uploads at least every 15 minutes. */
    private const val MAX_AGE_SECONDS = 60 * 60
    private val CODE = Regex("$PREFIX[A-Za-z0-9_-]{43}")

    /** Whether [token] is meant as a relay code, not as a server's token. */
    fun isCode(token: String) = token.startsWith(PREFIX)

    /** Whether [token] is a whole relay code. */
    fun isValid(token: String) = CODE.matches(token)

    /** The server's JSON and how many seconds ago it was uploaded. */
    suspend fun fetch(url: String, code: String, http: Http): Pair<JsonObject, Long> {
        if (!isValid(code)) throw UsageException(UsageError.SIGN_IN)
        val secret = Base64.getUrlDecoder().decode(code.removePrefix(PREFIX))
        val answer = try {
            http.getJson("$url/v1/usage", Base64.getUrlEncoder().withoutPadding().encodeToString(derive(secret, "token")))
        } catch (e: UsageException) {
            // Nothing was uploaded under this code, or not for a day.
            throw if (e.error == UsageError.NO_ACCESS) UsageException(UsageError.UNAVAILABLE) else e
        }
        if (answer.number("version") != 1.0) unreadable()
        val age = answer.number("age")?.toLong() ?: unreadable()
        if (age > MAX_AGE_SECONDS) throw UsageException(UsageError.UNAVAILABLE)
        val text = open(derive(secret, "key"), answer.text("data") ?: unreadable())
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        return (root ?: unreadable()) to age.coerceAtLeast(0)
    }

    /** HKDF-SHA256 without a salt, one block long. */
    private fun derive(secret: ByteArray, use: String): ByteArray {
        fun hmac(key: ByteArray, data: ByteArray) =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
        return hmac(hmac(ByteArray(32), secret), "ai-glances relay $use".encodeToByteArray() + 1.toByte())
    }

    private fun open(key: ByteArray, sealed: String): String = try {
        val bytes = Base64.getUrlDecoder().decode(sealed)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD("ai-glances-relay-v1".encodeToByteArray())
        cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    } catch (_: GeneralSecurityException) {
        unreadable()
    } catch (_: IllegalArgumentException) {
        unreadable()
    }
}
