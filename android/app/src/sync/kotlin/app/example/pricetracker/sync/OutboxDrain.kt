package app.example.pricetracker.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.sync.SyncCodec
import app.example.pricetracker.data.sync.SyncRepository
import dev.synckit.android.Outbox
import dev.synckit.android.ServerRef
import dev.synckit.android.inTransaction
import dev.synckit.protocol.model.AttachmentRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the drain needs from synckit (an interface so tests run without a server or WorkManager). */
interface SyncHost {
    /** The personal space of the home connection's account ([homeServer]), or null when signed out or none is home. */
    val personalSpaceId: String?
    /** The home connection: where rows in no household (this account's own data) sync. Null: they stay local. */
    val homeServer: String? get() = ServerRef.DEFAULT_ID
    /** Signed in to at least one server with an account: the drain waits (the queue keeps its rows) until then. */
    val anyAccount: Boolean get() = personalSpaceId != null
    /** This phone's name, stamped on the price records it creates. */
    val deviceName: String
    /** What this phone syncs (device-local): paused types are not sent, photos only when their group is on. */
    val scope: SyncScope get() = SyncScope.DEFAULT
    suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String): AttachmentRef
    /** Asks for a sync soon. */
    fun notifyChanged()
}

/**
 * Turns the app's queue of changed rows (`sync_outbox`, filled by SQLite triggers) into synckit outbox entries:
 * - only the fields that differ from what the server last had (`pt_sync_meta.shadow`), so the server's per-field merge
 *   sees real changes only;
 * - in the row's own space, else its parent's (a price goes with its product, an item with its list, a purchase line
 *   with its purchase), else the home connection's personal space. Each row syncs with one server: its own, else its
 *   parent's, else the home connection; with no home, a row of no household stays on the phone;
 * - a product's photo as its `photo` attachment, and a purchase's receipt photo as its `receipt` attachment, each only
 *   while its group is on ([SyncScope]);
 * - nothing of a paused type: its queued rows are cleared and its meta is left alone, so turning it back on (which queues
 *   the whole table) sends what changed meanwhile.
 * Nothing happens while signed out; the queue waits, and [backfill] queues every row the server has never seen.
 */
