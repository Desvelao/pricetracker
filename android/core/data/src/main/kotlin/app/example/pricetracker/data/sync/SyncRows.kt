package app.example.pricetracker.data.sync

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** JSON for sync payloads: the backup row classes, with defaults written out and unknown keys ignored. */
internal object SyncRows {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun <T> encode(ser: KSerializer<T>, value: T): JsonObject = json.encodeToJsonElement(ser, value) as JsonObject

    /** Parses an untrusted payload. Returns null when it cannot be used. */
    fun <T> parse(ser: KSerializer<T>, obj: JsonObject): T? = runCatching { json.decodeFromJsonElement(ser, obj) }.getOrNull()
}
