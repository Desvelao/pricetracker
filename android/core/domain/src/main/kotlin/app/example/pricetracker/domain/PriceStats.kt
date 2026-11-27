package app.example.pricetracker.domain

import java.time.LocalDate

/** Direction of a price change; UP is worse for the shopper, DOWN is better. */
enum class Trend { UP, DOWN, FLAT }

/** Change between two prices. [percent] is relative to [fromCents]. */
data class PriceChange(
    val fromCents: Long,
    val toCents: Long,
    val since: LocalDate,
) {
    val deltaCents: Long get() = toCents - fromCents
    val percent: Double get() = if (fromCents == 0L) 0.0 else deltaCents * 100.0 / fromCents
    val trend: Trend get() = when {
        deltaCents > 0 -> Trend.UP
        deltaCents < 0 -> Trend.DOWN
        else -> Trend.FLAT
    }
}

data class PriceStats(
    val count: Int,
    val minCents: Long,
    val maxCents: Long,
    val averageCents: Long,
    val latest: PriceRecord,
    val firstDate: LocalDate,
    /** Latest price against the one before it (same store when filtered); null with a single record. */
    val lastChange: PriceChange?,
    /** Latest price against the lowest price ever recorded. */
    val vsLowest: PriceChange,
    /** Latest price against the average of all records. */
    val vsAverage: PriceChange,
) {
    companion object {
        private val order = compareBy<PriceRecord>({ it.recordedOn }, { it.createdAtMillis }, { it.id })

        /** Records of one product, oldest first, optionally limited to one store. Pack price, offers included. */
        fun series(records: List<PriceRecord>, storeId: String? = null): List<PriceRecord> =
            records.filter { storeId == null || it.storeId == storeId }.sortedWith(order)

        /** Statistics over [records] (all stores when [storeId] is null); null when there are none. */
        fun compute(records: List<PriceRecord>, storeId: String? = null): PriceStats? {
            val s = series(records, storeId)
            if (s.isEmpty()) return null
            val latest = s.last()
            // "All stores": the previous price is the previous record at the latest record's store, so the
            // change compares like with like instead of jumping between stores.
            val previous = s.dropLast(1).lastOrNull { it.storeId == latest.storeId }
            val min = s.minBy { it.cents }
            val avg = s.sumOf { it.cents } / s.size
            return PriceStats(
                count = s.size,
                minCents = min.cents,
                maxCents = s.maxOf { it.cents },
                averageCents = avg,
                latest = latest,
                firstDate = s.first().recordedOn,
                lastChange = previous?.let { PriceChange(it.cents, latest.cents, it.recordedOn) },
                vsLowest = PriceChange(min.cents, latest.cents, min.recordedOn),
                vsAverage = PriceChange(avg, latest.cents, s.first().recordedOn),
            )
        }
    }
}
