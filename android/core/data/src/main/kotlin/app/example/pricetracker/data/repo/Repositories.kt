package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.*
import app.example.pricetracker.domain.DuplicateCandidate
import app.example.pricetracker.domain.DuplicateFinder
import app.example.pricetracker.domain.ListItem
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map

/** Time comes from here so tests can fake it. Production follows the phone's current zone. */
interface TimeSource {
    fun nowMillis(): Long
    fun today(): LocalDate
    fun newId(): String = UUID.randomUUID().toString()

    /**
     * Sync tells the clock the newest `updatedAt` it has seen from other devices. [nowMillis] then never returns
     * less than that plus one, so an edit made on a slow phone still beats the row it replaces instead of being ignored.
     */
    fun observe(updatedAt: Long) {}
}

@Singleton
class SystemTimeSource @Inject constructor() : TimeSource {
    private val floor = java.util.concurrent.atomic.AtomicLong(0)
    override fun nowMillis(): Long = maxOf(System.currentTimeMillis(), floor.get() + 1)
    // A pulled row with a silly timestamp (garbage, or a phone with a wrong clock) must not drag every later edit of this
    // phone into the future: the floor never goes beyond the same tolerance that rows are validated with.
    override fun observe(updatedAt: Long) {
        val limit = System.currentTimeMillis() + app.example.pricetracker.data.backup.RowLimits.TIME_TOLERANCE_MILLIS
        floor.accumulateAndGet(updatedAt.coerceAtMost(limit), ::maxOf)
    }
    override fun today(): LocalDate = LocalDate.now(ZoneId.systemDefault())
}

// ---- mappers -------------------------------------------------------------------------------------------------

internal fun ProductEntity.toDomain(tags: List<String> = emptyList(), barcodes: List<String> = emptyList()) = Product(
    id = id, name = name, brand = brand, packSize = packSize, packUnit = packUnit, category = category, notes = notes,
    favourite = favourite, tags = tags, barcodes = barcodes, photoVersion = photoUpdatedAt,
    pricedPerUnit = pricedPerUnit,
)

/** Tags are stored trimmed, lower-case and without duplicates; blank ones are dropped. */
internal fun normaliseTags(tags: List<String>): List<String> =
    tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

internal fun normaliseBarcodes(codes: List<String>): List<String> =
    codes.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
internal fun StoreEntity.toDomain() = Store(id, name, notes, category, parserId)
internal fun PriceRecordEntity.toDomain() = PriceRecord(
    id = id, productId = productId, storeId = storeId, cents = cents, currency = currency,
    recordedOn = LocalDate.ofEpochDay(recordedOn), createdAtMillis = createdAt, isOffer = isOffer,
    offerEnd = offerEnd?.let(LocalDate::ofEpochDay), packSize = packSize, source = source,
    recordedBy = recordedBy, deviceName = deviceName,
)

/** What finishing a shopping trip does with the bought (ticked) items. Unbought and skipped items never change. */
enum class AfterTrip {
    /** A recurrent list: bought items are unticked and stay for the next trip. */
    KEEP,
    /** Bought items stay on the list as skipped. */
    SKIP,
    /** Bought items are removed from the list. */
    DELETE;

    companion object {
        /** Stored and imported values are untrusted: anything unknown is [SKIP]. */
        fun of(name: String?): AfterTrip = ofOrNull(name) ?: SKIP

        /** For a list's own mode, where anything unknown means it has none. */
        fun ofOrNull(name: String?): AfterTrip? = entries.firstOrNull { it.name == name }
    }
}

data class ListInfo(val id: String, val name: String, val itemCount: Int, val afterTripOverride: AfterTrip? = null) {
    /** What finishing a trip does: the list's own mode, else [default] (the general setting). */
    fun afterTrip(default: AfterTrip): AfterTrip = afterTripOverride ?: default
}
/** Sets both after-trip columns: the list's own mode and the legacy one older app versions read. */
internal fun ShoppingListEntity.withAfterTrip(mode: AfterTrip?) =
    copy(afterTrip = (mode ?: AfterTrip.SKIP).name, afterTripOverride = mode?.name)

