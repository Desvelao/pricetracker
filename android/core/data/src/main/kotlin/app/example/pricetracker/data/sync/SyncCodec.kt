package app.example.pricetracker.data.sync

import android.content.ContentValues
import app.example.pricetracker.data.backup.*
import app.example.pricetracker.data.db.*
import app.example.pricetracker.data.repo.ParserConfigCodec
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The synced tables as sync payloads: what the `sync` flavour's adapters write and what its outbox drain reads.
 * A payload is the table's backup row (`BProduct`, `BPrice`, ...) as JSON, so backup and sync evolve together and new
 * fields need defaults. No network here: both flavours compile it, only `sync` uses it.
 *
 * Pulled payloads are untrusted: [Table.decode] validates them with the same limits as backup import, and returns the
 * column values to write, or null for a payload that cannot be used.
 */
object SyncCodec {
    const val MAX_TEXT = 200
    const val MAX_TAG = 64
    private const val CHUNK = 500

    /** One synced table. [type] is the sync type name, [table] the Room table. */
    abstract class Table<B, E>(val type: String, val table: String, private val ser: KSerializer<B>) {
        protected abstract fun rowOf(e: E): B
        protected abstract fun entityOf(b: B): E?
        protected abstract fun idOf(b: B): String
        protected abstract fun timesOf(b: B): Triple<Long, Long, Long?> // created, updated, deleted
        protected abstract fun values(e: E): ContentValues
        protected abstract suspend fun loadEntities(dao: SyncDao, ids: List<String>): List<E>
        protected abstract fun entityId(e: E): String

        /** The sync type and id this row belongs under (its product, list or purchase), or null. */
        open fun parentOf(payload: JsonObject): Pair<String, String>? = null

        /** Validated column values for a pulled payload of record [id], or null when it is unusable. */
        fun decode(id: String, payload: JsonObject, maxTime: Long): ContentValues? {
            val b = SyncRows.parse(ser, payload) ?: return null
            if (idOf(b) != id) return null
            val (created, updated, deleted) = timesOf(b)
            if (!RowLimits.row(id, created, updated, deleted, maxTime)) return null
            return entityOf(b)?.let(::values)
        }

        /** The `updatedAt` of a pulled payload, for the clock (null when absent). */
        fun updatedAtOf(payload: JsonObject): Long? = (payload["updatedAt"] as? JsonPrimitive)?.content?.toLongOrNull()

        /** Current payloads of the rows [ids] (missing rows are left out). */
        suspend fun load(dao: SyncDao, ids: List<String>): Map<String, JsonObject> =
            ids.distinct().chunked(CHUNK).flatMap { loadEntities(dao, it) }
                .associate { entityId(it) to SyncRows.encode(ser, rowOf(it)) }

        /** Encodes a row read from the database (tests, and callers that hold an entity). */
        fun encode(e: E): JsonObject = SyncRows.encode(ser, rowOf(e))
    }

    private fun str(p: JsonObject, key: String): String? = (p[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    val product = object : Table<BProduct, ProductEntity>("product", "product", BProduct.serializer()) {
        override fun rowOf(e: ProductEntity) = BProduct(e.id, e.name, e.brand, e.packSize, e.packUnit, e.category, e.notes, e.favourite, e.photoUpdatedAt, e.createdAt, e.updatedAt, e.deletedAt, e.mergedInto, e.pricedPerUnit)
        override fun entityOf(b: BProduct) = if (b.name.isBlank() || b.name.length > MAX_TEXT) null else
            ProductEntity(b.id, b.name, b.brand, b.packSize, b.packUnit, b.category, b.notes, b.favourite, b.photoUpdatedAt, b.createdAt, b.updatedAt, b.deletedAt, b.mergedInto?.takeIf { RowLimits.safeId(it) }, b.pricedPerUnit)
        override fun idOf(b: BProduct) = b.id
        override fun timesOf(b: BProduct) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: ProductEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.products(ids)
        override fun values(e: ProductEntity) = ContentValues().apply {
            put("id", e.id); put("name", e.name); put("brand", e.brand); put("packSize", e.packSize); put("packUnit", e.packUnit)
            put("category", e.category); put("notes", e.notes); put("favourite", e.favourite); put("photoUpdatedAt", e.photoUpdatedAt)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt); put("mergedInto", e.mergedInto)
            put("pricedPerUnit", e.pricedPerUnit)
        }
    }

    val store = object : Table<BStore, StoreEntity>("store", "store", BStore.serializer()) {
        override fun rowOf(e: StoreEntity) = BStore(e.id, e.name, e.notes, e.createdAt, e.updatedAt, e.deletedAt, e.category, e.parserId)
        override fun entityOf(b: BStore) = if (b.name.isBlank() || b.name.length > MAX_TEXT) null else
            StoreEntity(b.id, b.name, b.notes, b.category, b.createdAt, b.updatedAt, b.deletedAt, b.parserId?.takeIf { RowLimits.safeId(it) })
        override fun idOf(b: BStore) = b.id
        override fun timesOf(b: BStore) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: StoreEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.stores(ids)
        override fun values(e: StoreEntity) = ContentValues().apply {
            put("id", e.id); put("name", e.name); put("notes", e.notes); put("category", e.category)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt); put("parserId", e.parserId)
        }
    }

