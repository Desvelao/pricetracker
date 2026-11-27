package app.example.pricetracker.domain.receipt

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptParserTest {
    private fun fixture(name: String): List<String> =
        checkNotNull(javaClass.getResourceAsStream("/receipts/$name")) { "missing fixture $name" }
            .bufferedReader(Charsets.UTF_8).readLines()

    private fun parse(name: String) = ReceiptParser.parse(fixture(name))

    /** Every fixture must add up: the sum of net lines equals the printed total. */
    private fun assertAddsUp(r: ParsedReceipt) = assertEquals(r.totalCents, r.items.sumOf { it.netCents })

    @Test fun spanishSupermarket() {
        val r = parse("es_supermercado.txt")
        assertEquals("MERCADONA", r.storeName)
        assertEquals(LocalDate.of(2026, 11, 14), r.date)
        assertEquals(1459L, r.totalCents)
        assertEquals(
            listOf("LECHE ENTERA 1L", "YOGUR NATURAL", "PAN BARRA", "PLATANO CANARIAS", "ACEITE OLIVA VIRGEN 1L", "GALLETAS MARIA"),
            r.items.map { it.rawText },
        )
        val (milk, yogurt, bread, banana, oil, biscuits) = r.items
        assertEquals(1.0, milk.quantity, 0.0); assertEquals(89L, milk.lineCents); assertEquals(89L, milk.unitCents)
        assertEquals(2.0, yogurt.quantity, 0.0); assertEquals(45L, yogurt.unitCents); assertEquals(90L, yogurt.lineCents)
        assertEquals(65L, bread.lineCents)
        assertTrue(banana.weighed); assertEquals(0.742, banana.quantity, 0.0001); assertEquals(215L, banana.unitCents); assertEquals(160L, banana.lineCents)
        assertEquals(795L, oil.lineCents); assertEquals(100L, oil.discountCents); assertEquals(695L, oil.netCents)
        assertEquals(3.0, biscuits.quantity, 0.0); assertEquals(120L, biscuits.unitCents); assertEquals(360L, biscuits.lineCents)
        assertAddsUp(r)
    }

    @Test fun quantityColumnWithSinglePrice() {
        val r = parse("qty_column.txt")
        assertEquals(listOf("LECHE ENTERA 1L", "PAN BARRA", "YOGUR NATURAL"), r.items.map { it.rawText })
        assertEquals(listOf(2.0, 1.0, 4.0), r.items.map { it.quantity })
        assertEquals(listOf(178L, 65L, 180L), r.items.map { it.lineCents })
        assertEquals(listOf(89L, 65L, 45L), r.items.map { it.unitCents })
        assertAddsUp(r)
    }

    @Test fun englishGrocerWithPoundsAndDecimalPoint() {
        val r = parse("en_grocer.txt")
        assertEquals("GREEN GROCER", r.storeName)
        assertEquals(LocalDate.of(2026, 11, 13), r.date)
        assertEquals(1056L, r.totalCents)
        assertEquals(listOf("Milk 2L", "Bread Wholemeal", "Eggs", "Apples Gala", "Chocolate Bar"), r.items.map { it.rawText })
        val eggs = r.items[2]
        assertEquals(2.0, eggs.quantity, 0.0); assertEquals(130L, eggs.unitCents); assertEquals(260L, eggs.lineCents)
        val apples = r.items[3]
        assertTrue(apples.weighed); assertEquals(1.234, apples.quantity, 0.0001); assertEquals(240L, apples.unitCents); assertEquals(296L, apples.lineCents)
        val chocolate = r.items[4]
        assertEquals(3.0, chocolate.quantity, 0.0); assertEquals(285L, chocolate.lineCents); assertEquals(50L, chocolate.discountCents)
        assertAddsUp(r)
    }

    @Test fun germanReceiptWithSummeAndPercentInName() {
        val r = parse("de_markt.txt")
        assertEquals("EDEKA Markt", r.storeName)
        assertEquals(LocalDate.of(2026, 11, 12), r.date)
        assertEquals(416L, r.totalCents)
        assertEquals(listOf("BANANEN", "VOLLMILCH 3,5%", "BROT"), r.items.map { it.rawText })
        assertEquals(2.0, r.items[2].quantity, 0.0)
        assertEquals(89L, r.items[2].unitCents)
        assertAddsUp(r)
    }

    @Test fun pdfStyleTableWithQuantityColumn() {
        val r = parse("pdf_freshmarket.txt")
        assertEquals("FRESH MARKET", r.storeName)
        assertEquals(LocalDate.of(2026, 11, 14), r.date)
        assertEquals(915L, r.totalCents)
        assertEquals(listOf("Oat Drink 1L", "Pasta Penne 500g", "Tomatoes Cherry 250g", "Delivery fee"), r.items.map { it.rawText })
        assertEquals(2.0, r.items[0].quantity, 0.0); assertEquals(145L, r.items[0].unitCents); assertEquals(290L, r.items[0].lineCents)
        assertEquals(1.0, r.items[1].quantity, 0.0); assertEquals(105L, r.items[1].lineCents)
        assertAddsUp(r)
    }

    @Test fun noisyOcrWithSplitPricesAndLeaders() {
        val r = parse("noisy_dia.txt")
        assertEquals("SUPER DIA", r.storeName)
        assertEquals(LocalDate.of(2026, 11, 3), r.date)
        assertEquals(432L, r.totalCents)
        assertEquals(listOf("LECHE SEMI 1L", "PAN MOLDE", "REFRESCO COLA", "QUESO FRESCO"), r.items.map { it.rawText })
        assertEquals(79L, r.items[0].lineCents)
        assertEquals(135L, r.items[1].lineCents)
        assertEquals(2.0, r.items[2].quantity, 0.0); assertEquals(59L, r.items[2].unitCents); assertEquals(118L, r.items[2].lineCents)
        assertEquals(45L, r.items[3].discountCents)
        assertAddsUp(r)
    }

    // ---- individual rules ----------------------------------------------------------------------------------

    @Test fun datesAreNotMistakenForPrices() {
        val r = ReceiptParser.parse(listOf("SHOP", "14.11.26 12.35", "MILK 1,20", "TOTAL 1,20"))
        assertEquals(listOf("MILK"), r.items.map { it.rawText })
        assertEquals(LocalDate.of(2026, 11, 14), r.date)
    }

    @Test fun thousandsSeparatorsAndTwoDecimalsOnly() {
        val r = ReceiptParser.parse(listOf("TV SET 1.234,56", "CABLE 2,5 m 3,00", "TOTAL 1.237,56"))
        assertEquals(123456L, r.items[0].lineCents)
        assertEquals(300L, r.items[1].lineCents) // "2,5" has one decimal: not a price
        assertEquals(123756L, r.totalCents)
    }

    @Test fun waterSizeIsNotAWeight() {
        val r = ReceiptParser.parse(listOf("AGUA 1,5L 0,60", "TOTAL 0,60"))
        val water = r.items.single()
        assertFalse(water.weighed)
        assertEquals("AGUA 1,5L", water.rawText)
        assertEquals(60L, water.lineCents)
    }

    @Test fun twoPricesWithAMultipleInferTheQuantity() {
        val r = ReceiptParser.parse(listOf("WATER 0,50 1,50", "TOTAL 1,50"))
        assertEquals(3.0, r.items.single().quantity, 0.0)
        assertEquals(50L, r.items.single().unitCents)
    }

    @Test fun detailOnlyWeightLineUpdatesThePreviousItem() {
        val r = ReceiptParser.parse(listOf("MANZANAS 2,59", "0,950 kg x 2,72 €/kg", "TOTAL 2,59"))
        val apples = r.items.single()
        assertTrue(apples.weighed)
        assertEquals(0.95, apples.quantity, 0.0001)
        assertEquals(272L, apples.unitCents)
        assertEquals(259L, apples.lineCents)
    }

    @Test fun totalDiscountAndSubtotalLinesAreNotTheTotal() {
        val r = ReceiptParser.parse(listOf("MILK 1,00", "BREAD 2,00", "SUBTOTAL 3,00", "TOTAL DESCUENTOS 0,50", "TOTAL 3,00"))
        assertEquals(300L, r.totalCents)
        assertEquals(2, r.items.size)
    }

    @Test fun nothingAfterTheTotalIsAnItem() {
        val r = ReceiptParser.parse(listOf("MILK 1,00", "TOTAL 1,00", "CAMBIO 4,00", "PUNTOS 12,00"))
        assertEquals(1, r.items.size)
    }

    @Test fun missingPiecesStayNull() {
        val r = ReceiptParser.parse(listOf("hello", "world"))
        assertNull(r.date)
        assertNull(r.totalCents)
        assertTrue(r.items.isEmpty())
        assertTrue(ReceiptParser.parse(emptyList()).items.isEmpty())
    }

    @Test fun futureDatesAreIgnoredWhenTodayIsKnown() {
        val lines = listOf("SHOP", "01/01/2099", "10/11/2026", "MILK 1,00")
        assertEquals(LocalDate.of(2026, 11, 10), ReceiptParser.parse(lines, today = LocalDate.of(2026, 11, 14)).date)
    }

    @Test fun monthNamesAndUsStyleDates() {
        assertEquals(LocalDate.of(2026, 3, 5), ReceiptParser.findDate(listOf("5 mar 2026"), null))
        assertEquals(LocalDate.of(2026, 11, 14), ReceiptParser.findDate(listOf("Nov 14, 2026"), null))
        assertEquals(LocalDate.of(2026, 11, 14), ReceiptParser.findDate(listOf("11/14/2026"), null)) // month > 12 swaps
        assertNull(ReceiptParser.findDate(listOf("31/02/2026"), null))
    }
}

private operator fun <T> List<T>.component6(): T = this[5]
