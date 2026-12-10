package app.example.pricetracker.sync

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.example.pricetracker.data.backup.RowLimits
import app.example.pricetracker.data.sync.SyncCodec
import dev.synckit.android.ConnectionMode
import dev.synckit.android.RemoteRecord
import dev.synckit.android.ServerRef
import dev.synckit.protocol.model.AttachmentRef
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Records pulled while their type is paused ([SyncScope]): kept in `pt_paused_record` (the newest version of each),
 * not written to the app's tables, and applied when the type is turned back on ([replay]). synckit's cursor has moved
 * past them by then, and it has no public way to pull again, so they are kept here instead.
 */
object Paused {
    private val json = Json { ignoreUnknownKeys = true }
    private val refs = ListSerializer(AttachmentRef.serializer())

    class Record(
        val type: String, val id: String, val serverId: String, val spaceId: String?, val serverSeq: Long,
        val fields: JsonObject?, val attachments: List<AttachmentRef>, val updatedBy: String?, val deleted: Boolean,
    )

    fun park(db: SupportSQLiteDatabase, server: ServerRef, record: RemoteRecord) =
        put(db, record.type, record.id, server.id, record.spaceId, record.serverSeq, record.fields.toString(), json.encodeToString(refs, record.attachments), record.updatedBy, false)

    fun parkDelete(db: SupportSQLiteDatabase, server: ServerRef, type: String, id: String) {
        val meta = SyncMeta.get(db, type, id)
        put(db, type, id, server.id, meta?.spaceId, meta?.serverSeq ?: 0, null, null, null, true)
    }

    private fun put(
        db: SupportSQLiteDatabase, type: String, id: String, server: String, space: String?, seq: Long,
        payload: String?, attachments: String?, updatedBy: String?, deleted: Boolean,
    ) {
        db.execSQL("DELETE FROM pt_paused_record WHERE type = ? AND id = ?", arrayOf(type, id))
        db.execSQL(
            "INSERT INTO pt_paused_record (type, id, server_id, space_id, server_seq, payload, attachments, updated_by, deleted) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(type, id, server, space, seq, payload, attachments, updatedBy, if (deleted) 1 else 0),
        )
    }

    /** Leaving a space drops what was parked for it too. */
    fun dropSpace(db: SupportSQLiteDatabase, type: String, spaceId: String, server: String) {
        db.execSQL("DELETE FROM pt_paused_record WHERE type = ? AND space_id = ? AND server_id = ?", arrayOf(type, spaceId, server))
    }

    fun count(db: SupportSQLiteDatabase): Int = db.query("SELECT COUNT(*) FROM pt_paused_record").use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** The parked records of [types]. */
    fun of(db: SupportSQLiteDatabase, types: Collection<String>): List<Record> {
        if (types.isEmpty()) return emptyList()
        val marks = types.joinToString(",") { "?" }
        return db.query(
            "SELECT type, id, server_id, space_id, server_seq, payload, attachments, updated_by, deleted FROM pt_paused_record WHERE type IN ($marks)",
            types.toTypedArray(),
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(Record(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4),
                    c.getString(5)?.let { runCatching { json.parseToJsonElement(it) as JsonObject }.getOrNull() },
                    c.getString(6)?.let { runCatching { json.decodeFromString(refs, it) }.getOrNull() }.orEmpty(),
                    c.getString(7), c.getInt(8) == 1,
                ))
            }
        }
    }

    /**
     * Applies [records] (from [of]) through their adapters, now that their types sync again. [locals] are the current
     * payloads of those rows, read before the transaction (`SyncCodec.Table.load`). A field edited on this phone during
     * the pause (it differs from what the server last had) is written back over the server's version, as this phone's
     * later push would win; the caller queues the rows, so those edits are then sent. Runs inside the caller's
     * transaction.
     */
    fun replay(
        db: SupportSQLiteDatabase, records: List<Record>, locals: Map<Pair<String, String>, JsonObject>,
        adapterFor: (String) -> TableAdapter?, maxTime: Long,
    ): Int {
        var n = 0
        for (r in records) {
            val adapter = adapterFor(r.type)
            val table = SyncCodec.byType[r.type]
            if (adapter == null || table == null) continue
            val server = ServerRef(r.serverId, ConnectionMode.ACCOUNT)
            if (r.deleted) {
                adapter.applyDelete(db, server, r.id)
            } else if (r.fields != null && r.spaceId != null) {
                val local = locals[r.type to r.id]
                val shadow = SyncMeta.get(db, r.type, r.id)?.shadow
                val edited = when {
                    local == null -> emptyMap()
                    shadow == null -> local // never confirmed by the server: all of it is this phone's
                    else -> local.filter { (k, v) -> shadow[k] != v }
                }
                adapter.applyRemote(db, server, RemoteRecord(r.type, r.id, r.spaceId, r.serverSeq, r.fields, r.attachments, r.updatedBy))
                if (edited.isNotEmpty()) {
                    table.decode(r.id, JsonObject(r.fields + edited), maxTime)?.let { values ->
                        SyncMeta.applying(db) { db.update(table.table, SQLiteDatabase.CONFLICT_NONE, values, "id = ?", arrayOf(r.id)) }
                    }
                }
            }
            db.execSQL("DELETE FROM pt_paused_record WHERE type = ? AND id = ?", arrayOf(r.type, r.id))
            n++
        }
        return n
    }

    /** The upper bound for pulled times, as the adapters use it. */
    fun maxTime(now: Long) = now + RowLimits.TIME_TOLERANCE_MILLIS
}
