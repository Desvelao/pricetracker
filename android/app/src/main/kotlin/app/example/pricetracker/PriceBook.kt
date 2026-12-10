package app.example.pricetracker

import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.ProductLinkRepository
import app.example.pricetracker.data.repo.Settings
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.ProductLink
import app.example.pricetracker.domain.RemoteMatch
import app.example.pricetracker.domain.RemoteMatcher
import app.example.pricetracker.domain.RemoteState
import app.example.pricetracker.domain.RemoteStore
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * Everything the screens derive prices from, computed once per change of the underlying data.
 *
 * [records] and [stores] are this user's own. Prices from followed feeds ([remote], matched through [links] or a shared
 * barcode, see [RemoteMatcher]) that are included join [recordsByProduct] and [currentByProduct] (so headlines, list
 * totals and plans use them) at remote store ids ([RemoteMatcher.isRemoteStore]); their names come from [storeName].
 * They are read-only and never part of [records], [stores] or [staleEntries].
 */
class Snapshot(
    val products: List<Product>,
    val stores: List<Store>,
    val records: List<PriceRecord>,
    val settings: Settings,
    val today: LocalDate,
    val remote: RemoteState = RemoteState.EMPTY,
    val links: List<ProductLink> = emptyList(),
) {
    val productById = products.associateBy { it.id }
    val storeById = stores.associateBy { it.id }

    /** Remote products shown with each local product (linked or by barcode), per local product id. */
    val remoteMatches: Map<String, List<RemoteMatch>> =
        if (remote.products.isEmpty() && links.isEmpty()) emptyMap() else RemoteMatcher.match(products, links, remote.products)
    val remoteRecords: List<PriceRecord> = if (remoteMatches.isEmpty()) emptyList() else RemoteMatcher.records(remoteMatches, remote)
    val remoteStoreById: Map<String, RemoteStore> = remote.stores.associateBy { RemoteMatcher.STORE_PREFIX + it.id }

    /** Stores that price each product, from the user's own records only (feed rules apply to these, never to remote prices). */
    val ownStoresByProduct: Map<String, Set<String>> by lazy { records.groupBy { it.productId }.mapValues { (_, l) -> l.map { it.storeId }.toSet() } }

    val recordsByProduct: Map<String, List<PriceRecord>> = (records + remoteRecords).groupBy { it.productId }

    /** Current price at each store (remote stores included), cheapest first, per product id. */
    val currentByProduct: Map<String, List<CurrentPrice>> =
        recordsByProduct.mapValues { (_, list) -> PriceResolver.currentByStore(list, today, settings.staleDays) }

    /** Stale current prices of this user's own records, oldest first (the re-check list). */
    val staleEntries: List<PriceResolver.StaleEntry> = PriceResolver.staleEntries(
        if (remoteRecords.isEmpty()) currentByProduct
        else records.groupBy { it.productId }.mapValues { (_, list) -> PriceResolver.currentByStore(list, today, settings.staleDays) },
    )

    /** A store's name: a local store's, or "Store (author)" for a followed feed's store; empty when unknown. */
    fun storeName(storeId: String?): String {
        if (storeId == null) return ""
        storeById[storeId]?.let { return it.name }
        return remoteStoreById[storeId]?.let { "${it.name} (${it.author})" } ?: ""
    }

    fun isRemoteStore(storeId: String) = RemoteMatcher.isRemoteStore(storeId)

    /** Every tag in use, sorted. */
    val allTags: List<String> = products.flatMap { it.tags }.distinct().sorted()

    fun headline(productId: String): CurrentPrice? = PriceResolver.headline(currentByProduct[productId].orEmpty())

    /** Current prices per store (for store detail). */
    fun currentAtStore(storeId: String): Map<String, CurrentPrice> =
        currentByProduct.mapValues { (_, l) -> l.firstOrNull { it.storeId == storeId } }
            .filterValues { it != null }.mapValues { it.value!! }

    fun lastUpdate(storeId: String): LocalDate? =
        records.filter { it.storeId == storeId }.maxOfOrNull { it.recordedOn }
}

/** Prices from followed feeds. The offline flavour has none; the sync flavour reads the feeds it follows. */
interface RemoteCatalog {
    val state: Flow<RemoteState>
}

@Singleton
class PriceBook @Inject constructor(
    catalog: CatalogRepository,
    prices: PriceRepository,
    settings: SettingsRepository,
    links: ProductLinkRepository,
    remote: RemoteCatalog,
    private val time: TimeSource,
) {
    private val shared = combine(remote.state, links.observe()) { r, l -> r to l }

    val snapshot: Flow<Snapshot> = combine(
        catalog.observeProducts(), catalog.observeStores(), prices.observeAll(), settings.settings, shared,
    ) { p, s, r, set, (remoteState, linkList) -> Snapshot(p, s, r, set, time.today(), remoteState, linkList) }
}
