package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.TagEntity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Edits many products in one transaction: add or remove tags, set or clear the category, delete. Like
 * [ProductMerger] it works on the DAOs directly, every changed row gets a new `updatedAt` (so sync and merge see
 * it) and nothing is ever hard-deleted. Deleting only hides the products, as the single delete does.
 */
@Singleton
class ProductBulkEditor @Inject constructor(private val db: AppDatabase, private val time: TimeSource) {

    /** Adds [add] to and removes [remove] from the tags of every live product in [ids]. Returns the products changed. */
    suspend fun editTags(ids: Collection<String>, add: Collection<String>, remove: Collection<String>): Int {
        val toAdd = normaliseTags(add.toList()).toSet()
        val toRemove = normaliseTags(remove.toList()).toSet() - toAdd
        if (ids.isEmpty() || (toAdd.isEmpty() && toRemove.isEmpty())) return 0
        return db.withTransaction {
            val products = db.products()
            val now = time.nowMillis()
            var changed = 0
            for (id in live(ids)) {
                val rows = products.tagsOf(id)
                val out = mutableListOf<TagEntity>()
                for (tag in toAdd) {
                    // Two devices can add the same tag offline, leaving duplicate rows: any live one is enough.
                    val same = rows.filter { it.tag == tag }
                    when {
                        same.isEmpty() -> out += TagEntity(time.newId(), id, tag, now, now, null)
                        same.none { it.deletedAt == null } -> out += same.first().copy(deletedAt = null, updatedAt = now)
                    }
                }
                for (tag in toRemove) {
                    rows.filter { it.tag == tag && it.deletedAt == null }.forEach { out += it.copy(deletedAt = now, updatedAt = now) }
                }
                if (out.isNotEmpty()) { products.upsertTags(out); changed++ }
            }
            changed
        }
    }

    /** Sets the category of every live product in [ids]; blank or null clears it. Returns the products changed. */
    suspend fun setCategory(ids: Collection<String>, category: String?): Int {
        val clean = category?.trim()?.ifBlank { null }
        val now = time.nowMillis()
        return db.withTransaction { live(ids).chunked(BULK_CHUNK).sumOf { db.products().setCategoryMany(it, clean, now) } }
    }

    /** Soft-deletes the products. Returns how many were deleted. */
    suspend fun delete(ids: Collection<String>): Int {
        val now = time.nowMillis()
        return db.withTransaction { live(ids).chunked(BULK_CHUNK).sumOf { db.products().softDeleteMany(it, now) } }
    }

    /** Live price records of these products, for the delete confirmation. */
    suspend fun affectedRecords(ids: Collection<String>): Int =
        ids.distinct().chunked(BULK_CHUNK).sumOf { db.prices().countForProducts(it) }

    private suspend fun live(ids: Collection<String>): List<String> =
        ids.distinct().chunked(BULK_CHUNK).flatMap { db.products().liveIds(it) }
}
