package app.example.pricetracker

import app.example.pricetracker.data.repo.ListEntry
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.PurchaseLineSummary
import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.Store
import app.example.pricetracker.domain.TextSearch
import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.domain.receipt.ReceiptAlias
import java.time.LocalDate

/*
 * Search, filter and sort of the Lists tab, Products, the Stores tab, store detail and Spending. Pure functions,
 * display only: nothing here changes data, and list totals never depend on them. Search follows [TextSearch]; `names`
 * is the alphabetical order of the user's language ([nameOrder]).
 */

/** Which kind of shown price a screen keeps: any, an old one, an offer, or none at all. */
enum class PriceStatus { ANY, STALE, OFFER, NONE }

private fun PriceStatus.accepts(price: CurrentPrice?): Boolean = when (this) {
    PriceStatus.ANY -> true
    PriceStatus.STALE -> price?.stale == true
    PriceStatus.OFFER -> price?.isOffer == true
    PriceStatus.NONE -> price == null
}

/** Sorts by [name] in the order of the user's language. */
private fun <T> byName(names: Comparator<String>, name: (T) -> String): Comparator<T> = Comparator { a, b -> names.compare(name(a), name(b)) }

/** Cheapest unit price first, grouped by unit so that a price per kg is never ranked against one per litre; unknown last. */
private fun <T> byUnitPrice(unit: (T) -> PriceResolver.UnitPrice?): Comparator<T> =
    compareBy<T> { unit(it) == null }.thenBy { unit(it)?.perUnit ?: "" }.thenBy { unit(it)?.cents ?: 0L }

// ---- Lists tab ---------------------------------------------------------------------------------------------

enum class ListSort { NAME, TOTAL, ITEMS, NEWEST }

data class ListsFilters(val query: String = "", val sort: ListSort = ListSort.NAME) {
    val isActive: Boolean get() = query.isNotBlank()
}

/** [rows] come newest first. */
fun filterLists(rows: List<ListRow>, f: ListsFilters, names: Comparator<String> = nameOrder()): List<ListRow> {
    val found = rows.filter { TextSearch.matches(f.query, it.info.name) }
    val name = byName<ListRow>(names) { it.info.name }
    return when (f.sort) {
        ListSort.NAME -> found.sortedWith(name)
        ListSort.TOTAL -> found.sortedWith(compareByDescending<ListRow> { it.result.bestSplitCents }.then(name))
        ListSort.ITEMS -> found.sortedWith(compareByDescending<ListRow> { it.info.itemCount }.then(name))
        ListSort.NEWEST -> found
    }
}

// ---- Products tab ------------------------------------------------------------------------------------------

enum class ProductSort { NAME, CHEAPEST, UNIT_PRICE, PRICE_RISE, RECENT }

data class ProductsFilters(
    val query: String = "",
    val storeFilter: String? = null,
    val categoryFilter: String? = null,
    val tagFilter: String? = null,
    /** Only products shared in this feed (sync build; an id of the user's own feed). */
    val feedFilter: String? = null,
    val favouritesOnly: Boolean = false,
    /** About the price shown on the row: the headline one, or the chosen store's. */
    val price: PriceStatus = PriceStatus.ANY,
    val sort: ProductSort = ProductSort.NAME,
) {
    val isActive: Boolean
        get() = query.isNotBlank() || storeFilter != null || categoryFilter != null || tagFilter != null || feedFilter != null || favouritesOnly || price != PriceStatus.ANY
}

/** [rows] already show the chosen store's price when there is a store filter, and are kept only if priced there. */
fun filterProducts(rows: List<ProductRow>, f: ProductsFilters, names: Comparator<String> = nameOrder(), inFeed: Set<String>? = null): List<ProductRow> {
    val found = rows.filter { r ->
        val p = r.product
        TextSearch.matches(f.query, p) &&
            (f.categoryFilter == null || p.category == f.categoryFilter) &&
            (f.tagFilter == null || f.tagFilter in p.tags) &&
            (inFeed == null || p.id in inFeed) &&
            (!f.favouritesOnly || p.favourite) &&
            // With a store filter, "no price" means no price at that store, so it is the one case that keeps such rows.
            (f.storeFilter == null || f.price == PriceStatus.NONE || r.headline != null) &&
            f.price.accepts(r.headline)
    }
    val name = byName<ProductRow>(names) { it.product.name }
    val unpricedLast = compareBy<ProductRow> { it.headline == null }
    return found.sortedWith(
        when (f.sort) {
            ProductSort.NAME -> name
            ProductSort.CHEAPEST -> unpricedLast.thenBy { it.headline?.cents ?: 0L }.then(name)
            ProductSort.UNIT_PRICE -> byUnitPrice<ProductRow> { it.unit }.then(name)
            ProductSort.PRICE_RISE -> compareBy<ProductRow> { it.trendPercent == null }.thenByDescending { it.trendPercent ?: 0 }.then(name)
            ProductSort.RECENT -> unpricedLast.thenByDescending { it.headline?.recordedOn ?: LocalDate.MIN }.then(name)
        },
    )
}

