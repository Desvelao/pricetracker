package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.ProductEntity
import app.example.pricetracker.data.photo.PhotoStore
import javax.inject.Inject
import javax.inject.Singleton

/** What a merge moved, for the confirmation message. */
data class MergeResult(val prices: Int, val barcodes: Int, val tags: Int, val listItems: Int)

/**
 * Merges a duplicate product into the one to keep: its price records, barcodes, tags, list items, purchase lines and
 * receipt aliases move to the kept product, the kept product fills its empty fields from the duplicate, and the
 * duplicate is soft-deleted. Nothing is removed, and every changed row gets a new `updatedAt`, so sync carries the
 * merge to the other devices as ordinary row changes.
 */
@Singleton
class ProductMerger @Inject constructor(private val db: AppDatabase, private val time: TimeSource, private val photos: PhotoStore) {
    suspend fun merge(keepId: String, dropId: String): MergeResult? {
        if (keepId == dropId) return null
        return db.withTransaction {
            val products = db.products()
            val keep = products.get(keepId)?.takeIf { it.deletedAt == null } ?: return@withTransaction null
            val drop = products.get(dropId)?.takeIf { it.deletedAt == null } ?: return@withTransaction null
            val now = time.nowMillis()

            val moved = moveChildren(dropId, keepId, now)
            val prices = moved.prices
            val barcodes = moved.barcodes
            val tags = moved.tags
            val items = moveItems(dropId, keepId, now, keep.pricedPerUnit)

            // The kept product takes the duplicate's photo when it has none.
            val carryPhoto = keep.photoUpdatedAt == null && drop.photoUpdatedAt != null && photos.copyIfAbsent(dropId, keepId)
            products.upsert(
                keep.copy(
                    photoUpdatedAt = if (carryPhoto) now else keep.photoUpdatedAt,
                    brand = keep.brand ?: drop.brand, packSize = keep.packSize ?: drop.packSize,
                    packUnit = if (keep.packSize == null) keep.packUnit ?: drop.packUnit else keep.packUnit,
                    category = keep.category ?: drop.category, notes = keep.notes ?: drop.notes,
                    favourite = keep.favourite || drop.favourite, updatedAt = now,
                ),
            )
            products.markMerged(dropId, keepId, now)
            MergeResult(prices, barcodes, tags, items)
        }
    }


    /** A list that has both products ends with one line holding the summed quantity. */
    private suspend fun moveItems(dropId: String, keepId: String, now: Long, keepWeighed: Boolean): Int {
        val products = db.products()
        var items = 0
        val keepItems = products.liveItemsOf(keepId).associateBy { it.listId }
        val changed = mutableListOf<app.example.pricetracker.data.db.ListItemEntity>()
        for (item in products.liveItemsOf(dropId)) {
            val existing = keepItems[item.listId]
            if (existing == null) {
                changed += item.copy(productId = keepId, amount = if (keepWeighed) item.amount ?: 1.0 else null, updatedAt = now)
            } else {
                changed += existing.copy(quantity = (existing.quantity + item.quantity).coerceAtMost(9999), amount = if (keepWeighed) ((existing.amount ?: 1.0) + (item.amount ?: 1.0)).coerceAtMost(9999.0) else null, ticked = existing.ticked && item.ticked, disabled = existing.disabled && item.disabled, updatedAt = now)
                changed += item.copy(deletedAt = now, updatedAt = now)
            }
            items++
        }
        if (changed.isNotEmpty()) products.upsertItemsForMerge(changed)
        return items
    }

    private class Moved(val prices: Int, val barcodes: Int, val tags: Int)

    private suspend fun moveChildren(dropId: String, keepId: String, now: Long): Moved {
        val products = db.products()
        val prices = products.movePrices(dropId, keepId, now)
        products.moveLines(dropId, keepId, now)
        products.moveAliases(dropId, keepId, now)
        val barcodes = products.moveBarcodes(dropId, keepId, now)
        products.retireBarcodes(dropId, now)
        val tags = products.moveTags(dropId, keepId, now)
        products.retireTags(dropId, now)
        return Moved(prices, barcodes, tags)
    }

    /**
     * After a sync: a price, barcode, tag, line or alias that another device created for a duplicate before it heard
     * of the merge still points at the merged-away product, where it would be invisible. Move such rows to the product
     * it was merged into (new `updatedAt`, so the move syncs). Returns how many merged-away products had stragglers.
     */
    /**
     * The live product a merged-away [dup] ended up in: A merged into B, then B into C, resolves to C. Two devices
     * merging A into B and B into A while offline leave a cycle where everything is hidden: the product created first
     * is revived (new `updatedAt`, so it syncs) and the others then point at it. Null when nothing live is reachable.
     */
    private suspend fun liveTarget(dup: ProductEntity, now: Long): ProductEntity? {
        val seen = linkedMapOf(dup.id to dup)
        var current = dup
        while (true) {
            val next = current.mergedInto?.let { db.products().get(it) } ?: return null
            if (next.deletedAt == null) return next
            if (next.id in seen) {
                val revived = seen.values.minBy { it.createdAt }.copy(deletedAt = null, mergedInto = null, updatedAt = now)
                db.products().upsert(revived)
                return revived.takeIf { it.id != dup.id }
            }
            seen[next.id] = next
            current = next
        }
    }

    suspend fun repointMerged(): Int = db.withTransaction {
        val now = time.nowMillis()
        var fixed = 0
        for (listed in db.products().mergedAway()) {
            val dup = db.products().get(listed.id)?.takeIf { it.deletedAt != null && it.mergedInto != null } ?: continue // a cycle may have revived it
            val into = liveTarget(dup, now) ?: continue
            val m = moveChildren(dup.id, into.id, now)
            if (m.prices + m.barcodes + m.tags + moveItems(dup.id, into.id, now, into.pricedPerUnit) > 0) fixed++
        }
        fixed
    }
}
