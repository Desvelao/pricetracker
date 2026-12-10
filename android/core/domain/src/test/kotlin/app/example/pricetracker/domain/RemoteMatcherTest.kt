package app.example.pricetracker.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteMatcherTest {
    private val today = LocalDate.of(2026, 11, 14)
    private val milk = Product("milk", "Milk", barcodes = listOf("841"))
    private val rice = Product("rice", "Rice")
    private val remoteMilk = RemoteProduct("fc_1_m", "Leche", listOf(" 841 "), "alice")
    private val remoteRice = RemoteProduct("fc_1_r", "Arroz", emptyList(), "alice")
    private val state = RemoteState(
        products = listOf(remoteMilk, remoteRice),
        stores = listOf(RemoteStore("fc_1_s", "Mercadona", "alice")),
        prices = listOf(
            RemotePrice("fc_1_p1", "fc_1_m", "fc_1_s", 99, "EUR", today, author = "alice"),
            RemotePrice("fc_1_p2", "fc_1_r", "fc_1_s", 150, "EUR", today, author = "alice"),
        ),
    )

    @Test fun aSharedBarcodeMatchesAndCountsByDefault() {
        val m = RemoteMatcher.match(listOf(milk, rice), emptyList(), state.products)
        assertEquals(listOf("fc_1_m"), m.getValue("milk").map { it.remoteProductId })
        assertTrue(m.getValue("milk").single().included)
        assertFalse("rice" in m)
        val records = RemoteMatcher.records(m, state)
        assertEquals(1, records.size)
        val r = records.single()
        assertEquals("milk", r.productId)
        assertEquals("r:fc_1_s", r.storeId)
        assertTrue(RemoteMatcher.isRemoteRecord(r.id))
        assertEquals("alice", r.recordedBy)
    }

    @Test fun anExplicitLinkWinsAndCanExclude() {
        val links = listOf(
            ProductLink("l1", "rice", "alice", "fc_1_r", included = true),
            ProductLink("l2", "milk", "alice", "fc_1_m", included = false),
        )
        val m = RemoteMatcher.match(listOf(milk, rice), links, state.products)
        assertEquals(listOf("l2"), m.getValue("milk").map { it.link?.id }) // the barcode match is replaced, not doubled
        assertFalse(m.getValue("milk").single().included)
        assertTrue(m.getValue("rice").single().included)
        assertEquals(listOf("rice" to 150L), RemoteMatcher.records(m, state).map { it.productId to it.cents })
    }

    @Test fun aLinkToAProductThatIsGoneIsUnavailableAndCountsNothing() {
        val links = listOf(ProductLink("l1", "rice", "bob", "fc_9_gone", included = true))
        val m = RemoteMatcher.match(listOf(rice), links, state.products).getValue("rice").single()
        assertFalse(m.available)
        assertEquals("bob", m.author)
        assertEquals(null, m.name)
        assertTrue(RemoteMatcher.records(mapOf("rice" to listOf(m)), state).isEmpty())
    }

    @Test fun remoteStoresTakePartInListTotals() {
        val m = RemoteMatcher.match(listOf(milk), emptyList(), state.products)
        val records = RemoteMatcher.records(m, state) + PriceRecord("own", "milk", "shop", 120, "EUR", today)
        val current = mapOf("milk" to PriceResolver.currentByStore(records, today))
        val result = ListCalculator.calculate(listOf(ListItem("milk", 2)), current)
        assertEquals(198L, result.bestSplitCents)
        assertEquals("r:fc_1_s", result.lines.single().storeId)
    }

    @Test fun everyFeedProductHasItsCurrentPricesForBrowsingMatchedOrNot() {
        val withOffer = state.copy(prices = state.prices + listOf(
            RemotePrice("fc_1_p3", "fc_1_r", "fc_1_s", 90, "EUR", today.minusDays(5), isOffer = true, offerEnd = today.minusDays(1), author = "alice"),
            RemotePrice("fc_1_p4", "fc_1_r", "fc_1_t", 140, "EUR", today, author = "alice"),
        ))
        val current = RemoteMatcher.currentByRemoteProduct(withOffer, today)
        val ricePrices = current.getValue("fc_1_r")
        assertEquals("r:fc_1_t", ricePrices.first().storeId) // 140 beats 150; the expired 0.90 offer is skipped
        assertEquals(listOf(140L, 150L), ricePrices.map { it.cents })
        assertEquals(99L, current.getValue("fc_1_m").single().cents)
        val byRemote = RemoteMatcher.localByRemote(RemoteMatcher.match(listOf(milk, rice), emptyList(), state.products))
        assertEquals(mapOf("fc_1_m" to listOf("milk")), byRemote)
    }
}
