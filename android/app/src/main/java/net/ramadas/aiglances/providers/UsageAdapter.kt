package net.ramadas.aiglances.providers

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageReport
import java.time.DateTimeException
import java.time.Instant

class UsageRequest(
    val key: String,
    val now: Long,
    /** [UsageReport.identity] of the previous reading with this key. */
    val identity: String? = null,
    val monthlyAllowance: Int? = null,
)

/**
 * Reads one provider's usage. Everything a provider can change without notice (address, response shape) stays inside
 * its adapter. Figures are passed on as reported and never estimated.
 */
fun interface UsageAdapter {
    /** @throws UsageException for every expected failure. */
    suspend fun fetch(request: UsageRequest, http: Http): UsageReport
}

internal fun unreadable(): Nothing = throw UsageException(UsageError.UNREADABLE)

internal fun JsonObject.obj(name: String): JsonObject? = get(name) as? JsonObject
internal fun JsonObject.array(name: String): JsonArray? = get(name) as? JsonArray
internal fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.boolean(name: String): Boolean? = (get(name) as? JsonPrimitive)?.booleanOrNull

/** A finite number, also when the provider sends it as a string. */
internal fun JsonObject.number(name: String): Double? =
    (get(name) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

/** An ISO 8601 text or an epoch in milliseconds. Zero means "no reset scheduled". */
internal fun JsonElement?.asInstant(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    primitive.doubleOrNull?.let { millis -> return millis.toLong().takeIf { it > 0 } }
    return try {
        primitive.contentOrNull?.let { Instant.parse(it).toEpochMilli() }
    } catch (_: DateTimeException) {
        null
    }
}