data class ListEntry(val id: String, val item: ListItem, val ticked: Boolean, val disabled: Boolean = false)

/** Entries that count for totals, plans and shopping mode: items skipped this time are left out. */
fun List<ListEntry>.active(): List<ListEntry> = filterNot { it.disabled }

// ---- catalogue: products and stores -------------------------------------------------------------------------

@Singleton
class CatalogRepository @Inject constructor(
    private val products: ProductDao,
    private val stores: StoreDao,
    private val prices: PriceDao,
    private val time: TimeSource,
    private val db: AppDatabase,
) {
    /** Products with their tags and barcodes. */
    fun observeProducts(): Flow<List<Product>> =
        combine(products.observeActive(), products.observeAllTags(), products.observeAllBarcodes()) { rows, tags, codes ->
            val tagsBy = tags.groupBy({ it.productId }, { it.tag })
            val codesBy = codes.groupBy({ it.productId }, { it.code })
            rows.map { it.toDomain(tagsBy[it.id].orEmpty().distinct().sorted(), codesBy[it.id].orEmpty().sorted()) }
        }

    fun observeStores(): Flow<List<Store>> = stores.observeActive().map { it.map(StoreEntity::toDomain) }
    fun observeBarcodes(productId: String): Flow<List<String>> =
        products.observeBarcodes(productId).map { list -> list.map { it.code } }

    /** Every tag in use, for suggestions in the product form and the filter menu. */
    fun observeAllTags(): Flow<List<String>> =
        products.observeAllTags().map { rows -> rows.map { it.tag }.distinct().sorted() }

    /** The live product that owns this barcode, if any. */
    /** Products that probably are the same item (they share a barcode, which only happens after a sync). */
    fun observeDuplicates(): Flow<List<DuplicateCandidate>> =
        products.observeLiveCodes().map { rows -> DuplicateFinder.byBarcode(rows.map { it.productId to it.code }) }

    suspend fun productForBarcode(code: String): Product? =
        products.findByBarcode(code.trim())?.toDomain()

    suspend fun setFavourite(id: String, favourite: Boolean) = products.setFavourite(id, favourite, time.nowMillis())

    /**
     * Saves a product; a blank id creates it. Returns the id. [Product.tags] and [Product.barcodes] are the full
     * desired sets: rows no longer listed are soft-deleted, new ones inserted, and a code or tag that was removed
     * earlier is revived instead of duplicated. The photo is not touched here (see PhotoStore).
     */
    suspend fun saveProduct(p: Product): String = db.withTransaction {
        val now = time.nowMillis()
        val existing = if (p.id.isBlank()) null else products.get(p.id)
        val id = existing?.id ?: time.newId()
        products.upsert(
            ProductEntity(
                id = id, name = p.name.trim(), brand = p.brand?.trim()?.ifBlank { null }, packSize = p.packSize,
                packUnit = p.packUnit?.trim()?.ifBlank { null }, category = p.category?.trim()?.ifBlank { null },
                notes = p.notes?.trim()?.ifBlank { null }, favourite = p.favourite,
                photoUpdatedAt = existing?.photoUpdatedAt, createdAt = existing?.createdAt ?: now, updatedAt = now, deletedAt = null,
                mergedInto = existing?.mergedInto, pricedPerUnit = p.pricedPerUnit,
            ),
        )
        val wantedTags = normaliseTags(p.tags).toSet()
        val tagRows = products.tagsOf(id)
        val tagChanges = tagRows.mapNotNull { row ->
            when {
                row.tag in wantedTags && row.deletedAt != null -> row.copy(deletedAt = null, updatedAt = now)
                row.tag !in wantedTags && row.deletedAt == null -> row.copy(deletedAt = now, updatedAt = now)
                else -> null
            }
        } + (wantedTags - tagRows.map { it.tag }.toSet()).map { TagEntity(time.newId(), id, it, now, now, null) }
        if (tagChanges.isNotEmpty()) products.upsertTags(tagChanges)

        val wantedCodes = normaliseBarcodes(p.barcodes).toSet()
        val codeRows = products.barcodesOf(id)
        val codeChanges = codeRows.mapNotNull { row ->
            when {
                row.code in wantedCodes && row.deletedAt != null -> row.copy(deletedAt = null, updatedAt = now)
                row.code !in wantedCodes && row.deletedAt == null -> row.copy(deletedAt = now, updatedAt = now)
                else -> null
            }
        } + (wantedCodes - codeRows.map { it.code }.toSet()).map { BarcodeEntity(time.newId(), id, it, now, now, null) }
        if (codeChanges.isNotEmpty()) products.upsertBarcodes(codeChanges)
        // A barcode identifies one product: a code now claimed here is released from any other product.
        for (code in wantedCodes) releaseBarcode(code, id, now)
        id
    }

    /** Adds one barcode to an existing product without touching its other data (scan "add to existing"). */
    suspend fun addBarcode(productId: String, code: String) {
        val clean = code.trim()
        if (clean.isEmpty()) return
        db.withTransaction {
        val now = time.nowMillis()
        val rows = products.barcodesOf(productId)
        val same = rows.firstOrNull { it.code == clean }
        when {
            same == null -> products.upsertBarcode(BarcodeEntity(time.newId(), productId, clean, now, now, null))
            same.deletedAt != null -> products.upsertBarcode(same.copy(deletedAt = null, updatedAt = now))
        }
        releaseBarcode(clean, productId, now)
        }
    }

    private suspend fun releaseBarcode(code: String, keepProductId: String, now: Long) {
        val others = products.othersWithCode(code, keepProductId)
        if (others.isNotEmpty()) products.upsertBarcodes(others.map { it.copy(deletedAt = now, updatedAt = now) })
    }

    suspend fun saveStore(s: Store): String {
        val now = time.nowMillis()
        val existing = if (s.id.isBlank()) null else stores.get(s.id)
        val id = existing?.id ?: time.newId()
        stores.upsert(StoreEntity(id, s.name.trim(), s.notes?.trim()?.ifBlank { null }, s.category?.trim()?.ifBlank { null }, existing?.createdAt ?: now, now, null, existing?.parserId))
        return id
    }

    /** How many price records deleting this product hides, for the confirmation text. */
    suspend fun recordsAffectedByProduct(id: String) = prices.countForProduct(id)
    suspend fun recordsAffectedByStore(id: String) = prices.countForStore(id)

    suspend fun deleteProduct(id: String) = products.softDelete(id, time.nowMillis())
    suspend fun deleteStore(id: String) = stores.softDelete(id, time.nowMillis())
}

