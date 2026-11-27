package app.example.pricetracker.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListCalculatorTest {
    private val day = LocalDate.of(2026, 11, 14)

    private fun p(store: String, cents: Long, stale: Boolean = false) =
        CurrentPrice(store, cents, day, isOffer = false, stale = stale, recordId = "$store$cents")

    // The table in PLAN.md: milk x6, olive oil x1, coffee x2 over stores A, B, C (C has no coffee price).
    private val prices = mapOf(
        "milk" to listOf(p("A", 95), p("B", 89), p("C", 105)),
        "oil" to listOf(p("A", 850), p("B", 920), p("C", 795)),
        "coffee" to listOf(p("A", 310), p("B", 340)),
    )
    private val items = listOf(ListItem("milk", 6), ListItem("oil", 1), ListItem("coffee", 2))

    @Test fun planExample() {
        val r = ListCalculator.calculate(items, prices)
        assertEquals(1949L, r.bestSplitCents)
        assertEquals(3, r.bestSplitStoreCount)
        assertEquals(listOf("B", "C", "A"), r.lines.map { it.storeId })
        assertEquals("A", r.cheapestSingleStore?.storeId)
        assertEquals(2040L, r.cheapestSingleStore?.totalCents)
        assertEquals(91L, r.savingCents)
        assertEquals(listOf("A", "B", "C"), r.storeTotals.map { it.storeId })
    }

    @Test fun incompleteStoreIsPartialAndNotRankedFirst() {
        val c = ListCalculator.calculate(items, prices).storeTotals.single { it.storeId == "C" }
        assertEquals(1425L, c.totalCents)
        assertEquals(2, c.pricedItems)
        assertEquals(3, c.totalItems)
        assertFalse(c.complete)
    }

    @Test fun unpricedItemIsFlaggedAndLeftOutOfTotals() {
        val r = ListCalculator.calculate(items + ListItem("soap", 1), prices)
        assertEquals(listOf("soap"), r.unpricedProductIds)
        assertEquals(1949L, r.bestSplitCents)
        assertNull(r.lines.last().lineCents)
        assertTrue(r.storeTotals.first { it.storeId == "A" }.complete)
    }

    @Test fun staleFlagPropagates() {
        val r = ListCalculator.calculate(
            listOf(ListItem("milk", 1)),
            mapOf("milk" to listOf(p("A", 95, stale = true), p("B", 120))),
        )
        assertTrue(r.bestSplitStale)
        assertTrue(r.storeTotals.first { it.storeId == "A" }.stale)
        assertFalse(r.storeTotals.first { it.storeId == "B" }.stale)
    }

    @Test fun noStoreCompleteMeansNoSaving() {
        val r = ListCalculator.calculate(
            listOf(ListItem("a", 1), ListItem("b", 1)),
            mapOf("a" to listOf(p("X", 100)), "b" to listOf(p("Y", 200))),
        )
        assertNull(r.cheapestSingleStore)
        assertNull(r.savingCents)
        assertEquals(300L, r.bestSplitCents)
    }

    @Test fun listWithNoItems() {
        val r = ListCalculator.calculate(emptyList(), emptyMap())
        assertEquals(0L, r.bestSplitCents)
        assertTrue(r.storeTotals.isEmpty())
    }

    @Test fun categorisedPartialStoreIsHiddenUnlessItPricesItsCategory() {
        val stores = listOf(Store("A", "A"), Store("B", "B"), Store("C", "Hardware", category = "Hardware"))
        val pr = mapOf("milk" to listOf(p("A", 95), p("B", 89), p("C", 99)), "oil" to listOf(p("A", 850), p("B", 920)))
        val its = listOf(ListItem("milk", 1), ListItem("oil", 1))
        // C prices only milk (grocery): hidden. Uncategorised stores stay.
        val hidden = ListCalculator.calculate(its, pr, stores, mapOf("milk" to "grocery", "oil" to "grocery"))
        assertEquals(setOf("A", "B"), hidden.storeTotals.map { it.storeId }.toSet())
        // Same store, but milk counts as hardware: shown as partial.
        val shown = ListCalculator.calculate(its, pr, stores, mapOf("milk" to " hardware ", "oil" to "grocery"))
        assertEquals(setOf("A", "B", "C"), shown.storeTotals.map { it.storeId }.toSet())
        // No store info: old behaviour.
        assertEquals(3, ListCalculator.calculate(its, pr).storeTotals.size)
        // Totals still use every price.
        assertEquals(hidden.bestSplitCents, ListCalculator.calculate(its, pr).bestSplitCents)
    }

    @Test fun weighedItemCostsPricePerKgTimesAmountAndMarksTheResultEstimated() {
        val prices = mapOf(
            "tom" to listOf(CurrentPrice("a", 299, java.time.LocalDate.of(2026, 1, 1), false, false, "r1")),
            "milk" to listOf(CurrentPrice("a", 100, java.time.LocalDate.of(2026, 1, 1), false, false, "r2")),
        )
        val r = ListCalculator.calculate(listOf(ListItem("tom", 1, 1.5), ListItem("milk", 2)), prices)
        assertEquals(449L + 200L, r.bestSplitCents) // 2.99 * 1.5 = 4.485 -> 449
        assertTrue(r.estimated)
        assertEquals(649L, r.storeTotals.single().totalCents)
        assertEquals(1.5, r.lines.first().amount!!, 0.0)
    }

    @Test fun listWithoutWeighedItemsIsNotEstimated() {
        val prices = mapOf("milk" to listOf(CurrentPrice("a", 100, java.time.LocalDate.of(2026, 1, 1), false, false, "r2")))
        assertEquals(false, ListCalculator.calculate(listOf(ListItem("milk", 3)), prices).estimated)
    }
}
