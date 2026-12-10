package app.example.pricetracker.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.synckit.android.Outbox
import dev.synckit.android.inTransaction
import kotlinx.serialization.json.JsonObject

/**
 * Moving this account's data into a household space. The server brings references along (an item its product, a
 * product its prices, ...); the phone does the same locally, so a later edit of a moved row is already filed under the
 * new space and never pushed back to the old one.
 */
object Sharing {
    /** Types and the local tables of the closure walk. */
    private fun ids(db: SupportSQLiteDatabase, sql: String, args: List<String>): List<String> {
        if (args.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        for (chunk in args.chunked(500)) {
            val marks = chunk.joinToString(",") { "?" }
            db.query(sql.replace("(?*)", "($marks)"), chunk.toTypedArray()).use { c -> while (c.moveToNext()) c.getString(0)?.let(out::add) }
        }
        return out
    }

    /** What a record brings along when it moves: (type, id) of its children and references, per type. */
    private fun neighbours(db: SupportSQLiteDatabase, type: String, idList: List<String>): List<Pair<String, String>> = when (type) {
        "list" -> ids(db, "SELECT id FROM list_item WHERE listId IN (?*)", idList).map { "item" to it }
        "item" -> ids(db, "SELECT productId FROM list_item WHERE id IN (?*)", idList).map { "product" to it }
        "product" ->
            ids(db, "SELECT id FROM price_record WHERE productId IN (?*)", idList).map { "price" to it } +
                ids(db, "SELECT id FROM barcode WHERE productId IN (?*)", idList).map { "barcode" to it } +
                ids(db, "SELECT id FROM product_tag WHERE productId IN (?*)", idList).map { "tag" to it } +
                ids(db, "SELECT id FROM receipt_alias WHERE productId IN (?*)", idList).map { "alias" to it }
        "price" -> ids(db, "SELECT storeId FROM price_record WHERE id IN (?*)", idList).map { "store" to it }
        "alias" -> ids(db, "SELECT storeId FROM receipt_alias WHERE id IN (?*)", idList).map { "store" to it }
        "purchase" ->
            ids(db, "SELECT id FROM purchase_line WHERE purchaseId IN (?*)", idList).map { "purchase_line" to it } +
                ids(db, "SELECT storeId FROM purchase WHERE id IN (?*)", idList).map { "store" to it }
        "purchase_line" -> ids(db, "SELECT productId FROM purchase_line WHERE id IN (?*)", idList).map { "product" to it }
        else -> emptyList()
    }

    /** [roots] and everything they bring along. */
    fun closure(db: SupportSQLiteDatabase, roots: List<Pair<String, String>>): Set<Pair<String, String>> {
        val seen = LinkedHashSet<Pair<String, String>>()
        var frontier = roots.filter { seen.add(it) }
        while (frontier.isNotEmpty()) {
            frontier = frontier.groupBy({ it.first }, { it.second })
                .flatMap { (type, list) -> neighbours(db, type, list) }
                .filter { seen.add(it) }
        }
        return seen
    }

    /** Every record of this account's personal space (as last synced), product links and feed rules excepted. */
    fun personalRecords(db: SupportSQLiteDatabase, personal: String): List<Pair<String, String>> =
        db.query("SELECT type, id FROM pt_sync_meta WHERE space_id = ? AND type <> 'product_link'", arrayOf(personal)).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }

    /**
     * Files every record of [records] that lives in [personal] (on [fromServer]) under [target] (on [toServer]) and
     * queues the move. Records of other spaces stay where they are. Returns how many moved.
     *
     * Same server: the server moves the record (a change of space). Another server: there is no move between servers,
     * so the record is deleted on the old one and sent whole to the new one (its bookkeeping starts again there; the
     * drain picks it up from the queue, photo included).
     */
    fun move(
        db: SupportSQLiteDatabase, records: Collection<Pair<String, String>>, personal: String, target: String,
        fromServer: String = dev.synckit.android.ServerRef.DEFAULT_ID, toServer: String = fromServer,
    ): Int = db.inTransaction {
        var n = 0
        for ((type, id) in records) {
            val meta = SyncMeta.get(this, type, id) ?: continue
            if (meta.spaceId != personal || meta.serverId != fromServer) continue
            if (toServer == fromServer) {
                Outbox.record(this, type, id, target, JsonObject(emptyMap()), meta.serverSeq, server = fromServer)
                SyncMeta.put(this, type, id, SyncMeta.Meta(meta.serverSeq, target, meta.shadow, meta.photoStamp, meta.photoSha, fromServer))
            } else {
                if (meta.serverSeq > 0) Outbox.recordDelete(this, type, id, personal, meta.serverSeq, fromServer)
                else Outbox.drop(this, type, id, fromServer)
                SyncMeta.put(this, type, id, SyncMeta.Meta(0, target, null, null, null, toServer))
                execSQL("INSERT INTO sync_outbox (tbl, rowId) VALUES (?, ?)", arrayOf(type, id))
            }
            n++
        }
        n
    }
}
