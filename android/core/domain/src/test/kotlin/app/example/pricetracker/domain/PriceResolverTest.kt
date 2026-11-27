package app.example.pricetracker.domain

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PriceResolverTest {
    private val today = LocalDate.of(2026, 11, 14)

    private fun rec(
        id: String, store: String, cents: Long, daysAgo: Long,
        offer: Boolean = false, end: LocalDate? = null, created: Long = 0,
    ) = PriceRecord(id, "p", store, cents, "EUR", today.minusDays(daysAgo), created, offer, end)

    @Test fun currentIsMostRecentPerStore() {
        val cur = PriceResolver.currentByStore(
            listOf(rec("1", "A", 100, 30), rec("2", "A", 90, 5), rec("3", "B", 95, 10)), today,
        )
        assertEquals(listOf("A" to 90L, "B" to 95L), cur.map { it.storeId to it.cents })
    }

    @Test fun expiredOfferFallsBackToRegularPrice() {
        val cur = PriceResolver.currentByStore(
            listOf(rec("1", "A", 100, 30), rec("2", "A", 70, 5, offer = true, end = today.minusDays(1))), today,
        )
        assertEquals(100L, cur.single().cents)
    }

    @Test fun offerCountsOnItsEndDateAndWhenOpenEnded() {
        val onEnd = PriceResolver.currentByStore(listOf(rec("1", "A", 70, 1, offer = true, end = today)), today)
        assertEquals(70L, onEnd.single().cents)
        val open = PriceResolver.currentByStore(listOf(rec("1", "A", 70, 1, offer = true)), today)
        assertEquals(70L, open.single().cents)
    }

    @Test fun currentPriceCarriesTheOfferEnd() {
        val cur = PriceResolver.currentByStore(listOf(rec("1", "A", 70, 1, offer = true, end = today)), today)
        assertEquals(today, cur.single().offerEnd)
    }

    @Test fun confirmingWhileShoppingAddsCorrectsOrKeeps() {
        fun current(daysAgo: Long, offer: Boolean = false, end: LocalDate? = null) =
            PriceResolver.currentByStore(listOf(rec("1", "A", 100, daysAgo, offer, end)), today).single()
        fun confirm(expected: CurrentPrice?, cents: Long = 100, offer: Boolean = false, end: LocalDate? = null) =
            PriceResolver.onConfirm(expected, cents, offer, end, today)

        assertEquals(PriceResolver.Confirmed.ADD, confirm(null))
        assertEquals(PriceResolver.Confirmed.ADD, confirm(current(1)))
        assertEquals(PriceResolver.Confirmed.ADD, confirm(current(0), cents = 90))
        assertEquals(PriceResolver.Confirmed.KEEP, confirm(current(0)))
        assertEquals(PriceResolver.Confirmed.KEEP, confirm(current(0, true, today), offer = true, end = today))
        assertEquals(PriceResolver.Confirmed.CORRECT, confirm(current(0), offer = true))
        assertEquals(PriceResolver.Confirmed.CORRECT, confirm(current(0, true)))
        assertEquals(PriceResolver.Confirmed.CORRECT, confirm(current(0, true), offer = true, end = today))
    }

    @Test fun sameDayTieUsesCreationOrder() {
        val cur = PriceResolver.currentByStore(listOf(rec("1", "A", 100, 0, created = 1), rec("2", "A", 110, 0, created = 2)), today)
        assertEquals(110L, cur.single().cents)
    }

    @Test fun staleOnlyAfterThreshold() {
        val cur = PriceResolver.currentByStore(listOf(rec("1", "A", 100, 60), rec("2", "B", 100, 61)), today, 60)
        assertFalse(cur.first { it.storeId == "A" }.stale)
        assertTrue(cur.first { it.storeId == "B" }.stale)
    }

    @Test fun headlineIsLowestAcrossStores() {
        val cur = PriceResolver.currentByStore(listOf(rec("1", "A", 95, 3), rec("2", "B", 89, 12), rec("3", "C", 105, 1)), today)
        assertEquals("B", PriceResolver.headline(cur)?.storeId)
        assertNull(PriceResolver.headline(emptyList()))
    }

    @Test fun unitPrice() {
        assertEquals(PriceResolver.UnitPrice(1000, "kg"), PriceResolver.unitPriceCents(500, 500.0, "g"))
        assertEquals(PriceResolver.UnitPrice(100, "L"), PriceResolver.unitPriceCents(150, 1.5, "L"))
        assertNull(PriceResolver.unitPriceCents(150, null, "L"))
    }

    @Test fun equalDateAndCreatedAtTieBreaksOnIdWhateverTheInputOrder() {
        val a = PriceRecord(id = "a", productId = "p", storeId = "s", cents = 100, currency = "EUR", recordedOn = LocalDate.of(2026, 1, 1))
        val b = a.copy(id = "b", cents = 90)
        val today = LocalDate.of(2026, 1, 2)
        assertEquals(90L, PriceResolver.currentByStore(listOf(a, b), today).single().cents)
        assertEquals(90L, PriceResolver.currentByStore(listOf(b, a), today).single().cents)
    }

    @Test fun unitPriceIgnoresNonFinitePackSizesAndKeepsUnitCaseInsensitive() {
        assertNull(PriceResolver.unitPriceCents(100, Double.NaN, "kg"))
        assertNull(PriceResolver.unitPriceCents(100, Double.POSITIVE_INFINITY, "g"))
        assertEquals("unit", PriceResolver.unitPriceCents(100, 2.0, "Unit")?.perUnit)
        assertEquals("unit", PriceResolver.unitPriceCents(100, 2.0, "unit")?.perUnit)
    }

    @Test fun parseCentsRejectsExponentsSignsAndHugeInput() {
        listOf("1e5", "1E+2", "+5", "-5", "1e999999999", "1,2,3", "1.234.567", "9".repeat(19), "abc").forEach {
            assertNull(it, Money.parseCents(it))
        }
        assertEquals(123_456L, Money.parseCents("1.234,56"))
    }

    @Test fun parseCents() {
        assertEquals(115L, Money.parseCents("1,15"))
        assertEquals(115L, Money.parseCents("1.15"))
        assertEquals(123450L, Money.parseCents("1.234,50"))
        assertEquals(123450L, Money.parseCents("1,234.50"))
        assertEquals(300L, Money.parseCents("3"))
        assertNull(Money.parseCents(""))
        assertNull(Money.parseCents("0"))
        assertNull(Money.parseCents("0.001"))
        assertNull(Money.parseCents("0,004"))
        assertEquals(1L, Money.parseCents("0.005"))
        assertNull(Money.parseCents("-2"))
        assertNull(Money.parseCents("abc"))
    }

    @Test fun formatFollowsLocale() {
        val es = Money.format(115, "EUR", Locale.forLanguageTag("es-ES"))
        assertTrue(es, es.contains("1,15"))
        val us = Money.format(115, "USD", Locale.US)
        assertEquals("\$1.15", us)
    }
}
