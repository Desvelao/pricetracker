package app.example.pricetracker.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import app.example.pricetracker.data.repo.AfterTrip
import app.example.pricetracker.data.repo.Settings
import dev.synckit.android.EntityAdapter
import dev.synckit.android.LocalRecord
import dev.synckit.android.Outbox
import dev.synckit.android.RemoteRecord
import dev.synckit.android.ServerRef
import dev.synckit.android.inTransaction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The settings that change what the data means, and so are the account's rather than the phone's: currency, the
 * stale-price threshold and the default after-trip mode. They sync as one `prefs` record per account (id
 * `prefs_<userId>`, personal space of the home server, not shareable). Display preferences (theme, sorts, grouping,
 * row style), keep-receipt-photos, the active shopping trip and the last backup time stay on each phone.
 */
data class SharedSettings(val currency: String, val staleDays: Int, val defaultAfterTrip: String) {
    fun fields(): JsonObject = JsonObject(
        mapOf("currency" to JsonPrimitive(currency), "staleDays" to JsonPrimitive(staleDays), "defaultAfterTrip" to JsonPrimitive(defaultAfterTrip)),
    )

    companion object {
        fun of(s: Settings) = SharedSettings(s.currency, s.staleDays, s.defaultAfterTrip.name)
    }
}

/**
 * Bookkeeping of the `prefs` record, in `pt_state` (it has no Room table: settings live in DataStore, which cannot be
 * written inside synckit's transaction). A pulled record is kept as `prefs_remote` and applied after the sync
 * ([takeRemote]); `prefs_shadow` is what the server last had, so only real changes are pushed and applied values are
 * not echoed back. Nothing is pushed before the first sync with the home server ([READY]): an account that already has
 * settings keeps them, and a new one gets this phone's.
 */
object Prefs {
    const val TYPE = "prefs"
    private const val ID = "prefs_id"
    private const val SEQ = "prefs_seq"
    private const val SPACE = "prefs_space"
    private const val SHADOW = "prefs_shadow"
    private const val REMOTE = "prefs_remote"
    const val READY = "prefs_ready"
    private val KEYS = listOf(ID, SEQ, SPACE, SHADOW, REMOTE, READY)
    private val json = Json { ignoreUnknownKeys = true }
    private val CURRENCY = Regex("[A-Z]{3}")

    fun idFor(userId: String) = "prefs_$userId"

