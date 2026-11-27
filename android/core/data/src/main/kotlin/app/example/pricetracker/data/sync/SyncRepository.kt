package app.example.pricetracker.data.sync

import androidx.room.withTransaction
import app.example.pricetracker.data.backup.*
import app.example.pricetracker.data.db.*
import app.example.pricetracker.data.repo.ParserConfigCodec
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.protocol.Protocol
import app.example.pricetracker.protocol.SyncChange
import javax.inject.Inject
import javax.inject.Singleton

/** Rows ready to push. [maxSeq] is passed to [SyncRepository.ack] once the server accepted the push. */
class OutgoingBatch(val changes: List<SyncChange>, val maxSeq: Long)

/** What a pull changed locally. [photos] are products whose row (now) claims a photo, as (productId, photoUpdatedAt). */
class Applied(val applied: Int, val photos: List<Pair<String, Long>>)

/**
 * The database side of sync: the outbox, the cursor, and applying pulled rows. Network code lives in the app's `sync`
 * flavour and only talks to this class, so the merge rules are here and are tested without a server.
 *
 * Rules (the same as the server and as backup merge): rows match by UUID; the later `updatedAt` wins; with equal
 * timestamps a delete wins. So a delete beats an older edit, and applying the same change twice changes nothing.
 */
@Singleton
class SyncRepository @Inject constructor(private val db: AppDatabase, private val time: TimeSource) {
    private val dao get() = db.sync()
    private var clockSeeded = false

    /** Once per process: local edits must never get an `updatedAt` older than a row already in the database. */
    private suspend fun seedClock() {
        if (clockSeeded) return
        dao.maxUpdatedAt()?.let(time::observe)
        clockSeeded = true
    }

    suspend fun isEnabled(): Boolean = dao.state()?.enabled == 1
    suspend fun cursor(): Long = dao.state()?.cursor ?: 0L
    suspend fun setCursor(cursor: Long) = dao.setCursor(cursor)
    suspend fun pendingCount(): Int = dao.outboxCount()

    /** Products whose row claims a photo, as (productId, photoUpdatedAt): sync fetches those whose file is missing. */
    suspend fun photoClaims(): List<Pair<String, Long>> = db.products().photoClaims().map { it.id to it.photoUpdatedAt }

    /** Number of queued changes, live: sync uses it to push soon after a local edit. */
    fun observePending(): kotlinx.coroutines.flow.Flow<Int> = dao.observeOutboxCount()

    /**
     * Starts syncing with a (new) space: the cursor goes back to 0 and every local row is queued, so the space receives
     * everything on this phone and this phone receives everything in the space.
     */
    suspend fun enable() = db.withTransaction {
        dao.upsertState((dao.state() ?: SyncStateEntity(enabled = 0, applying = 0, cursor = 0)).copy(enabled = 1, applying = 0, cursor = 0))
        dao.clearOutbox()
        dao.queueProducts(); dao.queueStores(); dao.queuePrices(); dao.queueBarcodes(); dao.queueTags()
        dao.queueLists(); dao.queueItems(); dao.queuePurchases(); dao.queuePurchaseLines(); dao.queueAliases(); dao.queueParsers()
    }

    /** Stops queueing changes. Local data is untouched. */
    suspend fun disable() = db.withTransaction {
        dao.setEnabled(0, 0)
        dao.clearOutbox()
    }

    /**
     * The next rows to push (oldest queued first), or null when nothing is queued. Price records made before they
     * carried an author get [stampBy] and [stampDevice] now, written without queueing again.
     */
    suspend fun nextBatch(limit: Int, stampBy: String?, stampDevice: String?): OutgoingBatch? {
        seedClock()
        return nextBatchRows(limit, stampBy, stampDevice)
    }

