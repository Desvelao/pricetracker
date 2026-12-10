package app.example.pricetracker.data.repo

import app.example.pricetracker.data.db.ProductDao
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.RemoteProduct
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Taking a product from a followed feed into this user's own products: a copy (name, brand, pack, unit, category and
 * the barcodes no product of this user has yet, so no barcode is ever moved) linked to the feed product, its prices
 * included. Or linking a feed product to an existing product.
 */
@Singleton
class FeedImport @Inject constructor(
    private val catalog: CatalogRepository,
    private val products: ProductDao,
    private val links: ProductLinkRepository,
) {
    /** Creates the copy and its link. Returns the new product's id. */
    suspend fun addFromFeed(remote: RemoteProduct): String {
        val codes = remote.barcodes.map { it.trim() }.filter { it.isNotEmpty() }.distinct().filter { products.findByBarcode(it) == null }
        val id = catalog.saveProduct(
            Product(
                id = "", name = remote.name.trim().take(200), brand = remote.brand, packSize = remote.packSize, packUnit = remote.packUnit,
                pricedPerUnit = remote.pricedPerUnit, category = remote.category, barcodes = codes,
            ),
        )
        links.set(id, remote.id, remote.author, included = true)
        return id
    }

    /** Links [localProductId] to [remote], its prices included. */
    suspend fun link(localProductId: String, remote: RemoteProduct) = links.set(localProductId, remote.id, remote.author, included = true)
}
