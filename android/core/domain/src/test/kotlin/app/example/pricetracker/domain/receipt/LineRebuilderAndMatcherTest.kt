package app.example.pricetracker.domain.receipt

import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineRebuilderTest {
    private fun w(text: String, left: Int, top: Int) = OcrWord(text, left, top, left + text.length * 10, top + 24)

    @Test fun twoColumnLinesAreJoinedEvenWhenBlocksAreScrambled() {
        // The name block and the price block come from OCR as separate blocks, in the wrong order.
        val words = listOf(
            w("1,20", 600, 100), w("0,89", 600, 160),
            w("LECHE", 20, 160), w("ENTERA", 100, 160),
            w("PAN", 20, 100), w("BARRA", 70, 100),
        )
        assertEquals(listOf("PAN BARRA 1,20", "LECHE ENTERA 0,89"), LineRebuilder.rebuild(words))
    }

    @Test fun aSkewedPhotoStillGivesOneLinePerRow() {
        // The page is tilted: every 100 px to the right the text drops 6 px.
        val row1 = listOf("YOGUR" to 20, "NATURAL" to 130, "2" to 330, "0,45" to 430, "0,90" to 530)
            .map { (t, x) -> w(t, x, 100 + x * 6 / 100) }
        val row2 = listOf("PAN" to 20, "BARRA" to 100, "0,65" to 530)
            .map { (t, x) -> w(t, x, 150 + x * 6 / 100) }
        assertEquals(listOf("YOGUR NATURAL 2 0,45 0,90", "PAN BARRA 0,65"), LineRebuilder.rebuild(row2 + row1))
    }

    @Test fun blankAndEmptyInput() {
        assertTrue(LineRebuilder.rebuild(emptyList()).isEmpty())
        assertTrue(LineRebuilder.rebuild(listOf(OcrWord("  ", 0, 0, 10, 10), OcrWord("x", 0, 5, 10, 5))).isEmpty())
    }
}

class AliasMatcherTest {
    private val products = listOf(
        Product("milk", "Whole milk", brand = "Hacendado"),
        Product("oil", "Olive oil extra virgin"),
        Product("coffee", "Coffee ground"),
    )

    @Test fun normaliseFoldsCaseAccentsPunctuationAndTaxCodes() {
        assertEquals("leche entera 1l", AliasMatcher.normalise("LECHE  ENTERA 1L"))
        assertEquals("platano canarias", AliasMatcher.normalise("Plátano   Canarias A"))
        assertEquals("cola 2l", AliasMatcher.normalise("COLA-2L."))
        assertEquals("", AliasMatcher.normalise(" - * "))
    }

    @Test fun sizesStayInTheKey() {
        assertTrue(AliasMatcher.normalise("COLA 2L") != AliasMatcher.normalise("COLA 33CL"))
    }

    @Test fun suggestionsRankSimilarProductsAndSkipUnrelatedOnes() {
        val s = AliasMatcher.suggestions("OLIVE OIL VIRGIN 1L", products)
        assertEquals("oil", s.first().productId)
        assertTrue(AliasMatcher.suggestions("DETERGENTE ROPA", products).isEmpty())
    }

    @Test fun abbreviationsAndTyposStillMatch() {
        assertEquals("milk", AliasMatcher.suggestions("WHOL MILK", products).first().productId)
        assertEquals("coffee", AliasMatcher.suggestions("COFEE GROUND", products).first().productId)
    }

    @Test fun storeIsMatchedByNameEitherWay() {
        val stores = listOf(Store("a", "Mercadona"), Store("b", "Super Dia"), Store("c", "Green Grocer"))
        assertEquals("a", AliasMatcher.matchStore("MERCADONA", stores)?.id)
        assertEquals("b", AliasMatcher.matchStore("SUPER DIA", stores)?.id)
        assertEquals("c", AliasMatcher.matchStore("GREEN GROCER LONDON", stores)?.id)
        assertNull(AliasMatcher.matchStore("Unknown Shop", stores))
        assertNull(AliasMatcher.matchStore(null, stores))
    }

    @Test fun storeNamesMatchWholeWordsOnly() {
        val stores = listOf(Store("d", "Dia"), Store("e", "El"))
        assertNull(AliasMatcher.matchStore("MEDIA MARKT", stores))
        assertNull(AliasMatcher.matchStore("EL CORTE INGLES", stores))
        assertEquals("d", AliasMatcher.matchStore("DIA SUPERMERCADOS", stores)?.id)
    }
}
