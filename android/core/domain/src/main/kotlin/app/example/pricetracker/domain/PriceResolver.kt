package app.example.pricetracker.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

const val DEFAULT_STALE_DAYS = 60

/** Computes current and headline prices from append-only records. Pure: callers pass `today`. */
object PriceResolver {

    /** An offer stops counting after its end date; everything else always counts. */
    fun isActive(record: PriceRecord, today: LocalDate): Boolean {
        val end = record.offerEnd
        return !(record.isOffer && end != null && end.isBefore(today))
    }

    fun ageDays(recordedOn: LocalDate, today: LocalDate): Long =
        maxOf(0L, ChronoUnit.DAYS.between(recordedOn, today))

    fun isStale(recordedOn: LocalDate, today: LocalDate, staleAfterDays: Int): Boolean =
        ageDays(recordedOn, today) > staleAfterDays

    /**
     * The current price at each store for ONE product: the most recent active record per store.
     * An expired offer is skipped, so the previous regular price applies again.
     */
    fun currentByStore(
        records: List<PriceRecord>,
        today: LocalDate,
        staleAfterDays: Int = DEFAULT_STALE_DAYS,
    ): List<CurrentPrice> =
        records
            .filter { isActive(it, today) }
            .groupBy { it.storeId }
            .map { (storeId, list) ->
                val latest = list.maxWith(compareBy<PriceRecord> { it.recordedOn }.thenBy { it.createdAtMillis }.thenBy { it.id })
                CurrentPrice(
                    storeId = storeId,
                    cents = latest.cents,
                    recordedOn = latest.recordedOn,
                    isOffer = latest.isOffer,
                    stale = isStale(latest.recordedOn, today, staleAfterDays),
                    recordId = latest.id,
                    packSize = latest.packSize,
                    offerEnd = latest.offerEnd.takeIf { latest.isOffer },
                )
            }
            .sortedWith(compareBy<CurrentPrice> { it.cents }.thenByDescending { it.recordedOn }.thenBy { it.storeId })

    /** What a price confirmed while shopping does to the history. */
    enum class Confirmed { ADD, CORRECT, KEEP }

    /**
     * A new record when there was no current price here, it differs, or it is not from today. Today's price with only
     * the offer flag or end date changed is corrected instead: a second record would leave the same price behind as a
     * regular one, which would keep applying after the offer ends.
     */
    fun onConfirm(expected: CurrentPrice?, cents: Long, isOffer: Boolean, offerEnd: LocalDate?, today: LocalDate): Confirmed = when {
        expected == null || expected.cents != cents || expected.recordedOn != today -> Confirmed.ADD
        expected.isOffer != isOffer || expected.offerEnd != offerEnd.takeIf { isOffer } -> Confirmed.CORRECT
        else -> Confirmed.KEEP
    }

    /** The lowest current price across stores (ties: the more recent). Null when no store has a price. */
    fun headline(current: List<CurrentPrice>): CurrentPrice? =
        current.minWithOrNull(compareBy<CurrentPrice> { it.cents }.thenByDescending { it.recordedOn })

    /** Price per base unit (per kg, per litre, per unit), or null when the size is unknown. */
    fun unitPriceCents(cents: Long, packSize: Double?, packUnit: String?): UnitPrice? {
        if (packSize == null || !packSize.isFinite() || packSize <= 0.0 || packUnit == null) return null
        // Size expressed in the base unit (kg, L, or the unit as written).
        val (baseSize, unit) = when (packUnit.lowercase()) {
            "g" -> packSize / 1000.0 to "kg"
            "kg" -> packSize to "kg"
            "ml" -> packSize / 1000.0 to "L"
            "cl" -> packSize / 100.0 to "L"
            "l" -> packSize to "L"
            else -> packSize to packUnit.lowercase()
        }
        return UnitPrice(Math.round(cents / baseSize), unit)
    }

    /** Unit price of a current price: the record's own pack size wins over the product's. */
    fun unitPrice(current: CurrentPrice, product: Product): UnitPrice? =
        unitPriceCents(current.cents, current.packSize ?: product.packSize, product.packUnit)

    /** Every stale current price, oldest first, so the review list starts with what is most out of date. */
    fun staleEntries(currentByProduct: Map<String, List<CurrentPrice>>): List<StaleEntry> =
        currentByProduct
            .flatMap { (productId, list) -> list.filter { it.stale }.map { StaleEntry(productId, it) } }
            .sortedWith(compareBy<StaleEntry> { it.price.recordedOn }.thenBy { it.productId }.thenBy { it.price.storeId })

    data class UnitPrice(val cents: Long, val perUnit: String)

    data class StaleEntry(val productId: String, val price: CurrentPrice)
}
