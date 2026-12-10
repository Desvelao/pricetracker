package app.example.pricetracker.data.repo

import app.example.pricetracker.data.db.ProductLinkDao
import app.example.pricetracker.data.db.ProductLinkEntity
import app.example.pricetracker.domain.ProductLink
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Links from this user's products to products in followed feeds. A link decides whether the remote product's prices
 * count for the local one; without a link, a shared barcode shows them (counted). Every edit sets a new `updatedAt`.
 */
@Singleton
class ProductLinkRepository @Inject constructor(private val links: ProductLinkDao, private val time: TimeSource) {
    fun observe(): Flow<List<ProductLink>> = links.observeActive().map { rows -> rows.map { it.toDomain() } }

    /** Links [localProductId] to [remoteProductId] (or updates the link) with [included]. Revives a removed link. */
    suspend fun set(localProductId: String, remoteProductId: String, sourceUser: String, included: Boolean) {
        val now = time.nowMillis()
        val old = links.find(localProductId, remoteProductId)
        links.upsert(
            old?.copy(included = included, sourceUser = sourceUser, updatedAt = now, deletedAt = null)
                ?: ProductLinkEntity(time.newId(), localProductId, sourceUser, remoteProductId, included, now, now, null),
        )
    }

    /** Removes a link (soft delete). A product sharing a barcode still shows, counted. */
    suspend fun unlink(id: String) {
        val row = links.get(id)?.takeIf { it.deletedAt == null } ?: return
        val now = time.nowMillis()
        links.upsert(row.copy(deletedAt = now, updatedAt = now))
    }

    private fun ProductLinkEntity.toDomain() = ProductLink(id, localProductId, sourceUser, remoteProductId, included)
}
