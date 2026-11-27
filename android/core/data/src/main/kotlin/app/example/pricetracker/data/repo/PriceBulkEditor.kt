package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.PriceRecordEntity
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Changes several price records at once. Each call is one transaction, ignores deleted and unknown ids, writes only the
 * rows that change (each with a new `updatedAt`) and returns how many were changed. Purchase lines are left alone, as
 * when a single record is edited or deleted.
 */
@Singleton
class PriceBulkEditor @Inject constructor(private val db: AppDatabase, private val time: TimeSource) {
    private val prices get() = db.prices()

    suspend fun delete(ids: Collection<String>): Int = edit(ids) { row, now ->
        prices.softDelete(row.id, now)
        true
    }

    /** A regular price has no offer end; a record that already is an offer keeps its own. */
    suspend fun setOffer(ids: Collection<String>, isOffer: Boolean): Int = edit(ids) { row, now ->
        if (row.isOffer == isOffer) return@edit false
        prices.upsert(row.copy(isOffer = isOffer, offerEnd = null, updatedAt = now))
        true
    }

    /** An offer cannot end before the day it was seen, so an earlier end moves up to the new date. */
    suspend fun setDate(ids: Collection<String>, date: LocalDate): Int {
        val day = date.toEpochDay()
        return edit(ids) { row, now ->
            if (row.recordedOn == day) return@edit false
            prices.upsert(row.copy(recordedOn = day, offerEnd = row.offerEnd?.coerceAtLeast(day), updatedAt = now))
            true
        }
    }

    /**
     * A record never changes store: the old one is deleted and a copy under a new id takes its place. The copy keeps
     * `createdAt`, which orders the records of one day, and who recorded it.
     */
    suspend fun moveToStore(ids: Collection<String>, storeId: String): Int = edit(ids) { row, now ->
        if (row.storeId == storeId) return@edit false
        prices.softDelete(row.id, now)
        prices.upsert(row.copy(id = time.newId(), storeId = storeId, updatedAt = now))
        true
    }

    /** "Still correct": appends a record dated [today] with the same price, offer flag and pack size. */
    suspend fun confirmStillCorrect(ids: Collection<String>, today: LocalDate): Int = edit(ids) { row, now ->
        prices.upsert(
            PriceRecordEntity(
                time.newId(), row.productId, row.storeId, row.cents, row.currency, today.toEpochDay(), row.isOffer, null,
                row.packSize, "review", now, now, null,
            ),
        )
        true
    }

    private suspend fun edit(ids: Collection<String>, change: suspend (PriceRecordEntity, Long) -> Boolean): Int {
        val now = time.nowMillis()
        return db.withTransaction {
            ids.distinct().count { id ->
                val row = prices.get(id)?.takeIf { it.deletedAt == null }
                row != null && change(row, now)
            }
        }
    }
}
