package app.example.pricetracker.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase3DomainTest {
    private val day = LocalDate.of(2026, 11, 14)

    private fun p(store: String, cents: Long, stale: Boolean = false, on: LocalDate = day, pack: Double? = null) =
        CurrentPrice(store, cents, on, isOffer = false, stale = stale, recordId = "$store$cents", packSize = pack)

    // Same table as ListCalculatorTest: milk x6, olive oil x1, coffee x2; store C has no coffee price.
    private val prices = mapOf(
        "milk" to listOf(p("A", 95), p("B", 89), p("C", 105)),
        "oil" to listOf(p("A", 850), p("B", 920), p("C", 795)),
        "coffee" to listOf(p("A", 310), p("B", 340)),
    )
    private val items = listOf(ListItem("milk", 6), ListItem("oil", 1), ListItem("coffee", 2))

    // ---- limited-store split ------------------------------------------------------------------------------

    @Test fun twoStorePlanOnPlanExample() {
        val plan = ListCalculator.bestWithMaxStores(items, prices, maxStores = 2)!!
        assertEquals(listOf("A", "C"), plan.storeIds)
        assertEquals(1985L, plan.totalCents)
        assertEquals(mapOf("milk" to "A", "oil" to "C", "coffee" to "A"), plan.assignments)
        assertEquals(55L, plan.savingVsSingleCents)      // Store A alone is 20,40
        assertEquals(36L, plan.extraVsBestSplitCents)    // best split is 19,49
    }

    @Test fun threeStoresEqualsTheBestSplit() {
        val plan = ListCalculator.bestWithMaxStores(items, prices, maxStores = 3)!!
        assertEquals(1949L, plan.totalCents)
        assertEquals(0L, plan.extraVsBestSplitCents)
        assertEquals(listOf("A", "B", "C"), plan.storeIds)
    }

    @Test fun oneStoreIsTheCheapestCompleteStore() {
        val plan = ListCalculator.bestWithMaxStores(items, prices, maxStores = 1)!!
        assertEquals(listOf("A"), plan.storeIds)
        assertEquals(2040L, plan.totalCents)
        assertEquals(0L, plan.savingVsSingleCents)
    }

    @Test fun tieUsesFewerStores() {
        val tie = mapOf("a" to listOf(p("X", 100), p("Y", 100)), "b" to listOf(p("X", 200), p("Y", 200)))
        val plan = ListCalculator.bestWithMaxStores(listOf(ListItem("a", 1), ListItem("b", 1)), tie, 2)!!
        assertEquals(1, plan.storeIds.size)
    }

    @Test fun noSubsetCoversEverythingMeansNoPlan() {
        val split = mapOf("a" to listOf(p("X", 100)), "b" to listOf(p("Y", 100)), "c" to listOf(p("Z", 100)))
        assertNull(ListCalculator.bestWithMaxStores(listOf(ListItem("a", 1), ListItem("b", 1), ListItem("c", 1)), split, 2))
    }

    @Test fun unpricedItemsAreIgnoredAndAllUnpricedGivesNull() {
        val plan = ListCalculator.bestWithMaxStores(items + ListItem("soap", 1), prices, 2)!!
        assertFalse("soap" in plan.assignments)
        assertNull(ListCalculator.bestWithMaxStores(listOf(ListItem("soap", 1)), prices, 2))
        assertNull(ListCalculator.bestWithMaxStores(emptyList(), prices, 2))
    }

    // ---- unit price and stale review ----------------------------------------------------------------------

    @Test fun recordPackSizeOverridesTheProductSize() {
        val milk = Product("milk", "Milk", packSize = 1.0, packUnit = "L")
        assertEquals(PriceResolver.UnitPrice(100, "L"), PriceResolver.unitPrice(p("A", 100), milk))
        assertEquals(PriceResolver.UnitPrice(50, "L"), PriceResolver.unitPrice(p("A", 100, pack = 2.0), milk))
        assertNull(PriceResolver.unitPrice(p("A", 100), Product("x", "X")))
    }

    @Test fun currentByStoreKeepsTheRecordPackSize() {
        val rec = PriceRecord("1", "milk", "A", 100, "EUR", day, packSize = 2.0)
        assertEquals(2.0, PriceResolver.currentByStore(listOf(rec), day).single().packSize)
    }

    @Test fun staleEntriesAreOldestFirstAndOnlyStale() {
        val old = day.minusDays(100)
        val older = day.minusDays(200)
        val entries = PriceResolver.staleEntries(
            mapOf(
                "milk" to listOf(p("A", 95, stale = true, on = old), p("B", 89)),
                "oil" to listOf(p("C", 795, stale = true, on = older)),
            ),
        )
        assertEquals(listOf("oil" to "C", "milk" to "A"), entries.map { it.productId to it.price.storeId })
    }

    // ---- CSV ----------------------------------------------------------------------------------------------

    @Test fun csvHasHeaderRowsAndLocaleIndependentNumbers() {
        val milk = Product("milk", "Whole milk", brand = "Brand, Inc", packSize = 1.0, packUnit = "L", category = "Dairy", tags = listOf("fresh", "daily"))
        val store = Store("A", "Store \"A\"")
        val rec = PriceRecord("1", "milk", "A", 115, "EUR", day, isOffer = true, offerEnd = day.plusDays(3), source = "shopping")
        val lines = CsvExporter.toCsv(listOf(rec), mapOf("milk" to milk), mapOf("A" to store)).split("\r\n")
        assertEquals(CsvExporter.HEADER.joinToString(","), lines[0])
        assertEquals(
            "2026-11-14,Whole milk,\"Brand, Inc\",Dairy,fresh;daily,\"Store \"\"A\"\"\",1.15,EUR,yes,2026-11-17,1,L,1.15,L,shopping",
            lines[1],
        )
        assertEquals("", lines[2])
    }

    @Test fun csvNeutralisesFormulasAndSkipsOrphans() {
        val evil = Product("e", "=HYPERLINK(\"http://x\")")
        val ok = Store("A", "+cmd")
        val good = PriceRecord("1", "e", "A", 5, "EUR", day)
        val orphan = PriceRecord("2", "gone", "A", 5, "EUR", day)
        val csv = CsvExporter.toCsv(listOf(good, orphan), mapOf("e" to evil), mapOf("A" to ok))
        val rows = csv.trimEnd().split("\r\n")
        assertEquals(2, rows.size)
        assertTrue(rows[1], rows[1].contains("\"'=HYPERLINK(\"\"http://x\"\")\""))
        assertTrue(rows[1], rows[1].contains(",'+cmd,"))
    }

    @Test fun csvNeutralisesTheCurrencyAndQuotesSpecialCells() {
        val p = Product("p", "Milk, \"whole\"\nlitre")
        val s = Store("A", "Shop")
        val r = PriceRecord("1", "p", "A", 5, "=cmd|' /C calc'!A0", day)
        val csv = CsvExporter.toCsv(listOf(r), mapOf("p" to p), mapOf("A" to s))
        assertTrue(csv, csv.contains(",'=cmd|"))
        assertTrue(csv, csv.contains("\"Milk, \"\"whole\"\"\nlitre\""))
    }
}