    val price = object : Table<BPrice, PriceRecordEntity>("price", "price_record", BPrice.serializer()) {
        override fun rowOf(e: PriceRecordEntity) = BPrice(e.id, e.productId, e.storeId, e.cents, e.currency, e.recordedOn, e.isOffer, e.offerEnd, e.packSize, e.source, e.createdAt, e.updatedAt, e.deletedAt, e.recordedBy, e.deviceName)
        override fun entityOf(b: BPrice) = if (!RowLimits.price(b) || b.currency.length != 3 || !RowLimits.safeId(b.productId) || !RowLimits.safeId(b.storeId)) null else
            PriceRecordEntity(b.id, b.productId, b.storeId, b.cents, b.currency, b.recordedOn, b.isOffer, b.offerEnd, b.packSize, b.source.take(MAX_TEXT), b.createdAt, b.updatedAt, b.deletedAt, b.recordedBy?.take(MAX_TEXT), b.deviceName?.take(MAX_TEXT))
        override fun idOf(b: BPrice) = b.id
        override fun timesOf(b: BPrice) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: PriceRecordEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.prices(ids)
        override fun parentOf(payload: JsonObject) = str(payload, "productId")?.let { "product" to it }
        override fun values(e: PriceRecordEntity) = ContentValues().apply {
            put("id", e.id); put("productId", e.productId); put("storeId", e.storeId); put("cents", e.cents); put("currency", e.currency)
            put("recordedOn", e.recordedOn); put("isOffer", e.isOffer); put("offerEnd", e.offerEnd); put("packSize", e.packSize); put("source", e.source)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt); put("recordedBy", e.recordedBy); put("deviceName", e.deviceName)
        }
    }

    val barcode = object : Table<BBarcode, BarcodeEntity>("barcode", "barcode", BBarcode.serializer()) {
        override fun rowOf(e: BarcodeEntity) = BBarcode(e.id, e.productId, e.code, e.createdAt, e.updatedAt, e.deletedAt)
        override fun entityOf(b: BBarcode) = if (b.code.isBlank() || b.code.length > MAX_TEXT || !RowLimits.safeId(b.productId)) null else
            BarcodeEntity(b.id, b.productId, b.code, b.createdAt, b.updatedAt, b.deletedAt)
        override fun idOf(b: BBarcode) = b.id
        override fun timesOf(b: BBarcode) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: BarcodeEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.barcodes(ids)
        override fun parentOf(payload: JsonObject) = str(payload, "productId")?.let { "product" to it }
        override fun values(e: BarcodeEntity) = ContentValues().apply {
            put("id", e.id); put("productId", e.productId); put("code", e.code)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    val tag = object : Table<BTag, TagEntity>("tag", "product_tag", BTag.serializer()) {
        override fun rowOf(e: TagEntity) = BTag(e.id, e.productId, e.tag, e.createdAt, e.updatedAt, e.deletedAt)
        override fun entityOf(b: BTag) = if (b.tag.isBlank() || b.tag.length > MAX_TAG || !RowLimits.safeId(b.productId)) null else
            TagEntity(b.id, b.productId, b.tag.trim().lowercase(), b.createdAt, b.updatedAt, b.deletedAt)
        override fun idOf(b: BTag) = b.id
        override fun timesOf(b: BTag) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: TagEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.tags(ids)
        override fun parentOf(payload: JsonObject) = str(payload, "productId")?.let { "product" to it }
        override fun values(e: TagEntity) = ContentValues().apply {
            put("id", e.id); put("productId", e.productId); put("tag", e.tag)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    val list = object : Table<BList, ShoppingListEntity>("list", "shopping_list", BList.serializer()) {
        override fun rowOf(e: ShoppingListEntity) = BList(e.id, e.name, e.createdAt, e.updatedAt, e.deletedAt, e.afterTrip, e.afterTripOverride)
        override fun entityOf(b: BList) = if (b.name.isBlank() || b.name.length > MAX_TEXT) null else b.toEntity()
        override fun idOf(b: BList) = b.id
        override fun timesOf(b: BList) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: ShoppingListEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.lists(ids)
        override fun values(e: ShoppingListEntity) = ContentValues().apply {
            put("id", e.id); put("name", e.name); put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
            put("afterTrip", e.afterTrip); put("afterTripOverride", e.afterTripOverride)
        }
    }

    val item = object : Table<BItem, ListItemEntity>("item", "list_item", BItem.serializer()) {
        override fun rowOf(e: ListItemEntity) = BItem(e.id, e.listId, e.productId, e.quantity, e.ticked, e.createdAt, e.updatedAt, e.deletedAt, e.disabled, e.amount)
        override fun entityOf(b: BItem) = if (!RowLimits.safeId(b.listId) || !RowLimits.safeId(b.productId)) null else
            ListItemEntity(b.id, b.listId, b.productId, b.quantity.coerceIn(1, 9999), b.ticked, b.createdAt, b.updatedAt, b.deletedAt, b.disabled, b.amount?.takeIf { it.isFinite() && it > 0 }?.coerceAtMost(9999.0))
        override fun idOf(b: BItem) = b.id
        override fun timesOf(b: BItem) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: ListItemEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.items(ids)
        override fun parentOf(payload: JsonObject) = str(payload, "listId")?.let { "list" to it }
        override fun values(e: ListItemEntity) = ContentValues().apply {
            put("id", e.id); put("listId", e.listId); put("productId", e.productId); put("quantity", e.quantity); put("ticked", e.ticked)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt); put("disabled", e.disabled); put("amount", e.amount)
        }
    }

    /**
     * `photoUpdatedAt` is not in the payload and is not written: each phone keeps its own. A receipt photo travels as the
     * `receipt` attachment, only where the user turned that on (sync flavour: OutboxDrain, TableAdapter).
     */
    val purchase = object : Table<BPurchase, PurchaseEntity>("purchase", "purchase", BPurchase.serializer()) {
        override fun rowOf(e: PurchaseEntity) = BPurchase(e.id, e.storeId, e.dateEpochDay, e.totalCents, e.currency, e.source, e.sourceRef, e.createdAt, e.updatedAt, e.deletedAt)
        override fun entityOf(b: BPurchase) = if (!RowLimits.purchase(b) || b.currency.length != 3 || !RowLimits.safeId(b.storeId)) null else
            PurchaseEntity(b.id, b.storeId, b.dateEpochDay, b.totalCents, b.currency, b.source.take(MAX_TEXT), b.sourceRef?.take(MAX_TEXT), null, b.createdAt, b.updatedAt, b.deletedAt)
        override fun idOf(b: BPurchase) = b.id
        override fun timesOf(b: BPurchase) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: PurchaseEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.purchases(ids)
        override fun values(e: PurchaseEntity) = ContentValues().apply {
            put("id", e.id); put("storeId", e.storeId); put("dateEpochDay", e.dateEpochDay); put("totalCents", e.totalCents); put("currency", e.currency)
            put("source", e.source); put("sourceRef", e.sourceRef); put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    val purchaseLine = object : Table<BPurchaseLine, PurchaseLineEntity>("purchase_line", "purchase_line", BPurchaseLine.serializer()) {
        override fun rowOf(e: PurchaseLineEntity) = BPurchaseLine(e.id, e.purchaseId, e.productId, e.label, e.quantity, e.unitCents, e.lineCents, e.priceRecordId, e.sourceRef, e.createdAt, e.updatedAt, e.deletedAt)
        override fun entityOf(b: BPurchaseLine) = if (!RowLimits.purchaseLine(b) || b.label.length > MAX_TEXT || !RowLimits.safeId(b.purchaseId)) null else
            PurchaseLineEntity(b.id, b.purchaseId, b.productId, b.label, b.quantity, b.unitCents, b.lineCents, b.priceRecordId, b.sourceRef?.take(MAX_TEXT), b.createdAt, b.updatedAt, b.deletedAt)
        override fun idOf(b: BPurchaseLine) = b.id
        override fun timesOf(b: BPurchaseLine) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: PurchaseLineEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.purchaseLines(ids)
        override fun parentOf(payload: JsonObject) = str(payload, "purchaseId")?.let { "purchase" to it }
        override fun values(e: PurchaseLineEntity) = ContentValues().apply {
            put("id", e.id); put("purchaseId", e.purchaseId); put("productId", e.productId); put("label", e.label); put("quantity", e.quantity)
            put("unitCents", e.unitCents); put("lineCents", e.lineCents); put("priceRecordId", e.priceRecordId); put("sourceRef", e.sourceRef)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    val alias = object : Table<BAlias, ReceiptAliasEntity>("alias", "receipt_alias", BAlias.serializer()) {
        override fun rowOf(e: ReceiptAliasEntity) = BAlias(e.id, e.storeId, e.aliasKey, e.productId, e.createdAt, e.updatedAt, e.deletedAt)
        override fun entityOf(b: BAlias) = if (b.aliasKey.isBlank() || b.aliasKey.length > MAX_TEXT || !RowLimits.safeId(b.storeId) || !RowLimits.safeId(b.productId)) null else
            ReceiptAliasEntity(b.id, b.storeId, b.aliasKey, b.productId, b.createdAt, b.updatedAt, b.deletedAt)
        override fun idOf(b: BAlias) = b.id
        override fun timesOf(b: BAlias) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: ReceiptAliasEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.aliases(ids)
        override fun parentOf(payload: JsonObject) = str(payload, "productId")?.let { "product" to it }
        override fun values(e: ReceiptAliasEntity) = ContentValues().apply {
            put("id", e.id); put("storeId", e.storeId); put("aliasKey", e.aliasKey); put("productId", e.productId)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    val parser = object : Table<BParser, ReceiptParserEntity>("parser", "receipt_parser", BParser.serializer()) {
        override fun rowOf(e: ReceiptParserEntity) = BParser(e.id, e.name, e.config, e.createdAt, e.updatedAt, e.deletedAt)
        override fun entityOf(b: BParser) = if (b.name.isBlank() || b.name.length > MAX_TEXT || b.config.length > ParserConfigCodec.MAX_JSON_CHARS) null else
            ReceiptParserEntity(b.id, b.name, b.config, b.createdAt, b.updatedAt, b.deletedAt)
        override fun idOf(b: BParser) = b.id
        override fun timesOf(b: BParser) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: ReceiptParserEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.parsers(ids)
        override fun values(e: ReceiptParserEntity) = ContentValues().apply {
            put("id", e.id); put("name", e.name); put("config", e.config)
            put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    val productLink = object : Table<BProductLink, ProductLinkEntity>("product_link", "product_link", BProductLink.serializer()) {
        override fun rowOf(e: ProductLinkEntity) = e.toB()
        override fun entityOf(b: BProductLink) =
            if (!RowLimits.safeId(b.localProductId) || !RowLimits.safeId(b.remoteProductId) || b.sourceUser.length > MAX_TEXT) null else b.toEntity()
        override fun idOf(b: BProductLink) = b.id
        override fun timesOf(b: BProductLink) = Triple(b.createdAt, b.updatedAt, b.deletedAt)
        override fun entityId(e: ProductLinkEntity) = e.id
        override suspend fun loadEntities(dao: SyncDao, ids: List<String>) = dao.productLinks(ids)
        // A link stays in the personal space (it is about this user's view), whatever its product's space.
        override fun values(e: ProductLinkEntity) = ContentValues().apply {
            put("id", e.id); put("localProductId", e.localProductId); put("sourceUser", e.sourceUser); put("remoteProductId", e.remoteProductId)
            put("included", e.included); put("createdAt", e.createdAt); put("updatedAt", e.updatedAt); put("deletedAt", e.deletedAt)
        }
    }

    /** Every synced table, parents before children (the order a first upload and a pull page are best applied in). */
    val tables: List<Table<*, *>> = listOf(product, store, parser, price, barcode, tag, list, item, purchase, purchaseLine, alias, productLink)
    val byType: Map<String, Table<*, *>> = tables.associateBy { it.type }
}
