package app.example.pricetracker.domain

data class ListLine(
    val productId: String,
    val quantity: Int,
    /** Estimated kg/litres for a weighed item; its [lineCents] is then an estimate. */
    val amount: Double? = null,
    /** Store with the lowest current price, or null when the item is priced nowhere. */
    val storeId: String?,
    val unitCents: Long?,
    val lineCents: Long?,
    val stale: Boolean,
)

data class StoreTotal(
    val storeId: String,
    /** Sum of the items this store prices (all of them when [complete]). */
    val totalCents: Long,
    val pricedItems: Int,
    /** Items that are priced somewhere; unpriced items are not counted. */
    val totalItems: Int,
    val stale: Boolean,
) {
    val complete: Boolean get() = pricedItems == totalItems
}

data class ListResult(
    val lines: List<ListLine>,
    val bestSplitCents: Long,
    val bestSplitStoreCount: Int,
    val bestSplitStale: Boolean,
    /** Complete stores first, cheapest first; then partial stores, most items priced first. */
    val storeTotals: List<StoreTotal>,
    val cheapestSingleStore: StoreTotal?,
    /** Cheapest single store minus best split; null when no store prices everything. */
    val savingCents: Long?,
    val unpricedProductIds: List<String>,
    /** True when a total includes a weighed item, whose real weight is only known at the till. */
    val estimated: Boolean = false,
)

/** The cheapest plan that uses at most a given number of stores. */
data class LimitedPlan(
    /** Stores actually used (may be fewer than the limit), sorted by id. */
    val storeIds: List<String>,
    val totalCents: Long,
    /** Product id to the store it is bought at. Unpriced items are not included. */
    val assignments: Map<String, String>,
    /** Cheapest single store minus this plan; null when no single store prices everything. */
    val savingVsSingleCents: Long?,
    /** This plan minus the unrestricted best split: what limiting the trips costs. */
    val extraVsBestSplitCents: Long,
)

/** Shopping-list totals. A pure function over the list and the current prices. */
object ListCalculator {

    /**
     * The cheapest way to buy the priced items from at most [maxStores] stores. Every subset of up to [maxStores]
     * stores is tried; inside a subset each item goes to its cheapest store there. A subset must price every priced
     * item to count. Ties prefer fewer stores. Null when nothing on the list is priced or no subset covers it.
     */
    fun bestWithMaxStores(items: List<ListItem>, prices: Map<String, List<CurrentPrice>>, maxStores: Int = 2): LimitedPlan? {
        val priced = items.filter { prices[it.productId].orEmpty().isNotEmpty() }
        if (priced.isEmpty() || maxStores < 1) return null
        val stores = priced.flatMap { item -> prices.getValue(item.productId).map { it.storeId } }.distinct().sorted()

        var best: LimitedPlan? = null
        fun consider(subset: List<String>) {
            var total = 0L
            val assign = linkedMapOf<String, String>()
            for (item in priced) {
                val cheapest = prices.getValue(item.productId).filter { it.storeId in subset }
                    .minWithOrNull(compareBy<CurrentPrice> { it.cents }.thenBy { it.storeId }) ?: return
                total += item.costOf(cheapest.cents)
                assign[item.productId] = cheapest.storeId
            }
            val used = assign.values.distinct().sorted()
            val current = best
            if (current == null || total < current.totalCents || (total == current.totalCents && used.size < current.storeIds.size)) {
                best = LimitedPlan(used, total, assign, null, 0)
            }
        }
        fun subsets(start: Int, chosen: List<String>) {
            if (chosen.isNotEmpty()) consider(chosen)
            if (chosen.size == maxStores) return
            for (i in start until stores.size) subsets(i + 1, chosen + stores[i])
        }
        subsets(0, emptyList())

        val plan = best ?: return null
        val overall = calculate(items, prices)
        return plan.copy(
            savingVsSingleCents = overall.cheapestSingleStore?.let { it.totalCents - plan.totalCents },
            extraVsBestSplitCents = plan.totalCents - overall.bestSplitCents,
        )
    }


    /** [prices] maps product id to its current price at each store. */
    fun calculate(
        items: List<ListItem>,
        prices: Map<String, List<CurrentPrice>>,
        stores: List<Store> = emptyList(),
        productCategories: Map<String, String?> = emptyMap(),
    ): ListResult {
        val lines = items.map { item ->
            val best = prices[item.productId].orEmpty()
                .minWithOrNull(compareBy<CurrentPrice> { it.cents }.thenByDescending { it.recordedOn }.thenBy { it.storeId })
            ListLine(
                productId = item.productId,
                quantity = item.quantity,
                amount = item.amount,
                storeId = best?.storeId,
                unitCents = best?.cents,
                lineCents = best?.let { item.costOf(it.cents) },
                stale = best?.stale ?: false,
            )
        }
        val priced = items.filter { prices[it.productId].orEmpty().isNotEmpty() }
        val unpriced = items.filter { prices[it.productId].orEmpty().isEmpty() }.map { it.productId }

        val storeIds = priced.flatMap { item -> prices.getValue(item.productId).map { it.storeId } }.toSet()
        val categoryOfStore = stores.associate { it.id to it.category?.trim()?.lowercase()?.ifBlank { null } }
        val totals = storeIds.map { storeId ->
            var sum = 0L
            var count = 0
            var stale = false
            for (item in priced) {
                val p = prices.getValue(item.productId).firstOrNull { it.storeId == storeId } ?: continue
                sum += item.costOf(p.cents)
                count++
                if (p.stale) stale = true
            }
            StoreTotal(storeId, sum, count, priced.size, stale)
        }.filter { t ->
            // A categorised store that is only partly priced shows only when it prices an item of its own category.
            val category = categoryOfStore[t.storeId]
            category == null || t.complete || priced.any { item ->
                productCategories[item.productId]?.trim()?.lowercase() == category &&
                    prices.getValue(item.productId).any { it.storeId == t.storeId }
            }
        }
        val ranked = totals.filter { it.complete }.sortedWith(compareBy<StoreTotal> { it.totalCents }.thenBy { it.storeId }) +
            totals.filter { !it.complete }.sortedWith(compareByDescending<StoreTotal> { it.pricedItems }.thenBy { it.totalCents }.thenBy { it.storeId })

        val pricedLines = lines.filter { it.lineCents != null }
        val split = pricedLines.sumOf { it.lineCents!! }
        val cheapest = ranked.firstOrNull { it.complete }
        return ListResult(
            lines = lines,
            bestSplitCents = split,
            bestSplitStoreCount = pricedLines.mapNotNull { it.storeId }.toSet().size,
            bestSplitStale = pricedLines.any { it.stale },
            storeTotals = ranked,
            cheapestSingleStore = cheapest,
            savingCents = cheapest?.let { it.totalCents - split },
            unpricedProductIds = unpriced,
            estimated = priced.any { it.amount != null },
        )
    }
}
