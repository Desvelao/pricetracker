package app.example.pricetracker.domain

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class DuplicateFinderTest {
    @Test fun sharedBarcodeMakesAPair() {
        val found = DuplicateFinder.byBarcode(listOf("b" to "111", "a" to "111", "c" to "999", "a" to "222", "b" to "222"))
        assertEquals(listOf(DuplicateCandidate("a", "b", listOf("111", "222"))), found)
    }

    @Test fun threeProductsOnOneCodeGiveThreePairs() {
        val found = DuplicateFinder.byBarcode(listOf("a" to "1", "b" to "1", "c" to "1"))
        assertEquals(listOf("a" to "b", "a" to "c", "b" to "c"), found.map { it.productA to it.productB })
    }

    @Test fun uniqueBlankAndRepeatedCodesAreNotDuplicates() {
        assertTrue(DuplicateFinder.byBarcode(listOf("a" to "1", "b" to "2", "a" to "1", "c" to " ", "d" to "")).isEmpty())
    }

    @Test fun upcAAndEan13FormsOfTheSameCodeAreDuplicates() {
        val found = DuplicateFinder.byBarcode(listOf("a" to "036000291452", "b" to "0036000291452", "c" to "5449000000996"))
        assertEquals(listOf(DuplicateCandidate("a", "b", listOf("0036000291452"))), found)
    }
}
