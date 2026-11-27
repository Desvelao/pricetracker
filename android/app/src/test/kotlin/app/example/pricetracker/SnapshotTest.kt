package app.example.pricetracker

import app.example.pricetracker.data.repo.Settings
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import app.example.pricetracker.ui.groupedByCategory
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotTest {
    private val today = LocalDate.of(2026, 11, 14)
    private fun rec(id: String, store: String, cents: Long, daysAgo: Long) =
        PriceRecord(id, "milk", store, cents, "EUR", today.minusDays(daysAgo))

    private val snap = Snapshot(
        products = listOf(Product("milk", "Milk"), Product("soap", "Soap")),
        stores = listOf(Store("A", "Store A"), Store("B", "Store B")),
        records = listOf(rec("1", "A", 95, 3), rec("2", "B", 89, 12), rec("3", "B", 99, 40)),
        settings = Settings(staleDays = 60),
        today = today,
    )

    @Test fun headlineIsLowestCurrentPriceAcrossStores() {
        assertEquals("B", snap.headline("milk")?.storeId)
        assertEquals(89L, snap.headline("milk")?.cents)
        assertNull(snap.headline("soap"))
    }

    @Test fun currentAtStoreOnlyListsPricedProducts() {
        assertEquals(setOf("milk"), snap.currentAtStore("A").keys)
        assertTrue(snap.currentAtStore("B").getValue("milk").cents == 89L)
    }

    @Test fun staleEntriesAreOldestFirstAndAllTagsSorted() {
        val tagged = Snapshot(
            products = listOf(Product("milk", "Milk", tags = listOf("fresh", "daily")), Product("oil", "Oil", tags = listOf("daily", "bulk"))),
            stores = listOf(Store("A", "Store A")),
            records = listOf(
                rec("1", "A", 95, 90),
                PriceRecord("2", "oil", "A", 795, "EUR", today.minusDays(200)),
                PriceRecord("3", "oil", "A", 700, "EUR", today.minusDays(5), isOffer = true, offerEnd = today.minusDays(1)), // expired offer: skipped
            ),
            settings = Settings(staleDays = 60),
            today = today,
        )
        assertEquals(listOf("oil", "milk"), tagged.staleEntries.map { it.productId })
        assertEquals(listOf("bulk", "daily", "fresh"), tagged.allTags)
        assertEquals(795L, tagged.currentByProduct.getValue("oil").single().cents)
    }

    @Test fun categoriesGroupAlphabeticallyWithUncategorisedLast() {
        val items = listOf("a" to "Pantry", "b" to null, "c" to "dairy", "d" to "Pantry", "e" to " ")
        val groups = groupedByCategory(items) { it.second }
        assertEquals(listOf("dairy", "Pantry", null), groups.map { it.first })
        assertEquals(listOf("a", "d"), groups[1].second.map { it.first })
        assertEquals(listOf("b", "e"), groups[2].second.map { it.first })
        assertEquals(listOf(null to listOf("x")), groupedByCategory(listOf("x")) { null })
    }

    @Test fun lastUpdateIsNewestRecordAtStore() {
        assertEquals(today.minusDays(12), snap.lastUpdate("B"))
        assertNull(snap.lastUpdate("none"))
    }
}
