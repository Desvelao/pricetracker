package app.example.pricetracker.sync

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import app.example.pricetracker.data.backup.RowLimits
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import dev.synckit.android.EntityAdapter
import dev.synckit.android.LocalRecord
import dev.synckit.android.ConnectionMode
import dev.synckit.android.RemoteRecord
import dev.synckit.android.ServerRef
import kotlinx.serialization.json.JsonPrimitive

/**
 * synckit's view of one synced table. It runs inside synckit's transaction on the app database, with plain SQL (no
 * Room DAOs). Pulled rows are written with the sync triggers off ([SyncMeta.applying]), so they are not sent back.
 *
 * [unsynced] is empty: rows that never synced reach synckit through [OutboxDrain] (a first upload queues them), which
 * also picks their space and attaches photos (product photos, and receipt photos when that is turned on).
 *
 * Several servers: synckit names the connection ([ServerRef]); the meta row records it. A connection only sees and
 * deletes rows it synced, so one server's sync never touches another's. The methods without a server are the default
 * connection's (tests, and synckit before multi-server).
 */
class TableAdapter(
    private val table: SyncCodec.Table<*, *>,
    private val time: TimeSource,
    /** What this phone syncs: a paused type's records are parked ([Paused]), not applied. */
    private val scope: () -> SyncScope = { SyncScope.DEFAULT },
) : EntityAdapter {
    override val type: String = table.type

    override fun applyRemote(db: SupportSQLiteDatabase, record: RemoteRecord) = applyRemote(db, ServerRef.DEFAULT, record)
    override fun applyDelete(db: SupportSQLiteDatabase, id: String) = applyDelete(db, ServerRef.DEFAULT, id)
    override fun deleteSpace(db: SupportSQLiteDatabase, spaceId: String) = deleteSpace(db, ServerRef.DEFAULT, spaceId)
    override fun meta(db: SupportSQLiteDatabase, id: String): Pair<Long, String?>? = meta(db, ServerRef.DEFAULT, id)

    override fun applyRemote(db: SupportSQLiteDatabase, server: ServerRef, record: RemoteRecord) {
        // A feed's records are other people's (or this account's published copies): kept apart, read-only. Everything a
        // public connection pulls is a feed.
        if (server.mode == ConnectionMode.PUBLIC || Spaces.isFeed(db, record.spaceId)) { FeedRecords.put(db, record, server.id); return }
        if (!scope().syncs(type)) { Paused.park(db, server, record); return }
        val maxTime = time.nowMillis() + RowLimits.TIME_TOLERANCE_MILLIS
        // An unusable payload (invalid, or from another client) is skipped; the next version of it may be fine.
        val values = table.decode(record.id, record.fields, maxTime) ?: return
        table.updatedAtOf(record.fields)?.let(time::observe)
        SyncMeta.applying(db) {
            if (db.update(table.table, SQLiteDatabase.CONFLICT_NONE, values, "id = ?", arrayOf(record.id)) == 0) {
                db.insert(table.table, SQLiteDatabase.CONFLICT_NONE, values)
            }
        }
        val old = SyncMeta.get(db, type, record.id)
        var photoStamp = old?.photoStamp
        var photoSha = old?.photoSha
        if (type == "product") {
            val photo = record.attachments.firstOrNull { it.name == PHOTO }
            val stamp = (record.fields["photoUpdatedAt"] as? JsonPrimitive)?.content?.toLongOrNull()
            if (photo != null) {
                if (photo.sha256 != old?.photoSha) {
                    db.execSQL("DELETE FROM pt_photo_pending WHERE product_id = ?", arrayOf(record.id))
                    db.execSQL(
                        "INSERT INTO pt_photo_pending (product_id, sha256, size, mime_type, server_id) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any?>(record.id, photo.sha256, photo.size, photo.mimeType, server.id),
                    )
                }
                photoSha = photo.sha256
                photoStamp = stamp
            } else {
                photoSha = null
                // No photo on the server: only forget our upload stamp if the row says there is none either (another
                // phone may have a photo it has not uploaded yet).
                if (stamp == null) photoStamp = null
                db.execSQL("DELETE FROM pt_photo_pending WHERE product_id = ?", arrayOf(record.id))
            }
        }
        if (type == "purchase") {
            val receipt = record.attachments.firstOrNull { it.name == RECEIPT }
            if (receipt != null) {
                // A new photo (not the echo of this phone's own upload) waits for afterSync, which fetches it only while
                // receipt photo sync is on.
                if (receipt.sha256 != old?.photoSha) {
                    db.execSQL("DELETE FROM pt_receipt_pending WHERE purchase_id = ?", arrayOf(record.id))
                    db.execSQL(
                        "INSERT INTO pt_receipt_pending (purchase_id, sha256, size, mime_type, server_id) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any?>(record.id, receipt.sha256, receipt.size, receipt.mimeType, server.id),
                    )
                    photoStamp = null // in step again once downloaded
                }
                photoSha = receipt.sha256
            } else {
                // Removed on another phone: a photo this phone had in step with the server goes too (the file is swept
                // after the sync). The row's updatedAt stays, so the removal does not look like a newer edit.
                if (old?.photoSha != null && old.photoStamp != null) {
                    SyncMeta.applying(db) { db.execSQL("UPDATE purchase SET photoUpdatedAt = NULL WHERE id = ?", arrayOf(record.id)) }
                    photoStamp = null
                }
                if (old?.photoSha != null) photoSha = null
                db.execSQL("DELETE FROM pt_receipt_pending WHERE purchase_id = ?", arrayOf(record.id))
            }
        }
        SyncMeta.put(db, type, record.id, SyncMeta.Meta(record.serverSeq, record.spaceId, record.fields, photoStamp, photoSha, server.id))
    }

    /** The server deleted the record, or refused this phone's version of it: the row goes. */
    override fun applyDelete(db: SupportSQLiteDatabase, server: ServerRef, id: String) {
        if (FeedRecords.meta(db, type, id, server.id) != null) { FeedRecords.delete(db, type, id); return }
        // A row another server syncs is not this server's to delete.
        SyncMeta.get(db, type, id)?.let { if (it.serverId != server.id) return }
        if (!scope().syncs(type)) { Paused.parkDelete(db, server, type, id); return }
        SyncMeta.applying(db) { db.delete(table.table, "id = ?", arrayOf(id)) }
        SyncMeta.delete(db, type, id)
        if (type == "product") db.execSQL("DELETE FROM pt_photo_pending WHERE product_id = ?", arrayOf(id))
        if (type == "purchase") db.execSQL("DELETE FROM pt_receipt_pending WHERE purchase_id = ?", arrayOf(id))
    }

    /** The phone left the space (or lost access to it): its rows go. */
    override fun deleteSpace(db: SupportSQLiteDatabase, server: ServerRef, spaceId: String) {
        val s = server.id
        FeedRecords.deleteSpace(db, type, spaceId, s)
        Paused.dropSpace(db, type, spaceId, s)
        SyncMeta.applying(db) {
            db.execSQL(
                "DELETE FROM ${table.table} WHERE id IN (SELECT id FROM pt_sync_meta WHERE type = ? AND space_id = ? AND server_id = ?)",
                arrayOf(type, spaceId, s),
            )
        }
        if (type == "product") {
            db.execSQL(
                "DELETE FROM pt_photo_pending WHERE product_id IN (SELECT id FROM pt_sync_meta WHERE type = 'product' AND space_id = ? AND server_id = ?)",
                arrayOf(spaceId, s),
            )
        }
        if (type == "purchase") {
            db.execSQL(
                "DELETE FROM pt_receipt_pending WHERE purchase_id IN (SELECT id FROM pt_sync_meta WHERE type = 'purchase' AND space_id = ? AND server_id = ?)",
                arrayOf(spaceId, s),
            )
        }
        db.execSQL("DELETE FROM pt_sync_meta WHERE type = ? AND space_id = ? AND server_id = ?", arrayOf(type, spaceId, s))
    }

    override fun unsynced(db: SupportSQLiteDatabase): List<LocalRecord> = emptyList()
    override fun unsynced(db: SupportSQLiteDatabase, server: ServerRef): List<LocalRecord> = emptyList()

    /** This server's bookkeeping of the row; a row another server syncs looks new to it. */
    override fun meta(db: SupportSQLiteDatabase, server: ServerRef, id: String): Pair<Long, String?>? =
        SyncMeta.get(db, type, id)?.takeIf { it.serverId == server.id }?.let { it.serverSeq to it.spaceId }
            ?: FeedRecords.meta(db, type, id, server.id)

    companion object {
        /** The attachment name of a product photo. */
        const val PHOTO = "photo"
        /** The attachment name of a purchase's receipt photo (synced only while the user has turned it on). */
        const val RECEIPT = "receipt"

        fun all(time: TimeSource, scope: () -> SyncScope = { SyncScope.DEFAULT }): List<EntityAdapter> =
            SyncCodec.tables.map { TableAdapter(it, time, scope) } + FeedRuleAdapter() + PrefsAdapter()
    }
}
