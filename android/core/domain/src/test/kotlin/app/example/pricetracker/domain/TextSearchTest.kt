package app.example.pricetracker.domain

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSearchTest {
    private val oatMilk = Product("1", "Oat milk", brand = "Café Verde", barcodes = listOf("8410000123"))

    @Test fun ignoresCaseAndAccents() {
        assertTrue(TextSearch.matches("cafe", "Café molido"))
        assertTrue(TextSearch.matches("CAFÉ", "cafe molido"))
    }

    @Test fun everyWordMustMatchInAnyOrderAcrossFields() {
        assertTrue(TextSearch.matches("milk oat", oatMilk))
        assertTrue(TextSearch.matches("  verde  milk ", oatMilk))
        assertFalse(TextSearch.matches("oat rice", oatMilk))
    }

    @Test fun productMatchesBarcodePartAndBlankMatchesAll() {
        assertTrue(TextSearch.matches("00001", oatMilk))
        assertTrue(TextSearch.matches("   ", oatMilk))
        assertFalse(TextSearch.matches("999", oatMilk))
    }

    @Test fun namesSortWithAccentsBesideTheirLetter() {
        val names = listOf("zumo", "Água", "agua", "Banana", "ñora", "nata", "oliva")
        assertEquals(listOf("agua", "Água", "Banana", "nata", "ñora", "oliva", "zumo"), names.sortedWith(nameOrder(Locale.ENGLISH)))
    }
}
