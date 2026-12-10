package app.example.pricetracker.domain

import java.time.LocalDate

/**
 * Prices from followed feeds (other people's prices, read-only). They are never stored with this user's data: the
 * sync flavour keeps them apart and the app combines them with its own prices for display and list totals, after
 * matching each remote product to a local one ([RemoteMatcher]).
 */
data class RemoteProduct(
    val id: String,
    val name: String,
    val barcodes: List<String>,
    val author: String,
    val brand: String? = null,
    val packSize: Double? = null,
    val packUnit: String? = null,
    val pricedPerUnit: Boolean = false,
    val category: String? = null,
)

data class RemoteStore(val id: String, val name: String, val author: String)

data class RemotePrice(
    val id: String,
    val productId: String,
    val storeId: String,
    val cents: Long,
    val currency: String,
    val recordedOn: LocalDate,
    val createdAtMillis: Long = 0,
    val isOffer: Boolean = false,
    val offerEnd: LocalDate? = null,
    val packSize: Double? = null,
    val author: String,
)

/** Everything followed, as of the last sync. */
data class RemoteState(
    val products: List<RemoteProduct> = emptyList(),
    val stores: List<RemoteStore> = emptyList(),
    val prices: List<RemotePrice> = emptyList(),
) {
    companion object { val EMPTY = RemoteState() }
}

/** This user's link from a local product to a remote one (and whether its prices count). */
data class ProductLink(
    val id: String,
    val localProductId: String,
    val sourceUser: String,
    val remoteProductId: String,
    val included: Boolean,
)

/**
 * A remote product shown with a local one: through an explicit [link], or a shared barcode. [available] is false when a
 * linked remote product is gone (deleted, or its feed stopped or unfollowed): "source unavailable".
 */
data class RemoteMatch(
    val remoteProductId: String,
    val name: String?,
    val author: String,
    val included: Boolean,
    val available: Boolean,
    val link: ProductLink?,
)

object RemoteMatcher {
    /** Store ids of remote prices get this prefix, so they never clash with local stores. */
    const val STORE_PREFIX = "r:"
    /** Ids of remote price records get this prefix, so they are never taken for local ones. */
    const val RECORD_PREFIX = "r:"

    fun isRemoteStore(storeId: String) = storeId.startsWith(STORE_PREFIX)
    fun isRemoteRecord(recordId: String) = recordId.startsWith(RECORD_PREFIX)

    /**
     * For each local product, the remote products shown with it: every explicit link (an unavailable one included), and
     * every remote product sharing a barcode that has no link to it (included by default).
     */
    fun match(products: List<Product>, links: List<ProductLink>, remote: List<RemoteProduct>): Map<String, List<RemoteMatch>> {
        val remoteById = remote.associateBy { it.id }
        val byBarcode = HashMap<String, MutableList<RemoteProduct>>()
        for (r in remote) for (code in r.barcodes.toSet()) byBarcode.getOrPut(code.trim()) { mutableListOf() } += r
        val linksByProduct = links.groupBy { it.localProductId }
        val out = HashMap<String, List<RemoteMatch>>()
        for (p in products) {
            val own = linksByProduct[p.id].orEmpty()
            val linked = own.map { l ->
                val r = remoteById[l.remoteProductId]
                RemoteMatch(l.remoteProductId, r?.name, r?.author ?: l.sourceUser, l.included, r != null, l)
            }
            val linkedIds = own.map { it.remoteProductId }.toSet()
            val byCode = p.barcodes.flatMap { byBarcode[it.trim()].orEmpty() }.distinctBy { it.id }
                .filter { it.id !in linkedIds }
                .map { RemoteMatch(it.id, it.name, it.author, included = true, available = true, link = null) }
            val all = linked + byCode
            if (all.isNotEmpty()) out[p.id] = all
        }
        return out
    }

    /**
     * Current prices of every remote product, cheapest first, at namespaced remote stores (whether or not the product
     * matches one of this user's): for browsing feeds.
     */
    fun currentByRemoteProduct(state: RemoteState, today: LocalDate): Map<String, List<CurrentPrice>> =
        state.prices.groupBy { it.productId }.mapValues { (_, list) ->
            PriceResolver.currentByStore(list.map { r ->
                PriceRecord(
                    id = RECORD_PREFIX + r.id, productId = r.productId, storeId = STORE_PREFIX + r.storeId, cents = r.cents,
                    currency = r.currency, recordedOn = r.recordedOn, createdAtMillis = r.createdAtMillis,
                    isOffer = r.isOffer, offerEnd = r.offerEnd, packSize = r.packSize, source = "feed", recordedBy = r.author,
                )
            }, today)
        }

    /** For each remote product, the local products it is shown with (linked or by barcode, included or not). */
    fun localByRemote(matches: Map<String, List<RemoteMatch>>): Map<String, List<String>> =
        matches.flatMap { (localId, list) -> list.map { it.remoteProductId to localId } }.groupBy({ it.first }, { it.second })

    /**
     * The included remote prices as price records of the local products they match, at namespaced remote stores. A
     * remote price matched to two local products counts for both.
     */
    fun records(matches: Map<String, List<RemoteMatch>>, state: RemoteState): List<PriceRecord> {
        val pricesByProduct = state.prices.groupBy { it.productId }
        return matches.flatMap { (localId, list) ->
            list.filter { it.included && it.available }.flatMap { m ->
                pricesByProduct[m.remoteProductId].orEmpty().map { r ->
                    PriceRecord(
                        id = RECORD_PREFIX + r.id, productId = localId, storeId = STORE_PREFIX + r.storeId, cents = r.cents,
                        currency = r.currency, recordedOn = r.recordedOn, createdAtMillis = r.createdAtMillis,
                        isOffer = r.isOffer, offerEnd = r.offerEnd, packSize = r.packSize, source = "feed", recordedBy = r.author,
                    )
                }
            }
        }
    }
}
