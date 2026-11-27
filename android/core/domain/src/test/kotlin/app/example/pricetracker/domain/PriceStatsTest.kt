package app.example.pricetracker.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PriceStatsTest {
    private val today = LocalDate.of(2026, 11, 14)

    private fun rec(id: String, store: String, cents: Long, daysAgo: Long, offer: Boolean = false, created: Long = 0) =
        PriceRecord(id, "p", store, cents, "EUR", today.minusDays(daysAgo), created, offer)

    @Test fun emptyHasNoStats() {
        assertNull(PriceStats.compute(emptyList()))
    }

    @Test fun singleRecordHasNoChange() {
        val s = PriceStats.compute(listOf(rec("1", "A", 100, 3)))!!
        assertNull(s.lastChange)
        assertEquals(100L, s.minCents)
        assertEquals(Trend.FLAT, s.vsLowest.trend)
    }

    @Test fun priceDropIsDown() {
        val s = PriceStats.compute(listOf(rec("1", "A", 200, 30), rec("2", "A", 190, 5)))!!
        val c = s.lastChange!!
        assertEquals(Trend.DOWN, c.trend)
        assertEquals(-10L, c.deltaCents)
        assertEquals(-5.0, c.percent, 0.001)
    }

    @Test fun priceRiseIsUpAndVsLowest() {
        val s = PriceStats.compute(listOf(rec("1", "A", 100, 30), rec("2", "A", 120, 10), rec("3", "A", 110, 1)))!!
        assertEquals(Trend.UP, s.vsLowest.trend)
        assertEquals(10L, s.vsLowest.deltaCents)
        assertEquals(Trend.DOWN, s.lastChange!!.trend)
        assertEquals(110L, s.averageCents)
        assertEquals(Trend.FLAT, s.vsAverage.trend)
    }

    @Test fun flatChange() {
        val s = PriceStats.compute(listOf(rec("1", "A", 100, 30), rec("2", "A", 100, 1)))!!
        assertEquals(Trend.FLAT, s.lastChange!!.trend)
    }

    @Test fun allStoresComparesWithPreviousAtSameStore() {
        val recs = listOf(rec("1", "A", 100, 30), rec("2", "B", 80, 10), rec("3", "A", 90, 1))
        val all = PriceStats.compute(recs)!!
        assertEquals(100L, all.lastChange!!.fromCents)
        assertEquals(80L, all.minCents)
        val b = PriceStats.compute(recs, "B")!!
        assertNull(b.lastChange)
        assertEquals(1, b.count)
    }

    @Test fun offersCountAndSameDayUsesCreatedOrder() {
        val s = PriceStats.compute(
            listOf(rec("b", "A", 70, 2, offer = true, created = 2), rec("a", "A", 100, 2, created = 1)),
        )!!
        assertEquals("b", s.latest.id)
        assertNotNull(s.lastChange)
        assertEquals(Trend.DOWN, s.lastChange!!.trend)
    }
}
