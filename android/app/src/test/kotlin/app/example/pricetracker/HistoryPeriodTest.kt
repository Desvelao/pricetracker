package app.example.pricetracker

import app.example.pricetracker.domain.PriceRecord
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryPeriodTest {
    private val today = LocalDate.of(2026, 11, 25)

    private fun rec(date: LocalDate) = PriceRecord(
        id = date.toString(), productId = "p", storeId = "s", cents = 100, currency = "EUR",
        recordedOn = date, createdAtMillis = 0,
    )

    private val records = listOf(today, today.minusDays(7), today.minusDays(8), today.minusMonths(1), today.minusMonths(3), today.minusYears(1), today.minusYears(2)).map(::rec)

    private fun days(p: HistoryPeriod, from: LocalDate? = null, to: LocalDate? = null): List<LocalDate> {
        val (f, t) = periodBounds(p, today, from, to)
        return filterByPeriod(records, f, t).map { it.recordedOn }
    }

    @Test fun lastWeekKeepsSevenDaysBackInclusive() {
        assertEquals(listOf(today, today.minusDays(7)), days(HistoryPeriod.WEEK))
    }

    @Test fun lastMonthAndThreeMonthsUseCalendarMonths() {
        assertEquals(listOf(today, today.minusDays(7), today.minusDays(8), today.minusMonths(1)), days(HistoryPeriod.MONTH))
        assertEquals(5, days(HistoryPeriod.THREE_MONTHS).size)
    }

    @Test fun lastYearKeepsTheDayOneYearBackAndAllKeepsEverything() {
        assertEquals(6, days(HistoryPeriod.YEAR).size)
        assertEquals(7, days(HistoryPeriod.ALL).size)
    }

    @Test fun customRangeIsInclusiveAtBothEnds() {
        val from = today.minusMonths(3)
        val to = today.minusMonths(1)
        assertEquals(listOf(today.minusMonths(1), today.minusMonths(3)), days(HistoryPeriod.CUSTOM, from, to))
    }

    @Test fun aReversedCustomRangeIsSwapped() {
        assertEquals(periodBounds(HistoryPeriod.CUSTOM, today, today.minusDays(5), today), periodBounds(HistoryPeriod.CUSTOM, today, today, today.minusDays(5)))
    }
}
