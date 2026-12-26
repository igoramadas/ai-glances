package net.ramadas.aiglances.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.io.OutputStream

/** Everything the app remembers except keys, in one small JSON file. */
fun createStateStore(context: Context): DataStore<AppState> = DataStoreFactory.create(
    serializer = StateSerializer,
    corruptionHandler = ReplaceFileCorruptionHandler { AppState() },
    produceFile = { context.dataStoreFile("state.json") },
)

internal object StateSerializer : Serializer<AppState> {
    private val json = Json { ignoreUnknownKeys = true }

    override val defaultValue = AppState()

    override suspend fun readFrom(input: InputStream): AppState = try {
        json.decodeFromString(AppState.serializer(), input.readBytes().decodeToString())
    } catch (e: SerializationException) {
        throw CorruptionException("Unreadable state file", e)
    }

    override suspend fun writeTo(t: AppState, output: OutputStream) =
        output.write(json.encodeToString(AppState.serializer(), t).encodeToByteArray())
}