    private suspend fun nextBatchRows(limit: Int, stampBy: String?, stampDevice: String?): OutgoingBatch? = db.withTransaction {
        val head = dao.outboxHead(limit)
        if (head.isEmpty()) return@withTransaction null
        val byTable = head.groupBy({ it.tbl }, { it.rowId }).mapValues { it.value.distinct() }
        if (stampBy != null && stampDevice != null) {
            val priceIds = byTable["price"].orEmpty()
            if (priceIds.isNotEmpty()) {
                dao.setApplying(1)
                priceIds.chunked(CHUNK).forEach { ids -> dao.prices(ids).filter { it.recordedBy == null }.forEach { dao.stampPrice(it.id, stampBy, stampDevice) } }
                dao.setApplying(0)
            }
        }
        val changes = buildList {
            byTable["product"]?.chunked(CHUNK)?.forEach { ids -> dao.products(ids).forEach { add(SyncRows.product(it)) } }
            byTable["store"]?.chunked(CHUNK)?.forEach { ids -> dao.stores(ids).forEach { add(SyncRows.store(it)) } }
            byTable["price"]?.chunked(CHUNK)?.forEach { ids -> dao.prices(ids).forEach { add(SyncRows.price(it)) } }
            byTable["barcode"]?.chunked(CHUNK)?.forEach { ids -> dao.barcodes(ids).forEach { add(SyncRows.barcode(it)) } }
            byTable["tag"]?.chunked(CHUNK)?.forEach { ids -> dao.tags(ids).forEach { add(SyncRows.tag(it)) } }
            byTable["list"]?.chunked(CHUNK)?.forEach { ids -> dao.lists(ids).forEach { add(SyncRows.list(it)) } }
            byTable["item"]?.chunked(CHUNK)?.forEach { ids -> dao.items(ids).forEach { add(SyncRows.item(it)) } }
            byTable["purchase"]?.chunked(CHUNK)?.forEach { ids -> dao.purchases(ids).forEach { add(SyncRows.purchase(it)) } }
            byTable["purchase_line"]?.chunked(CHUNK)?.forEach { ids -> dao.purchaseLines(ids).forEach { add(SyncRows.purchaseLine(it)) } }
            byTable["alias"]?.chunked(CHUNK)?.forEach { ids -> dao.aliases(ids).forEach { add(SyncRows.alias(it)) } }
            byTable["parser"]?.chunked(CHUNK)?.forEach { ids -> dao.parsers(ids).forEach { add(SyncRows.parser(it)) } }
        }
        OutgoingBatch(changes, head.last().seq)
    }

    /** The server took everything up to [maxSeq]. Rows edited since were queued again with higher numbers. */
    suspend fun ack(maxSeq: Long) = dao.ackOutbox(maxSeq)

    /** Applies rows pulled from the server (untrusted: invalid ones are skipped). */
    suspend fun apply(changes: List<SyncChange>): Applied {
        seedClock()
        // Pulled rows may carry a later clock than this phone's: keep our next edits after them.
        changes.maxOfOrNull { it.updatedAt }?.let(time::observe)
        return applyRows(changes)
    }