// ---- prices -------------------------------------------------------------------------------------------------

@Singleton
class PriceRepository @Inject constructor(
    private val prices: PriceDao,
    private val time: TimeSource,
) {
    /** All visible records (live product, live store), newest first. */
    fun observeAll(): Flow<List<PriceRecord>> = prices.observeVisible().map { it.map(PriceRecordEntity::toDomain) }

    /** Appends a new record. A new price never overwrites an old one. */
    suspend fun add(
        productId: String, storeId: String, cents: Long, currency: String, date: LocalDate,
        isOffer: Boolean = false, offerEnd: LocalDate? = null, packSize: Double? = null, source: String = "manual",
    ): String {
        val now = time.nowMillis()
        val id = time.newId()
        prices.upsert(
            PriceRecordEntity(
                id, productId, storeId, cents, currency, date.toEpochDay(), isOffer,
                if (isOffer) offerEnd?.toEpochDay() else null, packSize, source, now, now, null,
            ),
        )
        return id
    }

    /** Corrects one record in place (the only way a record changes). */
    suspend fun correct(id: String, cents: Long, date: LocalDate, isOffer: Boolean, offerEnd: LocalDate?) {
        val row = prices.get(id) ?: return
        prices.upsert(
            row.copy(
                cents = cents, recordedOn = date.toEpochDay(), isOffer = isOffer,
                offerEnd = if (isOffer) offerEnd?.toEpochDay() else null, updatedAt = time.nowMillis(),
            ),
        )
    }

    suspend fun delete(id: String) = prices.softDelete(id, time.nowMillis())
}

// ---- shopping lists -----------------------------------------------------------------------------------------

