package app.example.pricetracker.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// Always @Upsert, never REPLACE: REPLACE deletes the row first.

@Dao
interface ProductDao {
    @Query("SELECT * FROM product WHERE deletedAt IS NULL ORDER BY name COLLATE NOCASE")
    fun observeActive(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM product WHERE id = :id")
    suspend fun get(id: String): ProductEntity?

    @Query("SELECT * FROM product")
    suspend fun all(): List<ProductEntity>

    @Upsert suspend fun upsert(row: ProductEntity)
    @Upsert suspend fun upsertAll(rows: List<ProductEntity>)

    @Query("UPDATE product SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)

    @Query("SELECT * FROM barcode WHERE deletedAt IS NULL AND productId = :productId")
    fun observeBarcodes(productId: String): Flow<List<BarcodeEntity>>

    @Query("SELECT * FROM barcode")
    suspend fun allBarcodes(): List<BarcodeEntity>

    @Query("SELECT * FROM barcode WHERE deletedAt IS NULL")
    fun observeAllBarcodes(): Flow<List<BarcodeEntity>>

    /** Every row of the product, deleted ones too, so a re-added code revives its old row. */
    @Query("SELECT * FROM barcode WHERE productId = :productId")
    suspend fun barcodesOf(productId: String): List<BarcodeEntity>

    @Query(
        """SELECT p.* FROM product p
           JOIN barcode b ON b.productId = p.id AND b.deletedAt IS NULL
           WHERE b.code = :code AND p.deletedAt IS NULL LIMIT 1""",
    )
    suspend fun findByBarcode(code: String): ProductEntity?

    /** Live barcode rows with this code on products other than [exceptProductId] (a code belongs to one product). */
    @Query("SELECT * FROM barcode WHERE code = :code AND deletedAt IS NULL AND productId != :exceptProductId")
    suspend fun othersWithCode(code: String, exceptProductId: String): List<BarcodeEntity>

    @Query("SELECT * FROM product_tag WHERE deletedAt IS NULL")
    fun observeAllTags(): Flow<List<TagEntity>>

    @Query("SELECT * FROM product_tag")
    suspend fun allTags(): List<TagEntity>

    @Query("SELECT * FROM product_tag WHERE productId = :productId")
    suspend fun tagsOf(productId: String): List<TagEntity>

    @Upsert suspend fun upsertTags(rows: List<TagEntity>)

    // ---- bulk edits (ProductBulkEditor). Callers keep id lists under SQLite's variable limit. ----

    @Query("UPDATE product SET category = :category, updatedAt = :now WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun setCategoryMany(ids: List<String>, category: String?, now: Long): Int

    @Query("UPDATE product SET deletedAt = :now, updatedAt = :now WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun softDeleteMany(ids: List<String>, now: Long): Int

    @Query("SELECT id FROM product WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun liveIds(ids: List<String>): List<String>

    @Query("UPDATE product SET favourite = :favourite, updatedAt = :now WHERE id = :id")
    suspend fun setFavourite(id: String, favourite: Boolean, now: Long)

    @Query("UPDATE product SET photoUpdatedAt = :photoAt, updatedAt = :now WHERE id = :id")
    suspend fun setPhoto(id: String, photoAt: Long?, now: Long)

    /** Live products that claim a photo, with the stamp of that photo: sync re-fetches the ones whose file is missing. */
    @Query("SELECT id, photoUpdatedAt AS photoUpdatedAt FROM product WHERE photoUpdatedAt IS NOT NULL AND deletedAt IS NULL")
    suspend fun photoClaims(): List<PhotoClaim>

    /** Ids of live products that claim a photo: the only photo files worth keeping. */
    @Query("SELECT id FROM product WHERE photoUpdatedAt IS NOT NULL AND deletedAt IS NULL")
    suspend fun idsWithPhoto(): List<String>

    @Upsert suspend fun upsertBarcode(row: BarcodeEntity)
    @Upsert suspend fun upsertBarcodes(rows: List<BarcodeEntity>)

    // ---- merging two products (ProductMerger). Every UPDATE sets updatedAt so sync sees the change. ----

    @Query("UPDATE price_record SET productId = :keep, updatedAt = :now WHERE productId = :drop")
    suspend fun movePrices(drop: String, keep: String, now: Long): Int

    @Query("UPDATE purchase_line SET productId = :keep, updatedAt = :now WHERE productId = :drop")
    suspend fun moveLines(drop: String, keep: String, now: Long): Int

    @Query("UPDATE receipt_alias SET productId = :keep, updatedAt = :now WHERE productId = :drop")
    suspend fun moveAliases(drop: String, keep: String, now: Long): Int

    /** Moves live barcodes the kept product does not already have; the rest are retired by [retireBarcodes]. */
    @Query(
        """UPDATE barcode SET productId = :keep, updatedAt = :now WHERE productId = :drop AND deletedAt IS NULL
           AND code NOT IN (SELECT code FROM barcode WHERE productId = :keep AND deletedAt IS NULL)""",
    )
    suspend fun moveBarcodes(drop: String, keep: String, now: Long): Int

    @Query("UPDATE barcode SET deletedAt = :now, updatedAt = :now WHERE productId = :drop AND deletedAt IS NULL")
    suspend fun retireBarcodes(drop: String, now: Long): Int

    @Query(
        """UPDATE product_tag SET productId = :keep, updatedAt = :now WHERE productId = :drop AND deletedAt IS NULL
           AND tag NOT IN (SELECT tag FROM product_tag WHERE productId = :keep AND deletedAt IS NULL)""",
    )
    suspend fun moveTags(drop: String, keep: String, now: Long): Int

    @Query("UPDATE product_tag SET deletedAt = :now, updatedAt = :now WHERE productId = :drop AND deletedAt IS NULL")
    suspend fun retireTags(drop: String, now: Long): Int

    @Query("SELECT * FROM list_item WHERE productId = :productId AND deletedAt IS NULL")
    suspend fun liveItemsOf(productId: String): List<ListItemEntity>

    @Upsert suspend fun upsertItemsForMerge(rows: List<ListItemEntity>)

    @Query("UPDATE product SET deletedAt = :now, updatedAt = :now, mergedInto = :into WHERE id = :id")
    suspend fun markMerged(id: String, into: String, now: Long)

    /** Merged-away duplicates, to move rows that other devices added to them before they heard of the merge. */
    @Query("SELECT * FROM product WHERE mergedInto IS NOT NULL AND deletedAt IS NOT NULL")
    suspend fun mergedAway(): List<ProductEntity>

    /** Live (product id, barcode) pairs of live products, for duplicate detection. */
    @Query(
        """SELECT b.productId AS productId, b.code AS code FROM barcode b
           JOIN product p ON p.id = b.productId AND p.deletedAt IS NULL WHERE b.deletedAt IS NULL""",
    )
    fun observeLiveCodes(): Flow<List<CodeRow>>
}

data class CodeRow(val productId: String, val code: String)

@Dao
interface StoreDao {
    @Query("SELECT * FROM store WHERE deletedAt IS NULL ORDER BY name COLLATE NOCASE")
    fun observeActive(): Flow<List<StoreEntity>>

    @Query("SELECT * FROM store WHERE id = :id")
    suspend fun get(id: String): StoreEntity?

    @Query("SELECT * FROM store")
    suspend fun all(): List<StoreEntity>

    @Upsert suspend fun upsert(row: StoreEntity)
    @Upsert suspend fun upsertAll(rows: List<StoreEntity>)

    @Query("UPDATE store SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)

    @Query("UPDATE store SET parserId = :parserId, updatedAt = :now WHERE id = :id")
    suspend fun setParser(id: String, parserId: String?, now: Long)

    /** Stores that use [parserId], so deleting a parser can release them. */
    @Query("UPDATE store SET parserId = NULL, updatedAt = :now WHERE parserId = :parserId")
    suspend fun clearParser(parserId: String, now: Long)
}

@Dao
interface ProductLinkDao {
    @Query("SELECT * FROM product_link WHERE deletedAt IS NULL")
    fun observeActive(): Flow<List<ProductLinkEntity>>

    @Query("SELECT * FROM product_link WHERE id = :id")
    suspend fun get(id: String): ProductLinkEntity?

    @Query("SELECT * FROM product_link")
    suspend fun all(): List<ProductLinkEntity>

    @Query("SELECT * FROM product_link WHERE localProductId = :productId AND remoteProductId = :remoteProductId")
    suspend fun find(productId: String, remoteProductId: String): ProductLinkEntity?

    @Upsert suspend fun upsert(row: ProductLinkEntity)
    @Upsert suspend fun upsertAll(rows: List<ProductLinkEntity>)
}

@Dao
interface ParserDao {
    @Query("SELECT * FROM receipt_parser WHERE deletedAt IS NULL ORDER BY name COLLATE NOCASE")
    fun observeActive(): Flow<List<ReceiptParserEntity>>

    @Query("SELECT * FROM receipt_parser WHERE id = :id")
    suspend fun get(id: String): ReceiptParserEntity?

    @Query("SELECT * FROM receipt_parser")
    suspend fun all(): List<ReceiptParserEntity>

    @Upsert suspend fun upsert(row: ReceiptParserEntity)
    @Upsert suspend fun upsertAll(rows: List<ReceiptParserEntity>)

    @Query("UPDATE receipt_parser SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)
}

@Dao
interface PriceDao {
    /** Records of live products at live stores only: deleting a product or store hides its prices. */
    @Query(
        """SELECT r.* FROM price_record r
           JOIN product p ON p.id = r.productId AND p.deletedAt IS NULL
           JOIN store s ON s.id = r.storeId AND s.deletedAt IS NULL
           WHERE r.deletedAt IS NULL
           ORDER BY r.recordedOn DESC, r.createdAt DESC""",
    )
    fun observeVisible(): Flow<List<PriceRecordEntity>>

    @Query("SELECT COUNT(*) FROM price_record WHERE deletedAt IS NULL AND productId = :productId")
    suspend fun countForProduct(productId: String): Int

    @Query("SELECT COUNT(*) FROM price_record WHERE deletedAt IS NULL AND productId IN (:productIds)")
    suspend fun countForProducts(productIds: List<String>): Int

    @Query("SELECT COUNT(*) FROM price_record WHERE deletedAt IS NULL AND storeId = :storeId")
    suspend fun countForStore(storeId: String): Int

    @Query("SELECT * FROM price_record WHERE id = :id")
    suspend fun get(id: String): PriceRecordEntity?

    @Query("SELECT * FROM price_record")
    suspend fun all(): List<PriceRecordEntity>

    /** The record a ticked shopping line saved: those lines hold no link, so it is found by what was written. */
    @Query(
        "SELECT * FROM price_record WHERE deletedAt IS NULL AND source = 'shopping' AND productId = :productId " +
            "AND storeId = :storeId AND recordedOn = :day AND cents = :cents ORDER BY createdAt DESC, id LIMIT 1",
    )
    suspend fun findShopping(productId: String, storeId: String, day: Long, cents: Long): PriceRecordEntity?

    @Upsert suspend fun upsert(row: PriceRecordEntity)
    @Upsert suspend fun upsertAll(rows: List<PriceRecordEntity>)

    @Query("UPDATE price_record SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)
}

@Dao
interface ListDao {
    @Query("SELECT * FROM shopping_list WHERE deletedAt IS NULL ORDER BY createdAt DESC")
    fun observeLists(): Flow<List<ShoppingListEntity>>

    @Query("SELECT * FROM shopping_list WHERE id = :id AND deletedAt IS NULL")
    fun observeList(id: String): Flow<ShoppingListEntity?>

    @Query("SELECT * FROM list_item WHERE deletedAt IS NULL ORDER BY createdAt")
    fun observeAllItems(): Flow<List<ListItemEntity>>

    @Query("SELECT * FROM list_item WHERE deletedAt IS NULL AND listId = :listId ORDER BY createdAt")
    fun observeItems(listId: String): Flow<List<ListItemEntity>>

    @Query("SELECT * FROM list_item WHERE deletedAt IS NULL AND listId = :listId")
    suspend fun items(listId: String): List<ListItemEntity>

    @Query("SELECT * FROM list_item WHERE id = :id")
    suspend fun getItem(id: String): ListItemEntity?

    @Query("SELECT * FROM shopping_list")
    suspend fun allLists(): List<ShoppingListEntity>

    @Query("SELECT * FROM list_item")
    suspend fun allItems(): List<ListItemEntity>

    @Upsert suspend fun upsertList(row: ShoppingListEntity)
    @Upsert suspend fun upsertLists(rows: List<ShoppingListEntity>)
    @Query("SELECT id FROM product WHERE pricedPerUnit = 1 AND deletedAt IS NULL AND id IN (:ids)")
    suspend fun pricedPerUnitAmong(ids: List<String>): List<String>

    @Upsert suspend fun upsertItem(row: ListItemEntity)
    @Upsert suspend fun upsertItems(rows: List<ListItemEntity>)

    @Query("UPDATE shopping_list SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDeleteList(id: String, now: Long)

    @Query("UPDATE list_item SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDeleteItem(id: String, now: Long)

    @Query("UPDATE list_item SET deletedAt = :now, updatedAt = :now WHERE listId = :listId AND deletedAt IS NULL")
    suspend fun softDeleteItemsOfList(listId: String, now: Long)

    /** Skips or re-includes items; skipping also unticks them. Callers keep id lists under SQLite's variable limit. */
    @Query(
        """UPDATE list_item SET disabled = :disabled, ticked = CASE WHEN :disabled THEN 0 ELSE ticked END, updatedAt = :now
           WHERE id IN (:ids) AND deletedAt IS NULL""",
    )
    suspend fun setDisabledMany(ids: List<String>, disabled: Boolean, now: Long): Int

    @Query("UPDATE list_item SET ticked = 0, updatedAt = :now WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun untickMany(ids: List<String>, now: Long): Int

    @Query("UPDATE list_item SET deletedAt = :now, updatedAt = :now WHERE id IN (:ids) AND deletedAt IS NULL")
    suspend fun softDeleteItems(ids: List<String>, now: Long): Int
}

data class LineCountRow(val purchaseId: String, val n: Int)

@Dao
interface PurchaseDao {
    @Query("SELECT purchaseId, COUNT(*) AS n FROM purchase_line WHERE deletedAt IS NULL GROUP BY purchaseId")
    fun observeLineCounts(): Flow<List<LineCountRow>>

    @Query("SELECT * FROM purchase WHERE deletedAt IS NULL ORDER BY dateEpochDay DESC, createdAt DESC")
    fun observeAll(): Flow<List<PurchaseEntity>>

    @Query("SELECT * FROM purchase WHERE id = :id AND deletedAt IS NULL")
    fun observe(id: String): Flow<PurchaseEntity?>

    @Query("SELECT * FROM purchase WHERE id = :id")
    suspend fun get(id: String): PurchaseEntity?

    @Query("SELECT * FROM purchase_line WHERE purchaseId = :purchaseId AND deletedAt IS NULL ORDER BY createdAt, id")
    fun observeLines(purchaseId: String): Flow<List<PurchaseLineEntity>>

    @Query("SELECT * FROM purchase_line WHERE purchaseId = :purchaseId AND deletedAt IS NULL")
    suspend fun liveLines(purchaseId: String): List<PurchaseLineEntity>

    /** The live shopping lines made by ticking items of this list. */
    @Query(
        "SELECT l.* FROM purchase_line l JOIN list_item i ON i.id = l.sourceRef " +
            "WHERE i.listId = :listId AND l.deletedAt IS NULL",
    )
    fun observeListItemLines(listId: String): Flow<List<PurchaseLineEntity>>

    /** A line of a shopping purchase for this list item, deleted ones included (ticking again revives it). */
    /** Cuts the tie between list items and the live lines they made, so ticking those items again starts new lines. */
    @Query("UPDATE purchase_line SET sourceRef = NULL, updatedAt = :now WHERE sourceRef IN (:itemIds) AND deletedAt IS NULL")
    suspend fun detachItemLines(itemIds: List<String>, now: Long): Int

    @Query("SELECT * FROM purchase_line WHERE sourceRef = :itemId ORDER BY createdAt DESC LIMIT 1")
    suspend fun lineForItem(itemId: String): PurchaseLineEntity?

    @Query(
        "SELECT * FROM purchase WHERE deletedAt IS NULL AND source = 'receipt' AND storeId = :storeId " +
            "AND dateEpochDay = :day AND totalCents = :totalCents LIMIT 1",
    )
    suspend fun findReceipt(storeId: String, day: Long, totalCents: Long): PurchaseEntity?

    @Query(
        "SELECT * FROM purchase WHERE deletedAt IS NULL AND source = 'shopping' AND sourceRef = :listId " +
            "AND storeId = :storeId AND dateEpochDay = :day LIMIT 1",
    )
    suspend fun findShopping(listId: String, storeId: String, day: Long): PurchaseEntity?

    @Query("SELECT * FROM purchase WHERE deletedAt IS NULL AND source = 'shopping' AND storeId = :storeId AND dateEpochDay = :day")
    suspend fun shoppingAt(storeId: String, day: Long): List<PurchaseEntity>

    /** Live lines other than [lineId] that stand on this price record, by link or (shopping lines) by what they paid. */
    @Query(
        "SELECT COUNT(*) FROM purchase_line l JOIN purchase p ON p.id = l.purchaseId " +
            "WHERE l.id != :lineId AND l.deletedAt IS NULL AND p.deletedAt IS NULL AND (l.priceRecordId = :recordId OR " +
            "(l.priceRecordId IS NULL AND p.source = 'shopping' AND l.productId = :productId AND p.storeId = :storeId " +
            "AND p.dateEpochDay = :day AND l.unitCents = :cents))",
    )
    suspend fun otherLinesUsing(lineId: String, recordId: String, productId: String, storeId: String, day: Long, cents: Long): Int

    @Query("SELECT * FROM purchase")
    suspend fun allPurchases(): List<PurchaseEntity>

    @Query("SELECT * FROM purchase_line")
    suspend fun allLines(): List<PurchaseLineEntity>

    @Upsert suspend fun upsert(row: PurchaseEntity)
    @Upsert suspend fun upsertAll(rows: List<PurchaseEntity>)
    @Upsert suspend fun upsertLine(row: PurchaseLineEntity)
    @Upsert suspend fun upsertLines(rows: List<PurchaseLineEntity>)

    @Query("UPDATE purchase SET deletedAt = :now, updatedAt = :now WHERE id = :id")
    suspend fun softDelete(id: String, now: Long)

    @Query("UPDATE purchase_line SET deletedAt = :now, updatedAt = :now WHERE purchaseId = :purchaseId AND deletedAt IS NULL")
    suspend fun softDeleteLinesOf(purchaseId: String, now: Long)

    @Query("UPDATE purchase SET photoUpdatedAt = :photoAt, updatedAt = :now WHERE id = :id")
    suspend fun setPhoto(id: String, photoAt: Long?, now: Long)

    /** For a photo restored from a backup: the photo is local, so `updatedAt` does not change. */
    @Query("UPDATE purchase SET photoUpdatedAt = :photoAt WHERE id = :id")
    suspend fun setPhotoStamp(id: String, photoAt: Long)

    @Query("SELECT id FROM purchase WHERE photoUpdatedAt IS NOT NULL AND deletedAt IS NULL")
    suspend fun idsWithPhoto(): List<String>
}

@Dao
interface AliasDao {
    @Query("SELECT * FROM receipt_alias WHERE storeId = :storeId AND deletedAt IS NULL")
    suspend fun liveFor(storeId: String): List<ReceiptAliasEntity>

    @Query("SELECT * FROM receipt_alias WHERE storeId = :storeId AND aliasKey = :key ORDER BY updatedAt DESC LIMIT 1")
    suspend fun find(storeId: String, key: String): ReceiptAliasEntity?

    @Query("SELECT * FROM receipt_alias")
    suspend fun all(): List<ReceiptAliasEntity>

    @Query("SELECT * FROM receipt_alias WHERE deletedAt IS NULL")
    fun observeLive(): Flow<List<ReceiptAliasEntity>>

    @Query("SELECT * FROM receipt_alias WHERE id = :id")
    suspend fun get(id: String): ReceiptAliasEntity?

    @Query("SELECT * FROM receipt_alias WHERE storeId = :storeId AND aliasKey = :key AND deletedAt IS NULL")
    suspend fun liveWith(storeId: String, key: String): List<ReceiptAliasEntity>

    @Upsert suspend fun upsert(row: ReceiptAliasEntity)
    @Upsert suspend fun upsertAll(rows: List<ReceiptAliasEntity>)
}

/** Sync bookkeeping and the by-id reads and writes the sync engine needs. See SyncRepository. */
@Dao
interface SyncDao {
    @Query("SELECT * FROM sync_state WHERE id = 1")
    suspend fun state(): SyncStateEntity?

    /** The newest `updatedAt` of any synced row, to seed the clock after a restart. */
    @Query("SELECT MAX(m) FROM (SELECT MAX(updatedAt) AS m FROM product UNION ALL SELECT MAX(updatedAt) AS m FROM price_record UNION ALL SELECT MAX(updatedAt) AS m FROM barcode UNION ALL SELECT MAX(updatedAt) AS m FROM product_tag UNION ALL SELECT MAX(updatedAt) AS m FROM shopping_list UNION ALL SELECT MAX(updatedAt) AS m FROM list_item UNION ALL SELECT MAX(updatedAt) AS m FROM purchase UNION ALL SELECT MAX(updatedAt) AS m FROM purchase_line UNION ALL SELECT MAX(updatedAt) AS m FROM store UNION ALL SELECT MAX(updatedAt) AS m FROM receipt_alias UNION ALL SELECT MAX(updatedAt) AS m FROM receipt_parser UNION ALL SELECT MAX(updatedAt) AS m FROM product_link)")
    suspend fun maxUpdatedAt(): Long?

    @Upsert suspend fun upsertState(row: SyncStateEntity)

    @Query("UPDATE sync_state SET enabled = :enabled, cursor = :cursor WHERE id = 1")
    suspend fun setEnabled(enabled: Int, cursor: Long)

    @Query("UPDATE sync_state SET cursor = :cursor WHERE id = 1")
    suspend fun setCursor(cursor: Long)

    @Query("UPDATE sync_state SET applying = :applying WHERE id = 1")
    suspend fun setApplying(applying: Int)

    @Query("SELECT * FROM sync_outbox WHERE seq <= :maxSeq ORDER BY seq")
    suspend fun outboxUpTo(maxSeq: Long): List<SyncOutboxEntity>

    @Query("SELECT * FROM sync_outbox ORDER BY seq LIMIT :limit")
    suspend fun outboxHead(limit: Int): List<SyncOutboxEntity>

    @Query("DELETE FROM sync_outbox WHERE seq <= :maxSeq")
    suspend fun ackOutbox(maxSeq: Long)

    @Query("DELETE FROM sync_outbox")
    suspend fun clearOutbox()

    @Query("SELECT COUNT(*) FROM sync_outbox")
    suspend fun outboxCount(): Int

    @Query("SELECT COUNT(*) FROM sync_outbox")
    fun observeOutboxCount(): Flow<Int>

    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'product', id FROM product")
    suspend fun queueProducts()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'store', id FROM store")
    suspend fun queueStores()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'price', id FROM price_record")
    suspend fun queuePrices()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'barcode', id FROM barcode")
    suspend fun queueBarcodes()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'tag', id FROM product_tag")
    suspend fun queueTags()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'list', id FROM shopping_list")
    suspend fun queueLists()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'item', id FROM list_item")
    suspend fun queueItems()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'purchase', id FROM purchase")
    suspend fun queuePurchases()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'purchase_line', id FROM purchase_line")
    suspend fun queuePurchaseLines()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'alias', id FROM receipt_alias")
    suspend fun queueAliases()
    @Query("INSERT INTO sync_outbox (tbl, rowId) SELECT 'parser', id FROM receipt_parser")
    suspend fun queueParsers()

    @Query("SELECT * FROM product WHERE id IN (:ids)") suspend fun products(ids: List<String>): List<ProductEntity>
    @Query("SELECT * FROM store WHERE id IN (:ids)") suspend fun stores(ids: List<String>): List<StoreEntity>
    @Query("SELECT * FROM price_record WHERE id IN (:ids)") suspend fun prices(ids: List<String>): List<PriceRecordEntity>
    @Query("SELECT * FROM barcode WHERE id IN (:ids)") suspend fun barcodes(ids: List<String>): List<BarcodeEntity>
    @Query("SELECT * FROM product_tag WHERE id IN (:ids)") suspend fun tags(ids: List<String>): List<TagEntity>
    @Query("SELECT * FROM shopping_list WHERE id IN (:ids)") suspend fun lists(ids: List<String>): List<ShoppingListEntity>
    @Query("SELECT * FROM list_item WHERE id IN (:ids)") suspend fun items(ids: List<String>): List<ListItemEntity>
    @Query("SELECT * FROM purchase WHERE id IN (:ids)") suspend fun purchases(ids: List<String>): List<PurchaseEntity>
    @Query("SELECT * FROM purchase_line WHERE id IN (:ids)") suspend fun purchaseLines(ids: List<String>): List<PurchaseLineEntity>
    @Query("SELECT * FROM receipt_alias WHERE id IN (:ids)") suspend fun aliases(ids: List<String>): List<ReceiptAliasEntity>
    @Query("SELECT * FROM receipt_parser WHERE id IN (:ids)") suspend fun parsers(ids: List<String>): List<ReceiptParserEntity>
    @Query("SELECT * FROM product_link WHERE id IN (:ids)") suspend fun productLinks(ids: List<String>): List<ProductLinkEntity>

    @Query("UPDATE price_record SET recordedBy = :by, deviceName = :device WHERE id = :id AND recordedBy IS NULL")
    suspend fun stampPrice(id: String, by: String, device: String)
}

/** A product row that says it has a photo, and when that photo last changed. */
data class PhotoClaim(val id: String, val photoUpdatedAt: Long)
