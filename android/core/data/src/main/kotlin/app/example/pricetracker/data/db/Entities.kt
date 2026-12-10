package app.example.pricetracker.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// Every row: UUID key plus UTC epoch-millisecond timestamps and soft delete, so sync needs no data migration.
// There are no foreign keys on purpose: soft delete and out-of-order merge imports must never cascade.

@Entity(tableName = "product")
data class ProductEntity(
    @PrimaryKey val id: String,
    val name: String,
    val brand: String?,
    val packSize: Double?,
    val packUnit: String?,
    val category: String?,
    val notes: String?,
    @ColumnInfo(defaultValue = "0") val favourite: Boolean,
    /** When the product's photo file last changed; null means no photo. The file is photos/<id>.jpg. */
    val photoUpdatedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    /** Set on a duplicate that was merged away: the product it was merged into. Late rows pointing here are moved. */
    val mergedInto: String? = null,
    /** Priced per one [packUnit] and measured at the till (see [app.example.pricetracker.domain.Product.pricedPerUnit]). */
    @ColumnInfo(defaultValue = "0") val pricedPerUnit: Boolean = false,
)

@Entity(tableName = "store")
data class StoreEntity(
    @PrimaryKey val id: String,
    val name: String,
    val notes: String?,
    val category: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    /** The receipt parser used when scanning at this store; null means the built-in generic parser. */
    val parserId: String? = null,
)

@Entity(tableName = "price_record", indices = [Index("productId"), Index("storeId")])
data class PriceRecordEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val storeId: String,
    val cents: Long,
    val currency: String,
    /** Day the price was seen, as an epoch day. */
    val recordedOn: Long,
    val isOffer: Boolean,
    /** Last day the offer applies, as an epoch day. */
    val offerEnd: Long?,
    val packSize: Double?,
    /** "manual", "shopping" (later: "receipt"). */
    val source: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    /** Who recorded it (the sync account name) and on which device; null for a purely local record. */
    val recordedBy: String? = null,
    val deviceName: String? = null,
)

@Entity(tableName = "barcode", indices = [Index("productId"), Index("code")])
data class BarcodeEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val code: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Entity(tableName = "product_tag", indices = [Index("productId"), Index("tag")])
data class TagEntity(
    @PrimaryKey val id: String,
    val productId: String,
    /** Stored trimmed and lower-case. */
    val tag: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Entity(tableName = "shopping_list")
data class ShoppingListEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    /** Legacy, never read: [afterTripOverride] or "SKIP", written for older app versions that sync with this one. */
    @ColumnInfo(defaultValue = "SKIP") val afterTrip: String = "SKIP",
    /** The list's own after-trip mode, an `AfterTrip` name. Null: the list follows the general setting. */
    val afterTripOverride: String? = null,
)

@Entity(tableName = "list_item", indices = [Index("listId"), Index("productId")])
data class ListItemEntity(
    @PrimaryKey val id: String,
    val listId: String,
    val productId: String,
    val quantity: Int,
    val ticked: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
    /** Skipped this time: stays on the list but is ignored by totals, plans and shopping mode. */
    @ColumnInfo(defaultValue = "0") val disabled: Boolean = false,
    /** Estimated amount (in the product's unit) for a product priced per unit; null for a counted item. */
    val amount: Double? = null,
)

/** A shop visit: a scanned receipt ("receipt") or a ticked shopping list ("shopping", [sourceRef] = the list id). */
@Entity(tableName = "purchase", indices = [Index("storeId"), Index("dateEpochDay"), Index("source", "sourceRef")])
data class PurchaseEntity(
    @PrimaryKey val id: String,
    val storeId: String,
    val dateEpochDay: Long,
    /** What was paid: the receipt's printed total, or the sum of the ticked lines. */
    val totalCents: Long,
    val currency: String,
    val source: String,
    val sourceRef: String?,
    /** When the kept receipt photo last changed; null means none. Each phone keeps its own (not in the sync payload). */
    val photoUpdatedAt: Long?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

@Entity(tableName = "purchase_line", indices = [Index("purchaseId"), Index("productId"), Index("sourceRef")])
data class PurchaseLineEntity(
    @PrimaryKey val id: String,
    val purchaseId: String,
    val productId: String?,
    /** The text as printed on the receipt, or the product name for a shopping line. */
    val label: String,
    /** A count, or kg/litres for a weighed receipt line. */
    val quantity: Double,
    val unitCents: Long,
    /** What was paid for the line (after any discount). */
    val lineCents: Long,
    val priceRecordId: String?,
    /** For a shopping line: the list item id, so ticking again updates the same line. */
    val sourceRef: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

/** Remembers that, at this store, this receipt text means this product. [aliasKey] is the normalised text. */
@Entity(tableName = "receipt_alias", indices = [Index("storeId", "aliasKey")])
data class ReceiptAliasEntity(
    @PrimaryKey val id: String,
    val storeId: String,
    val aliasKey: String,
    val productId: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

/**
 * Links one of this user's products to a product in a followed price feed (sync flavour), so that product's feed
 * prices show with this one. [remoteProductId] is the feed copy's id; [sourceUser] the feed author's username.
 * [included]: the feed prices count in this product's prices and in list totals. Synced (type `product_link`).
 */
@Entity(tableName = "product_link", indices = [Index("localProductId")])
data class ProductLinkEntity(
    @PrimaryKey val id: String,
    val localProductId: String,
    val sourceUser: String,
    val remoteProductId: String,
    @ColumnInfo(defaultValue = "1") val included: Boolean = true,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

/**
 * A receipt parser: how one kind of receipt is laid out. [config] is the JSON of a ParserConfig (see
 * ParserConfigCodec); a stored or pulled value that does not parse falls back to the generic rules.
 */
@Entity(tableName = "receipt_parser")
data class ReceiptParserEntity(
    @PrimaryKey val id: String,
    val name: String,
    val config: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

/**
 * Rows changed while sync is enabled, filled by SQLite triggers (see AppDatabase.createSyncTriggers), so every write
 * path is covered without the repositories knowing about sync. [tbl] is the protocol table name.
 */
@Entity(tableName = "sync_outbox")
data class SyncOutboxEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0,
    val tbl: String,
    val rowId: String,
)

/** One row (id 1). [applying] is 1 while pulled rows are written, so they are not queued to be pushed back. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val id: Int = 1,
    val enabled: Int,
    val applying: Int,
    /** The last server sequence number applied for the current space. */
    val cursor: Long,
)