    private suspend fun applyRows(changes: List<SyncChange>): Applied = db.withTransaction {
        var applied = 0
        val photos = mutableListOf<Pair<String, Long>>()
        dao.setApplying(1)
        val by = changes.filter { it.table in Protocol.TABLES && Protocol.ID_REGEX.matches(it.id) }.groupBy { it.table }

        applied += merge(by["product"], BProduct.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.name.isNotBlank() && it.name.length <= MAX_TEXT },
            existing = { dao.products(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows ->
                db.products().upsertAll(rows.map { b -> ProductEntity(b.id, b.name, b.brand, b.packSize, b.packUnit, b.category, b.notes, b.favourite, b.photoUpdatedAt, b.createdAt, b.updatedAt, b.deletedAt, b.mergedInto?.takeIf { RowLimits.safeId(it) }, b.pricedPerUnit) })
                rows.forEach { b -> if (b.photoUpdatedAt != null && b.deletedAt == null) photos += b.id to b.photoUpdatedAt }
            })
        applied += merge(by["store"], BStore.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.name.isNotBlank() && it.name.length <= MAX_TEXT },
            existing = { dao.stores(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.stores().upsertAll(rows.map { b -> StoreEntity(b.id, b.name, b.notes, b.category, b.createdAt, b.updatedAt, b.deletedAt, b.parserId?.takeIf { Protocol.ID_REGEX.matches(it) }) }) })
        applied += merge(by["price"], BPrice.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { RowLimits.price(it) && it.currency.length == 3 },
            existing = { dao.prices(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.prices().upsertAll(rows.map { b -> PriceRecordEntity(b.id, b.productId, b.storeId, b.cents, b.currency, b.recordedOn, b.isOffer, b.offerEnd, b.packSize, b.source, b.createdAt, b.updatedAt, b.deletedAt, b.recordedBy?.take(MAX_TEXT), b.deviceName?.take(MAX_TEXT)) }) })
        applied += merge(by["barcode"], BBarcode.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.code.isNotBlank() && it.code.length <= MAX_TEXT },
            existing = { dao.barcodes(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.products().upsertBarcodes(rows.map { b -> BarcodeEntity(b.id, b.productId, b.code, b.createdAt, b.updatedAt, b.deletedAt) }) })
        applied += merge(by["tag"], BTag.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.tag.isNotBlank() && it.tag.length <= MAX_TAG },
            existing = { dao.tags(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.products().upsertTags(rows.map { b -> TagEntity(b.id, b.productId, b.tag.trim().lowercase(), b.createdAt, b.updatedAt, b.deletedAt) }) })
        applied += merge(by["list"], BList.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.name.isNotBlank() && it.name.length <= MAX_TEXT },
            existing = { dao.lists(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.lists().upsertLists(rows.map { it.toEntity() }) })
        applied += merge(by["item"], BItem.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { true },
            existing = { dao.items(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.lists().upsertItems(rows.map { b -> ListItemEntity(b.id, b.listId, b.productId, b.quantity.coerceIn(1, 9999), b.ticked, b.createdAt, b.updatedAt, b.deletedAt, b.disabled, b.amount?.takeIf { it.isFinite() && it > 0 }?.coerceAtMost(9999.0)) }) })
        applied += merge(by["purchase"], BPurchase.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { RowLimits.purchase(it) && it.currency.length == 3 },
            existing = { dao.purchases(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            // A kept receipt photo is never synced, so a winning row keeps this phone's own photo timestamp.
            save = { rows ->
                val local = dao.purchases(rows.map { it.id }).associateBy { it.id }
                db.purchases().upsertAll(rows.map { b -> PurchaseEntity(b.id, b.storeId, b.dateEpochDay, b.totalCents, b.currency, b.source, b.sourceRef, local[b.id]?.photoUpdatedAt, b.createdAt, b.updatedAt, b.deletedAt) })
            })
        applied += merge(by["purchase_line"], BPurchaseLine.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { RowLimits.purchaseLine(it) && it.label.length <= MAX_TEXT },
            existing = { dao.purchaseLines(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.purchases().upsertLines(rows.map { b -> PurchaseLineEntity(b.id, b.purchaseId, b.productId, b.label, b.quantity, b.unitCents, b.lineCents, b.priceRecordId, b.sourceRef, b.createdAt, b.updatedAt, b.deletedAt) }) })
        applied += merge(by["alias"], BAlias.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.aliasKey.isNotBlank() && it.aliasKey.length <= MAX_TEXT },
            existing = { dao.aliases(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.aliases().upsertAll(rows.map { b -> ReceiptAliasEntity(b.id, b.storeId, b.aliasKey, b.productId, b.createdAt, b.updatedAt, b.deletedAt) }) })
        applied += merge(by["parser"], BParser.serializer(), { it.id }, { it.updatedAt }, { it.deletedAt },
            valid = { it.name.isNotBlank() && it.name.length <= MAX_TEXT && it.config.length <= ParserConfigCodec.MAX_JSON_CHARS },
            existing = { dao.parsers(it).associateBy { r -> r.id } }, localUpdated = { it.updatedAt }, localDeleted = { it.deletedAt != null },
            save = { rows -> db.parsers().upsertAll(rows.map { b -> ReceiptParserEntity(b.id, b.name, b.config, b.createdAt, b.updatedAt, b.deletedAt) }) })

        dao.setApplying(0)
        Applied(applied, photos)
    }

    /** Parses, validates and filters one table's pulled rows, then saves those that beat the local row. */
    private suspend fun <B, L> merge(
        changes: List<SyncChange>?,
        ser: kotlinx.serialization.KSerializer<B>,
        id: (B) -> String, updatedAt: (B) -> Long, deletedAt: (B) -> Long?,
        valid: (B) -> Boolean,
        existing: suspend (List<String>) -> Map<String, L>,
        localUpdated: (L) -> Long, localDeleted: (L) -> Boolean,
        save: suspend (List<B>) -> Unit,
    ): Int {
        if (changes.isNullOrEmpty()) return 0
        val maxTime = time.nowMillis() + RowLimits.TIME_TOLERANCE_MILLIS
        // The same row can appear twice in a page only if the server is misbehaving; keep the newest.
        val parsed = changes.mapNotNull { ch ->
            val b = SyncRows.parse(ser, ch.row) ?: return@mapNotNull null
            if (id(b) != ch.id || updatedAt(b) != ch.updatedAt || updatedAt(b) <= 0 || updatedAt(b) > maxTime || deletedAt(b)?.let { it !in 0..maxTime } == true || !valid(b)) null else b
        }.groupBy(id).mapValues { (_, v) -> v.maxBy(updatedAt) }.values.toList()
        var count = 0
        val winners = mutableListOf<B>()
        parsed.chunked(CHUNK).forEach { chunk ->
            val local = existing(chunk.map(id))
            for (b in chunk) {
                val l = local[id(b)]
                val wins = mergeWins(updatedAt(b), deletedAt(b) != null, l?.let(localUpdated), l?.let(localDeleted) ?: false)
                if (wins) { winners += b; count++ }
            }
        }
        if (winners.isNotEmpty()) save(winners)
        return count
    }

    private companion object {
        const val CHUNK = 500
        const val MAX_TEXT = 200
        const val MAX_TAG = 64
    }
}