    /** The valid shared fields of a pulled payload (untrusted); the rest is dropped. */
    fun clean(fields: JsonObject): JsonObject = JsonObject(buildMap {
        (fields["currency"] as? JsonPrimitive)?.takeIf { it.isString && CURRENCY.matches(it.content) }?.let { put("currency", it) }
        (fields["staleDays"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()?.takeIf { it in 1..3650 }
            ?.let { put("staleDays", JsonPrimitive(it)) }
        (fields["defaultAfterTrip"] as? JsonPrimitive)?.takeIf { it.isString && it.content in AfterTrip.entries.map(AfterTrip::name) }
            ?.let { put("defaultAfterTrip", it) }
    })

    private fun obj(db: SupportSQLiteDatabase, key: String): JsonObject? =
        SyncMeta.state(db, key)?.let { runCatching { json.parseToJsonElement(it) as JsonObject }.getOrNull() }

    /**
     * Queues the fields of [current] that differ from what the server has, on the home connection [server] in the
     * personal space [personal]. Returns whether anything was queued.
     */
    fun recordLocal(db: SupportSQLiteDatabase, id: String, personal: String, server: String, current: SharedSettings, now: Long): Boolean =
        db.inTransaction {
            if (!SyncMeta.flag(this, READY)) return@inTransaction false
            val shadow = obj(this, SHADOW).takeIf { SyncMeta.state(this, ID) == id } ?: JsonObject(emptyMap())
            val all = current.fields()
            val changed = all.filter { (k, v) -> shadow[k] != v }
            if (changed.isEmpty()) return@inTransaction false
            val seq = SyncMeta.state(this, SEQ)?.toLongOrNull() ?: 0
            val stamps = if (seq == 0L) mapOf("id" to JsonPrimitive(id), "createdAt" to JsonPrimitive(now)) else emptyMap()
            Outbox.record(this, TYPE, id, personal, JsonObject(changed + stamps + ("updatedAt" to JsonPrimitive(now))), seq, server = server)
            SyncMeta.setState(this, ID, id)
            SyncMeta.setState(this, SHADOW, JsonObject(shadow + all).toString())
            true
        }

    /** The pulled settings not applied yet (and forgets them), or null. */
    fun takeRemote(db: SupportSQLiteDatabase): JsonObject? = db.inTransaction {
        obj(this, REMOTE).also { SyncMeta.setState(this, REMOTE, null) }
    }

    /** Puts back what [takeRemote] returned when applying it failed. */
    fun keepRemote(db: SupportSQLiteDatabase, fields: JsonObject) = SyncMeta.setState(db, REMOTE, fields.toString())

    /** Forgets the record (sign-out of the home server, or a new home): the next home starts as a first sign-in. */
    fun forget(db: SupportSQLiteDatabase) = KEYS.forEach { SyncMeta.setState(db, it, null) }

    internal fun put(db: SupportSQLiteDatabase, record: RemoteRecord, server: ServerRef) {
        if (SyncMeta.home(db) != server.id) return // another account's settings are not this phone's
        val fields = clean(record.fields)
        SyncMeta.setState(db, ID, record.id)
        SyncMeta.setState(db, SEQ, record.serverSeq.toString())
        SyncMeta.setState(db, SPACE, record.spaceId)
        SyncMeta.setState(db, SHADOW, JsonObject((obj(db, SHADOW) ?: JsonObject(emptyMap())) + fields).toString())
        if (fields.isNotEmpty()) SyncMeta.setState(db, REMOTE, fields.toString())
    }

    internal fun meta(db: SupportSQLiteDatabase, server: ServerRef, id: String): Pair<Long, String?>? {
        if (SyncMeta.home(db) != server.id || SyncMeta.state(db, ID) != id) return null
        val seq = SyncMeta.state(db, SEQ)?.toLongOrNull() ?: return null
        return seq to SyncMeta.state(db, SPACE)
    }

    /** The server no longer has the record: the next change sends it whole again. */
    internal fun drop(db: SupportSQLiteDatabase) = listOf(SEQ, SPACE, SHADOW).forEach { SyncMeta.setState(db, it, null) }

    internal fun space(db: SupportSQLiteDatabase): String? = SyncMeta.state(db, SPACE)
    internal fun id(db: SupportSQLiteDatabase): String? = SyncMeta.state(db, ID)
}

/** synckit's view of the `prefs` record (see [Prefs]). */
class PrefsAdapter : EntityAdapter {
    override val type = Prefs.TYPE

    override fun applyRemote(db: SupportSQLiteDatabase, record: RemoteRecord) = applyRemote(db, ServerRef.DEFAULT, record)
    override fun applyRemote(db: SupportSQLiteDatabase, server: ServerRef, record: RemoteRecord) = Prefs.put(db, record, server)

    override fun applyDelete(db: SupportSQLiteDatabase, id: String) = applyDelete(db, ServerRef.DEFAULT, id)
    override fun applyDelete(db: SupportSQLiteDatabase, server: ServerRef, id: String) {
        if (SyncMeta.home(db) == server.id && Prefs.id(db) == id) Prefs.drop(db)
    }

    override fun deleteSpace(db: SupportSQLiteDatabase, spaceId: String) = deleteSpace(db, ServerRef.DEFAULT, spaceId)
    override fun deleteSpace(db: SupportSQLiteDatabase, server: ServerRef, spaceId: String) {
        if (SyncMeta.home(db) == server.id && Prefs.space(db) == spaceId) Prefs.drop(db)
    }

    override fun unsynced(db: SupportSQLiteDatabase): List<LocalRecord> = emptyList()
    override fun unsynced(db: SupportSQLiteDatabase, server: ServerRef): List<LocalRecord> = emptyList()

    override fun meta(db: SupportSQLiteDatabase, id: String): Pair<Long, String?>? = meta(db, ServerRef.DEFAULT, id)
    override fun meta(db: SupportSQLiteDatabase, server: ServerRef, id: String): Pair<Long, String?>? = Prefs.meta(db, server, id)
}
