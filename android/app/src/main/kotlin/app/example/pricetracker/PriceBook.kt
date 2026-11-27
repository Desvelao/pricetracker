package app.example.pricetracker

import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.Settings
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** Everything the screens derive prices from, computed once per change of the underlying data. */
class Snapshot(
    val products: List<Product>,
    val stores: List<Store>,
    val records: List<PriceRecord>,
    val settings: Settings,
    val today: LocalDate,
) {
    val productById = products.associateBy { it.id }
    val storeById = stores.associateBy { it.id }
    val recordsByProduct: Map<String, List<PriceRecord>> = records.groupBy { it.productId }

    /** Current price at each store, cheapest first, per product id. */
    val currentByProduct: Map<String, List<CurrentPrice>> =
        recordsByProduct.mapValues { (_, list) -> PriceResolver.currentByStore(list, today, settings.staleDays) }

    /** Stale current prices, oldest first (the re-check list). */
    val staleEntries: List<PriceResolver.StaleEntry> = PriceResolver.staleEntries(currentByProduct)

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

@Singleton
class PriceBook @Inject constructor(
    catalog: CatalogRepository,
    prices: PriceRepository,
    settings: SettingsRepository,
    private val time: TimeSource,
) {
    val snapshot: Flow<Snapshot> = combine(
        catalog.observeProducts(), catalog.observeStores(), prices.observeAll(), settings.settings,
    ) { p, s, r, set -> Snapshot(p, s, r, set, time.today()) }
}