// ---- Stores tab --------------------------------------------------------------------------------------------

enum class StoreSort { NAME, MOST_PRODUCTS, OLDEST_UPDATE }

data class StoresFilters(val query: String = "", val staleOnly: Boolean = false, val category: String? = null, val sort: StoreSort = StoreSort.NAME) {
    val isActive: Boolean get() = query.isNotBlank() || staleOnly || category != null
}

/** [categories] are the categories of the products this store currently prices. */
data class StoreRow(val store: Store, val productCount: Int, val lastUpdate: LocalDate?, val stale: Boolean, val categories: Set<String> = emptySet())

fun storeRows(snap: Snapshot): List<StoreRow> = snap.stores.map { store ->
    val last = snap.lastUpdate(store.id)
    val here = snap.currentAtStore(store.id)
    StoreRow(
        store, here.size, last, last != null && PriceResolver.isStale(last, snap.today, snap.settings.staleDays),
        here.keys.mapNotNull { snap.productById[it]?.category }.toSet(),
    )
}

fun filterStores(rows: List<StoreRow>, f: StoresFilters, names: Comparator<String> = nameOrder()): List<StoreRow> {
    val found = rows.filter { TextSearch.matches(f.query, it.store.name) && (!f.staleOnly || it.stale) && (f.category == null || f.category in it.categories) }
    val name = byName<StoreRow>(names) { it.store.name }
    return when (f.sort) {
        StoreSort.NAME -> found.sortedWith(name)
        StoreSort.MOST_PRODUCTS -> found.sortedWith(compareByDescending<StoreRow> { it.productCount }.then(name))
        // Never-updated stores count as the oldest.
        StoreSort.OLDEST_UPDATE -> found.sortedWith(compareBy<StoreRow> { it.lastUpdate ?: LocalDate.MIN }.then(name))
    }
}

// ---- Store detail ------------------------------------------------------------------------------------------

enum class StoreProductSort { NAME, PRICE, UNIT_PRICE, PRICE_GAP, RECENT }

data class StoreDetailFilters(
    val query: String = "",
    val cheapestOnly: Boolean = false,
    val tag: String? = null,
    val category: String? = null,
    val sort: StoreProductSort = StoreProductSort.NAME,
    val favouritesOnly: Boolean = false,
    val price: PriceStatus = PriceStatus.ANY,
) {
    val isActive: Boolean get() = query.isNotBlank() || cheapestOnly || tag != null || category != null || favouritesOnly || price != PriceStatus.ANY
}

/** A product priced at the store; [bestCents] is the headline (lowest current) price over all stores. */
data class StoreProductRow(val product: Product, val current: CurrentPrice, val bestCents: Long?) {
    val cheapestHere: Boolean get() = bestCents != null && bestCents >= current.cents
    /** How much dearer this store is than the best one; 0 when it is the cheapest. */
    val gapCents: Long get() = if (bestCents == null) 0L else maxOf(0L, current.cents - bestCents)
}

fun storeProductRows(snap: Snapshot, storeId: String): List<StoreProductRow> =
    snap.currentAtStore(storeId).entries.mapNotNull { (pid, cur) ->
        snap.productById[pid]?.let { StoreProductRow(it, cur, snap.headline(pid)?.cents) }
    }

