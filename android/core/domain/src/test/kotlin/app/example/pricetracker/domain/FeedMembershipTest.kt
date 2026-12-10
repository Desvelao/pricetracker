package app.example.pricetracker.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedMembershipTest {
    private val dairy = OwnFeed("f1", "Dairy", published = true)
    private val bakery = OwnFeed("f2", "bakery", published = false)
    private val stores = mapOf("milk" to setOf("s1"), "bread" to setOf("s2"), "salt" to setOf("s1", "s2"), "unpriced" to emptySet())

    @Test fun noFeedsMeansNoMembership() {
        assertTrue(FeedMembership.byProduct(FeedSetup.EMPTY, stores).isEmpty())
    }

    @Test fun productStoreAndAllRules() {
        val setup = FeedSetup(listOf(dairy, bakery.copy(published = true)), listOf(FeedRuleRef("f1", "product", "milk"), FeedRuleRef("f2", "store", "s2")))
        val by = FeedMembership.byProduct(setup, stores)
        assertEquals(listOf(dairy), by.getValue("milk"))
        assertEquals(listOf(bakery.copy(published = true)), by.getValue("bread"))
        assertEquals(listOf(bakery.copy(published = true)), by.getValue("salt")) // priced at s2
        assertFalse("unpriced" in by)
        val all = FeedSetup(listOf(dairy), listOf(FeedRuleRef("f1", "all", null)))
        assertEquals(setOf("milk", "bread", "salt"), FeedMembership.productsOf("f1", all, stores))
    }

    @Test fun aProductCanBeInSeveralFeedsSortedByName() {
        val open = bakery.copy(published = true)
        val setup = FeedSetup(listOf(dairy, open), listOf(FeedRuleRef("f1", "product", "salt"), FeedRuleRef("f2", "product", "salt")))
        assertEquals(listOf(open, dairy), FeedMembership.byProduct(setup, stores).getValue("salt"))
    }

    @Test fun anUnpublishedFeedMarksNothingButKeepsItsOwnList() {
        val setup = FeedSetup(listOf(dairy, bakery), listOf(FeedRuleRef("f1", "product", "milk"), FeedRuleRef("f2", "product", "bread")))
        assertEquals(setOf("milk"), FeedMembership.byProduct(setup, stores).keys) // bakery is off
        assertEquals(setOf("bread"), FeedMembership.productsOf("f2", setup, stores)) // its screen still lists it
    }

    @Test fun aProductRuleShowsBeforeTheProductHasAPrice() {
        val setup = FeedSetup(listOf(dairy), listOf(FeedRuleRef("f1", "product", "unpriced")))
        assertEquals(setOf("unpriced"), FeedMembership.productsOf("f1", setup, stores))
    }

    @Test fun rulesOfOtherFeedsDoNotLeak() {
        val setup = FeedSetup(listOf(dairy, bakery), listOf(FeedRuleRef("f2", "all", null)))
        assertTrue(FeedMembership.productsOf("f1", setup, stores).isEmpty())
    }

    @Test fun indirectMembershipComesFromAllOrStoreRules() {
        val setup = FeedSetup(listOf(dairy), listOf(FeedRuleRef("f1", "store", "s1"), FeedRuleRef("f1", "product", "milk")))
        assertFalse(FeedMembership.isIndirect("f1", "milk", setup))
        assertTrue(FeedMembership.isIndirect("f1", "salt", setup))
    }
}