@Singleton
class ListRepository @Inject constructor(
    private val lists: ListDao,
    private val time: TimeSource,
    private val db: AppDatabase,
) {
    fun observeLists(): Flow<List<ListInfo>> =
        kotlinx.coroutines.flow.combine(lists.observeLists(), lists.observeAllItems()) { l, items ->
            val counts = items.groupingBy { it.listId }.eachCount()
            l.map { ListInfo(it.id, it.name, counts[it.id] ?: 0, AfterTrip.ofOrNull(it.afterTripOverride)) }
        }

    fun observeList(id: String): Flow<ListInfo?> =
        kotlinx.coroutines.flow.combine(lists.observeList(id), lists.observeItems(id)) { l, items ->
            l?.let { ListInfo(it.id, it.name, items.size, AfterTrip.ofOrNull(it.afterTripOverride)) }
        }

    /** Items of every list, keyed by list id (for the totals shown on the Lists tab). */
    fun observeAllEntries(): Flow<Map<String, List<ListEntry>>> =
        lists.observeAllItems().map { rows ->
            rows.groupBy({ it.listId }, { ListEntry(it.id, ListItem(it.productId, it.quantity, it.amount), it.ticked, it.disabled) })
        }

    fun observeEntries(listId: String): Flow<List<ListEntry>> =
        lists.observeItems(listId).map { rows -> rows.map { ListEntry(it.id, ListItem(it.productId, it.quantity, it.amount), it.ticked, it.disabled) } }

    /** [afterTrip] is the list's own mode; null (the usual case) follows the general setting. */
    suspend fun create(name: String, afterTrip: AfterTrip? = null): String {
        val now = time.nowMillis()
        val id = time.newId()
        lists.upsertList(ShoppingListEntity(id, name.trim(), now, now, null).withAfterTrip(afterTrip))
        return id
    }

    suspend fun rename(id: String, name: String) {
        val l = lists.observeList(id).firstOrNull() ?: return
        lists.upsertList(l.copy(name = name.trim(), updatedAt = time.nowMillis()))
    }

    /** Sets the list's own mode, or with null makes it follow the general setting again. */
    suspend fun setAfterTrip(id: String, mode: AfterTrip?) {
        val l = lists.observeList(id).firstOrNull() ?: return
        lists.upsertList(l.withAfterTrip(mode).copy(updatedAt = time.nowMillis()))
    }

    /**
     * Ends a trip: applies [mode] to the bought items (ticked and not skipped). Their purchase lines are detached first,
     * because a later tick of the same item would otherwise move this trip's line to the new day.
     */
    suspend fun completeTrip(listId: String, mode: AfterTrip) = db.withTransaction {
        val now = time.nowMillis()
        val bought = lists.items(listId).filter { it.ticked && !it.disabled }.map { it.id }
        bought.chunked(BULK_CHUNK).forEach { ids ->
            db.purchases().detachItemLines(ids, now)
            when (mode) {
                AfterTrip.KEEP -> lists.untickMany(ids, now)
                AfterTrip.SKIP -> lists.setDisabledMany(ids, true, now)
                AfterTrip.DELETE -> lists.softDeleteItems(ids, now)
            }
        }
    }

    /** [copySuffix] is the localised word added to the name of the copy, e.g. "copy". */
    suspend fun duplicate(id: String, copySuffix: String = "copy"): String? = db.withTransaction {
        val src = lists.observeList(id).firstOrNull() ?: return@withTransaction null
        val newId = create("${src.name} ($copySuffix)", AfterTrip.ofOrNull(src.afterTripOverride))
        val now = time.nowMillis()
        lists.upsertItems(lists.items(id).map { it.copy(id = time.newId(), listId = newId, ticked = false, createdAt = now, updatedAt = now) })
        newId
    }

    suspend fun delete(id: String) = db.withTransaction {
        val now = time.nowMillis()
        lists.softDeleteItemsOfList(id, now)
        lists.softDeleteList(id, now)
    }

    /** Adds an item, or raises the quantity when the product is already on the list. A skipped item is included again. */
    suspend fun addItem(listId: String, productId: String, quantity: Int = 1) {
        val now = time.nowMillis()
        val existing = lists.items(listId).firstOrNull { it.productId == productId }
        if (existing != null && existing.disabled) {
            lists.upsertItem(existing.copy(disabled = false, updatedAt = now))
        } else if (existing != null) {
            // An item priced per unit keeps its amount: adding it again changes nothing.
            if (existing.amount == null) lists.upsertItem(existing.copy(quantity = (existing.quantity + quantity).coerceAtLeast(1), updatedAt = now))
        } else {
            val amount = if (lists.pricedPerUnitAmong(listOf(productId)).isNotEmpty()) DEFAULT_AMOUNT else null
            lists.upsertItem(ListItemEntity(time.newId(), listId, productId, quantity.coerceAtLeast(1), false, now, now, null, amount = amount))
        }
    }

    /** Bulk [addItem] (quantity 1 each): reads the list once; products already on it get quantity + 1, skipped ones are included again. */
    suspend fun addItems(listId: String, productIds: Collection<String>) {
        val ids = productIds.distinct()
        if (ids.isEmpty()) return
        val now = time.nowMillis()
        val existing = lists.items(listId).associateBy { it.productId }
        val weighed = ids.chunked(BULK_CHUNK).flatMap { lists.pricedPerUnitAmong(it) }.toSet()
        val rows = ids.mapNotNull { pid ->
            val row = existing[pid]
            when {
                row == null -> ListItemEntity(time.newId(), listId, pid, 1, false, now, now, null, amount = if (pid in weighed) DEFAULT_AMOUNT else null)
                row.disabled -> row.copy(disabled = false, updatedAt = now)
                row.amount != null -> null
                else -> row.copy(quantity = (row.quantity + 1).coerceAtLeast(1), updatedAt = now)
            }
        }
        rows.chunked(BULK_CHUNK).forEach { lists.upsertItems(it) }
    }

    suspend fun setQuantity(itemId: String, quantity: Int) {
        val row = lists.getItem(itemId) ?: return
        if (quantity <= 0) lists.softDeleteItem(itemId, time.nowMillis())
        else lists.upsertItem(row.copy(quantity = quantity, updatedAt = time.nowMillis()))
    }

    /** Sets the estimated amount (in the product's unit) of an item priced per unit; between 0.001 and 9999. */
    suspend fun setAmount(itemId: String, amount: Double) {
        val row = lists.getItem(itemId) ?: return
        if (!amount.isFinite()) return
        lists.upsertItem(row.copy(amount = amount.coerceIn(0.001, 9999.0), updatedAt = time.nowMillis()))
    }

    suspend fun setTicked(itemId: String, ticked: Boolean) {
        val row = lists.getItem(itemId) ?: return
        lists.upsertItem(row.copy(ticked = ticked, updatedAt = time.nowMillis()))
    }

    /** Skips or re-includes an item. Skipping also unticks it; the caller removes any shopping line it had. */
    suspend fun setDisabled(itemId: String, disabled: Boolean) {
        val row = lists.getItem(itemId) ?: return
        lists.upsertItem(row.copy(disabled = disabled, ticked = row.ticked && !disabled, updatedAt = time.nowMillis()))
    }

    suspend fun removeItem(itemId: String) = lists.softDeleteItem(itemId, time.nowMillis())

    /** Bulk [setDisabled]. The caller removes the shopping lines of items that were ticked. */
    suspend fun setDisabled(itemIds: Collection<String>, disabled: Boolean) {
        val now = time.nowMillis()
        itemIds.distinct().chunked(BULK_CHUNK).forEach { lists.setDisabledMany(it, disabled, now) }
    }

    /** Bulk [removeItem]. */
    suspend fun removeItems(itemIds: Collection<String>) {
        val now = time.nowMillis()
        itemIds.distinct().chunked(BULK_CHUNK).forEach { lists.softDeleteItems(it, now) }
    }
}

/** Largest id list sent in one `IN (...)` query, safely below SQLite's variable limit. */
internal const val BULK_CHUNK = 500

/** An item priced per unit starts at one unit until the user gives a better guess. */
internal const val DEFAULT_AMOUNT = 1.0