fun filterStoreProducts(rows: List<StoreProductRow>, f: StoreDetailFilters, names: Comparator<String> = nameOrder()): List<StoreProductRow> {
    val found = rows.filter { r ->
        val p = r.product
        TextSearch.matches(f.query, p) &&
            (!f.cheapestOnly || r.cheapestHere) &&
            (!f.favouritesOnly || p.favourite) &&
            (f.tag == null || f.tag in p.tags) &&
            (f.category == null || p.category == f.category) &&
            f.price.accepts(r.current)
    }
    val name = byName<StoreProductRow>(names) { it.product.name }
    return found.sortedWith(
        when (f.sort) {
            StoreProductSort.NAME -> name
            StoreProductSort.PRICE -> compareBy<StoreProductRow> { it.current.cents }.then(name)
            StoreProductSort.UNIT_PRICE -> byUnitPrice<StoreProductRow> { PriceResolver.unitPrice(it.current, it.product) }.then(name)
            StoreProductSort.PRICE_GAP -> compareByDescending<StoreProductRow> { it.gapCents }.then(name)
            StoreProductSort.RECENT -> compareByDescending<StoreProductRow> { it.current.recordedOn }.then(name)
        },
    )
}

// ---- Spending ----------------------------------------------------------------------------------------------

enum class PurchaseSort { DATE, AMOUNT }

/** [purchases] come newest first. A null [storeId] keeps every store. */
fun filterPurchases(purchases: List<PurchaseSummary>, storeId: String?, sort: PurchaseSort): List<PurchaseSummary> {
    val found = purchases.filter { storeId == null || it.storeId == storeId }
    return when (sort) {
        PurchaseSort.DATE -> found
        // A stable sort: equal totals stay newest first.
        PurchaseSort.AMOUNT -> found.sortedByDescending { it.totalCents }
    }
}

// ---- Lines of one purchase -------------------------------------------------------------------------------

enum class PurchaseLineSort { NAME, AMOUNT, RECEIPT }

data class PurchaseLineFilters(val query: String = "", val category: String? = null, val tag: String? = null) {
    val isActive: Boolean get() = query.isNotBlank() || category != null || tag != null
}

/** A line of a purchase; [index] is its place in the purchase (receipt order), which quantity edits go by. */
data class PurchaseLineRow(val index: Int, val line: PurchaseLineSummary, val product: Product?) {
    /** The product's name, else the text printed on the receipt. */
    val name: String get() = product?.name ?: line.label
}

/** Found by product name, brand or printed text. A line without a product only passes when no category or tag is chosen. */
fun filterPurchaseLines(
    rows: List<PurchaseLineRow>, f: PurchaseLineFilters, sort: PurchaseLineSort, names: Comparator<String> = nameOrder(),
): List<PurchaseLineRow> {
    val found = rows.filter { r ->
        TextSearch.matches(f.query, listOf(r.name, r.product?.brand, r.line.label)) &&
            (f.category == null || r.product?.category == f.category) &&
            (f.tag == null || r.product?.tags.orEmpty().contains(f.tag))
    }
    val name = byName<PurchaseLineRow>(names) { it.name }
    return found.sortedWith(
        when (sort) {
            PurchaseLineSort.NAME -> name.thenBy { it.index }
            PurchaseLineSort.AMOUNT -> compareByDescending<PurchaseLineRow> { it.line.lineCents }.then(name)
            PurchaseLineSort.RECEIPT -> compareBy { it.index }
        },
    )
}

// ---- Receipt names of a store ------------------------------------------------------------------------------

data class AliasRow(val alias: ReceiptAlias, val product: Product)

/** The names remembered at one store, alphabetically; names of deleted products are left out. */
fun storeAliasRows(aliases: List<ReceiptAlias>, products: Map<String, Product>, storeId: String, names: Comparator<String>): List<AliasRow> =
    aliases.filter { it.storeId == storeId }
        .mapNotNull { a -> products[a.productId]?.let { AliasRow(a, it) } }
        .sortedWith(byName(names) { it.alias.key })

/** Found by the receipt text or by the product's name or brand. */
fun filterAliasRows(rows: List<AliasRow>, query: String): List<AliasRow> =
    rows.filter { TextSearch.matches(query, listOf(it.alias.key, it.product.name, it.product.brand)) }

// ---- Shopping mode ---------------------------------------------------------------------------------------

/** The entries of a shopping trip whose product matches [query] (name, brand, barcode). A blank query keeps all; order is kept. */
fun filterShoppingEntries(entries: List<ListEntry>, query: String, productById: Map<String, Product>): List<ListEntry> =
    if (query.isBlank()) entries
    else entries.filter { e -> productById[e.item.productId]?.let { TextSearch.matches(query, it) } == true }
