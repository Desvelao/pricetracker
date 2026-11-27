package app.example.pricetracker

import app.example.pricetracker.domain.PriceRecord
import java.time.LocalDate

/** The periods the full price history can be limited to. Presets count back from today. */
enum class HistoryPeriod(val label: Int) {
    WEEK(R.string.range_1w),
    MONTH(R.string.range_1m),
    THREE_MONTHS(R.string.range_3m),
    YEAR(R.string.range_1y),
    ALL(R.string.range_all),
    CUSTOM(R.string.range_custom),
}

/** First and last day (both inclusive) of [period]; null means unbounded. [from] and [to] only matter for CUSTOM. */
fun periodBounds(period: HistoryPeriod, today: LocalDate, from: LocalDate?, to: LocalDate?): Pair<LocalDate?, LocalDate?> = when (period) {
    HistoryPeriod.WEEK -> today.minusWeeks(1) to null
    HistoryPeriod.MONTH -> today.minusMonths(1) to null
    HistoryPeriod.THREE_MONTHS -> today.minusMonths(3) to null
    HistoryPeriod.YEAR -> today.minusYears(1) to null
    HistoryPeriod.ALL -> null to null
    HistoryPeriod.CUSTOM -> if (from != null && to != null && to.isBefore(from)) to to from else from to to
}

fun filterByPeriod(records: List<PriceRecord>, from: LocalDate?, to: LocalDate?): List<PriceRecord> =
    records.filter { (from == null || !it.recordedOn.isBefore(from)) && (to == null || !it.recordedOn.isAfter(to)) }
