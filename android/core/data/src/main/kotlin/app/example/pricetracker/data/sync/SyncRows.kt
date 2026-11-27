package app.example.pricetracker.data.sync

import app.example.pricetracker.data.backup.*
import app.example.pricetracker.data.db.*
import app.example.pricetracker.protocol.SyncChange
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Conversion between database rows and sync rows. A sync row's JSON is the same shape as the backup file's rows
 * (BProduct, BPrice, ...), so the two formats evolve together and new fields need defaults.
 */
internal object SyncRows {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun <T> change(table: String, id: String, updatedAt: Long, deletedAt: Long?, ser: KSerializer<T>, value: T) =
        SyncChange(table, id, updatedAt, deletedAt, json.encodeToJsonElement(ser, value) as JsonObject)

    fun product(r: ProductEntity) = change("product", r.id, r.updatedAt, r.deletedAt, BProduct.serializer(),
        BProduct(r.id, r.name, r.brand, r.packSize, r.packUnit, r.category, r.notes, r.favourite, r.photoUpdatedAt, r.createdAt, r.updatedAt, r.deletedAt, r.mergedInto, r.pricedPerUnit))
    fun store(r: StoreEntity) = change("store", r.id, r.updatedAt, r.deletedAt, BStore.serializer(),
        BStore(r.id, r.name, r.notes, r.createdAt, r.updatedAt, r.deletedAt, r.category, r.parserId))
    fun price(r: PriceRecordEntity) = change("price", r.id, r.updatedAt, r.deletedAt, BPrice.serializer(),
        BPrice(r.id, r.productId, r.storeId, r.cents, r.currency, r.recordedOn, r.isOffer, r.offerEnd, r.packSize, r.source, r.createdAt, r.updatedAt, r.deletedAt, r.recordedBy, r.deviceName))
    fun barcode(r: BarcodeEntity) = change("barcode", r.id, r.updatedAt, r.deletedAt, BBarcode.serializer(),
        BBarcode(r.id, r.productId, r.code, r.createdAt, r.updatedAt, r.deletedAt))
    fun tag(r: TagEntity) = change("tag", r.id, r.updatedAt, r.deletedAt, BTag.serializer(),
        BTag(r.id, r.productId, r.tag, r.createdAt, r.updatedAt, r.deletedAt))
    fun list(r: ShoppingListEntity) = change("list", r.id, r.updatedAt, r.deletedAt, BList.serializer(),
        BList(r.id, r.name, r.createdAt, r.updatedAt, r.deletedAt, r.afterTrip, r.afterTripOverride))
    fun item(r: ListItemEntity) = change("item", r.id, r.updatedAt, r.deletedAt, BItem.serializer(),
        BItem(r.id, r.listId, r.productId, r.quantity, r.ticked, r.createdAt, r.updatedAt, r.deletedAt, r.disabled, r.amount))
    fun purchase(r: PurchaseEntity) = change("purchase", r.id, r.updatedAt, r.deletedAt, BPurchase.serializer(),
        BPurchase(r.id, r.storeId, r.dateEpochDay, r.totalCents, r.currency, r.source, r.sourceRef, r.createdAt, r.updatedAt, r.deletedAt))
    fun purchaseLine(r: PurchaseLineEntity) = change("purchase_line", r.id, r.updatedAt, r.deletedAt, BPurchaseLine.serializer(),
        BPurchaseLine(r.id, r.purchaseId, r.productId, r.label, r.quantity, r.unitCents, r.lineCents, r.priceRecordId, r.sourceRef, r.createdAt, r.updatedAt, r.deletedAt))
    fun alias(r: ReceiptAliasEntity) = change("alias", r.id, r.updatedAt, r.deletedAt, BAlias.serializer(),
        BAlias(r.id, r.storeId, r.aliasKey, r.productId, r.createdAt, r.updatedAt, r.deletedAt))

    fun parser(r: ReceiptParserEntity) = change("parser", r.id, r.updatedAt, r.deletedAt, BParser.serializer(),
        BParser(r.id, r.name, r.config, r.createdAt, r.updatedAt, r.deletedAt))

    /** Parses a row from the server (untrusted). Returns null when it cannot be used. */
    fun <T> parse(ser: KSerializer<T>, obj: JsonObject): T? = runCatching { json.decodeFromJsonElement(ser, obj) }.getOrNull()
}