class OutboxDrain(
    private val db: AppDatabase,
    private val repo: SyncRepository,
    private val photos: PhotoStore,
    private val host: SyncHost,
    private val receipts: ReceiptImageStore? = null,
) {
    private val mutex = Mutex()
    private val sdb: SupportSQLiteDatabase get() = db.openHelper.writableDatabase

    /** Queues every row that has never been sent (a first upload after sign-in, and rows a failed drain left out). */
    suspend fun backfill() = withContext(Dispatchers.IO) {
        sdb.inTransaction {
            SyncCodec.tables.forEach { t ->
                execSQL(
                    "INSERT INTO sync_outbox (tbl, rowId) SELECT ?, id FROM ${t.table} WHERE id NOT IN (SELECT id FROM pt_sync_meta WHERE type = ?)",
                    arrayOf(t.type, t.type),
                )
            }
        }
    }

    /** Drains the whole queue. Returns how many records were handed to synckit. */
    suspend fun drain(): Int = mutex.withLock {
        if (!host.anyAccount) return 0
        val personal = host.personalSpaceId
        var recorded = 0
        while (true) {
            val batch = repo.pending(BATCH)
            if (batch.isEmpty()) break
            val scope = host.scope
            val ids = batch.groupBy({ it.tbl }, { it.rowId }).filterKeys(scope::syncs)
            // Payloads are read first; a row edited meanwhile is queued again and its next drain sends the rest.
            val payloads = SyncCodec.tables.associate { t -> t.type to (ids[t.type]?.let { t.load(db.sync(), it) } ?: emptyMap()) }
            val photoChanges =
                (if (scope.productPhotos) payloads["product"].orEmpty().mapNotNull { (id, p) -> photoChange(id, p)?.let { ("product" to id) to it } } else emptyList()).toMap() +
                    (if (scope.receiptPhotos) payloads["purchase"].orEmpty().mapNotNull { (id, p) -> receiptChange(id, p)?.let { ("purchase" to id) to it } } else emptyList()).toMap()
            recorded += withContext(Dispatchers.IO) {
                sdb.inTransaction {
                    var n = 0
                    for (t in SyncCodec.tables) for ((id, payload) in payloads[t.type].orEmpty()) {
                        if (record(this, t, id, payload, personal, photoChanges[t.type to id])) n++
                    }
                    execSQL("DELETE FROM sync_outbox WHERE seq <= ?", arrayOf(batch.last().seq))
                    n
                }
            }
        }
        if (recorded > 0) host.notifyChanged()
        recorded
    }

    private fun record(db: SupportSQLiteDatabase, t: SyncCodec.Table<*, *>, id: String, payload: JsonObject, personal: String?, photo: PhotoChange?): Boolean {
        val meta = SyncMeta.get(db, t.type, id)
        val shadow = meta?.shadow
        var fields = if (shadow == null) payload else JsonObject(payload.filter { (k, v) -> shadow[k] != v })
        // A new price carries the phone it was recorded on (the server stamps the account).
        if (t.type == "price" && meta == null && (payload["deviceName"] == null || payload["deviceName"] is JsonNull)) {
            fields = JsonObject(fields + ("deviceName" to JsonPrimitive(host.deviceName)))
        }
        if (fields.isEmpty() && photo == null) return false
        val parent = if (meta?.spaceId == null) t.parentOf(payload)?.let { (type, parentId) -> SyncMeta.get(db, type, parentId) } else null
        val server: String
        val space: String
        when {
            meta?.spaceId != null -> { server = meta.serverId; space = meta.spaceId }
            parent?.spaceId != null -> { server = parent.serverId; space = parent.spaceId }
            else -> { server = host.homeServer ?: return false; space = personal ?: return false }
        }
        Outbox.record(db, t.type, id, space, fields, meta?.serverSeq ?: 0, photo?.attachments, server)
        SyncMeta.put(
            db, t.type, id,
            SyncMeta.Meta(
                meta?.serverSeq ?: 0, space, payload, if (photo != null) photo.stamp else meta?.photoStamp,
                if (photo?.sha != null) photo.sha.ifEmpty { null } else meta?.photoSha, server,
            ),
        )
        return true
    }

    /**
     * The attachment list to send with a product (photo) or purchase (receipt photo), or null when it did not change.
     * [sha]: the hash to remember as already on the server (receipts only, so the pulled echo is not downloaded again;
     * "" forgets it; null keeps the old one).
     */
    private class PhotoChange(val attachments: List<AttachmentRef>, val stamp: Long?, val sha: String? = null)

    private suspend fun photoChange(id: String, payload: JsonObject): PhotoChange? {
        val meta = withContext(Dispatchers.IO) { SyncMeta.get(sdb, "product", id) }
        val stamp = (payload["photoUpdatedAt"] as? JsonPrimitive)?.content?.toLongOrNull()
        val deleted = payload["deletedAt"].let { it != null && it !is JsonNull }
        if (deleted || stamp == null) {
            // Removed photo, or deleted product: the server drops its photo too.
            return if (meta?.photoStamp != null || meta?.photoSha != null) PhotoChange(emptyList(), null) else null
        }
        if (stamp == meta?.photoStamp) return null
        val bytes = photos.readBytes(id) ?: return null
        return PhotoChange(listOf(host.saveAttachment(bytes, "image/jpeg", TableAdapter.PHOTO)), stamp)
    }

    /**
     * The receipt photo of a purchase (the caller checks that receipt photos sync). The payload has no photo stamp (only this phone
     * knows it), so it is read from the row. A removal is sent only for a photo this phone had in step with the server
     * (`photoStamp` set): one still waiting for its download is never removed.
     */
    private suspend fun receiptChange(id: String, payload: JsonObject): PhotoChange? {
        val store = receipts ?: return null
        val (meta, stamp) = withContext(Dispatchers.IO) {
            SyncMeta.get(sdb, "purchase", id) to
                sdb.query("SELECT photoUpdatedAt FROM purchase WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
        }
        val deleted = payload["deletedAt"].let { it != null && it !is JsonNull }
        if (deleted || stamp == null) return if (meta?.photoStamp != null) PhotoChange(emptyList(), null, "") else null
        if (stamp == meta?.photoStamp) return null
        // A newer photo from another phone is waiting for its download: this phone's older one must not replace it.
        if (withContext(Dispatchers.IO) { sdb.query("SELECT 1 FROM pt_receipt_pending WHERE purchase_id = ?", arrayOf(id)).use { it.moveToFirst() } }) return null
        val bytes = store.readBytes(id) ?: return null
        val ref = host.saveAttachment(bytes, "image/jpeg", TableAdapter.RECEIPT)
        return PhotoChange(listOf(ref), stamp, ref.sha256)
    }

    private companion object { const val BATCH = 500 }
}
