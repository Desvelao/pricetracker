package app.example.pricetracker.domain.receipt

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParserConfigTest {
    private fun fixture(name: String): List<String> =
        checkNotNull(javaClass.getResourceAsStream("/receipts/$name")) { "missing fixture $name" }
            .bufferedReader(Charsets.UTF_8).readLines()

    private val today = LocalDate.of(2026, 11, 20)

    // ---- friendly rules -----------------------------------------------------------------------------------

    @Test fun startAndEndMarkersLimitTheItems() {
        val lines = listOf("SHOP", "BANNER OFFER 1,00", "DESCRIPCION IMPORTE", "MILK 1L 0,89", "BREAD 0,65", "TOTAL (EUR) 1,54", "CARD ENDING 4,00")
        val plain = ReceiptParser.parse(lines, today)
        assertTrue(plain.items.any { it.rawText.startsWith("BANNER") })
        val r = ReceiptParser.parse(lines, today, ParserConfig(startMarker = "descripcion", endMarker = "total (eur)"))
        assertEquals(listOf("MILK 1L", "BREAD"), r.items.map { it.rawText })
        assertEquals(154L, r.totalCents)
    }

    @Test fun extraIgnoreWordsAndDiscountWords() {
        val lines = listOf("SHOP", "MILK 0,89", "PARKING LOT 2,00", "REBATE LOYALTY 0,10", "TOTAL 0,79")
        val generic = ReceiptParser.parse(lines, today)
        assertTrue(generic.items.any { it.rawText.startsWith("PARKING") })
        val r = ReceiptParser.parse(lines, today, ParserConfig(ignoreWords = listOf("Parking"), discountWords = listOf("rebate")))
        assertEquals(listOf("MILK"), r.items.map { it.rawText })
        assertEquals(10L, r.items.single().discountCents)
        assertEquals(79L, r.items.single().netCents)
    }

    @Test fun extraTotalWordsFindAnUnusualTotalLine() {
        val lines = listOf("SHOP", "MILK 0,89", "BREAD 0,65", "VAMOS A COBRAR 1,54")
        assertNull(ReceiptParser.parse(lines, today).totalCents)
        assertEquals(154L, ReceiptParser.parse(lines, today, ParserConfig(totalWords = listOf("vamos a cobrar"))).totalCents)
    }

    @Test fun dropBuiltInWordsWhenAsked() {
        val lines = listOf("SHOP", "MILK 0,89", "TARJETA VISA 0,89", "TOTAL 0,89")
        assertEquals(1, ReceiptParser.parse(lines, today).items.size)
        // Without the built-in ignore words the card line is read as an item.
        assertEquals(2, ReceiptParser.parse(lines, today, ParserConfig(keepBuiltIn = false, totalWords = listOf("total"))).items.size)
    }

    @Test fun quantityStyleRestrictsWhereAQuantityIsLooked() {
        val before = listOf("SHOP", "2 x MILK 1,78", "TOTAL 1,78")
        assertEquals(2.0, ReceiptParser.parse(before, today, ParserConfig(quantity = QuantityStyle.BEFORE)).items.single().quantity, 0.0)
        assertEquals(1.0, ReceiptParser.parse(before, today, ParserConfig(quantity = QuantityStyle.AFTER)).items.single().quantity, 0.0)
        assertEquals(1.0, ReceiptParser.parse(before, today, ParserConfig(quantity = QuantityStyle.NONE)).items.single().quantity, 0.0)

        val column = fixture("qty_column.txt")
        val r = ReceiptParser.parse(column, today, ParserConfig(quantity = QuantityStyle.COLUMN))
        assertEquals(listOf(2.0, 1.0, 4.0), r.items.map { it.quantity })
        val none = ReceiptParser.parse(column, today, ParserConfig(quantity = QuantityStyle.NONE))
        assertTrue(none.items.all { it.quantity == 1.0 })
    }

    @Test fun priceStyleLineTotalIgnoresEarlierPrices() {
        val lines = listOf("SHOP", "WATER 0,50 1,50", "TOTAL 1,50")
        assertEquals(3.0, ReceiptParser.parse(lines, today).items.single().quantity, 0.0)
        val r = ReceiptParser.parse(lines, today, ParserConfig(price = PriceStyle.LINE_TOTAL)).items.single()
        assertEquals(1.0, r.quantity, 0.0)
        assertEquals(150L, r.lineCents)
    }

    @Test fun unitThenTotalDerivesTheQuantity() {
        val lines = listOf("SHOP", "NUTS 3,10 9,35", "TOTAL 9,35")
        val r = ReceiptParser.parse(lines, today, ParserConfig(price = PriceStyle.UNIT_THEN_TOTAL)).items.single()
        assertEquals(3.0, r.quantity, 0.0)
        assertEquals(310L, r.unitCents)
    }

    @Test fun decimalMarkMakesTheOtherSeparatorAThousandsMark() {
        val lines = listOf("SHOP", "TV 1,299.00", "TOTAL 1,299.00")
        val r = ReceiptParser.parse(lines, today, ParserConfig(decimal = DecimalMark.DOT))
        assertEquals(129_900L, r.items.single().lineCents)
        assertEquals(129_900L, r.totalCents)
        // Comma as decimal mark does not see "1,299.00" as an amount with two decimals after a comma.
        assertEquals(0, ReceiptParser.parse(lines, today, ParserConfig(decimal = DecimalMark.COMMA)).items.size)
    }

    @Test fun dateOrderChoosesMonthFirst() {
        val lines = listOf("SHOP", "03/04/2026 10:20", "MILK 0,89", "TOTAL 0,89")
        assertEquals(LocalDate.of(2026, 4, 3), ReceiptParser.parse(lines, today).date)
        assertEquals(LocalDate.of(2026, 3, 4), ReceiptParser.parse(lines, today, ParserConfig(dateOrder = DateOrder.MONTH_FIRST)).date)
    }

    // ---- advanced rules -----------------------------------------------------------------------------------

    private val columnLayout = ParserConfig(
        mode = ParserMode.ADVANCED,
        itemRegex = """^(?<name>[A-Za-z][A-Za-z ]+?)\s+(?<qty>\d+)\s+(?<unit>\d+,\d{2})\s+(?<total>\d+,\d{2})$""",
        totalRegex = """^amount\s+(?<total>[\d.,]+)\s*eur$""",
        dateRegex = """(?<y>\d{4})-(?<m>\d{2})-(?<d>\d{2})""",
        storeRegex = """shop:\s*(?<name>.+)$""",
        ignoreRegex = """^note""",
    )

    @Test fun itemTotalDateAndStoreRegexes() {
        val lines = listOf(
            "Shop: Corner Market", "Printed 2026-11-14", "NOTE keep this receipt",
            "OAT DRINK  2  1,45  2,90", "WATER  3  0,50  1,50", "this line has no price",
            "AMOUNT 4,40 EUR",
        )
        val r = ReceiptParser.parse(lines, today, columnLayout)
        assertEquals("Corner Market", r.storeName)
        assertEquals(LocalDate.of(2026, 11, 14), r.date)
        assertEquals(440L, r.totalCents)
        assertEquals(listOf("OAT DRINK", "WATER"), r.items.map { it.rawText })
        assertEquals(listOf(2.0, 3.0), r.items.map { it.quantity })
        assertEquals(listOf(145L, 50L), r.items.map { it.unitCents })
        assertEquals(listOf(290L, 150L), r.items.map { it.lineCents })
        assertFalse(r.timedOut)
    }

    @Test fun discountRegexReducesThePreviousItem() {
        val config = columnLayout.copy(discountRegex = """^coupon""")
        val lines = listOf("OAT DRINK  2  1,45  2,90", "COUPON -0,40", "AMOUNT 2,50 EUR")
        val item = ReceiptParser.parse(lines, today, config).items.single()
        assertEquals(40L, item.discountCents)
        assertEquals(250L, item.netCents)
    }

    @Test fun aFractionalQuantityIsAWeightInKilos() {
        val config = ParserConfig(itemRegex = """^(?<name>[a-z ]+)\s+(?<qty>\d+,\d+)\s+(?<total>\d+,\d{2})$""")
        val item = ReceiptParser.parse(listOf("BANANAS 0,742 1,60"), today, config).items.single()
        assertTrue(item.weighed)
        assertEquals("kg", item.unit)
        assertEquals(0.742, item.quantity, 0.0001)
        assertEquals(216L, item.unitCents) // 1,60 / 0,742
    }

    @Test fun anInvalidOrIncompleteRegexFallsBackToTheBuiltInStep() {
        val lines = fixture("qty_column.txt")
        val generic = ReceiptParser.parse(lines, today)
        assertEquals(generic, ReceiptParser.parse(lines, today, ParserConfig(itemRegex = "(unclosed")))
        // Valid, but without the required `total` group: not used either.
        assertEquals(generic, ReceiptParser.parse(lines, today, ParserConfig(itemRegex = """(?<name>\w+)""")))
    }

    @Test fun problemsNameTheBadFieldAndReason() {
        val c = ParserConfig(
            itemRegex = "(unclosed", totalRegex = "x".repeat(ParserConfig.MAX_REGEX_LENGTH + 1),
            dateRegex = """(?<name>\w+)""", storeRegex = """(?<name>\w+)""",
        )
        val problems = c.problems().associate { it.field to it.reason }
        assertEquals(ConfigProblem.Reason.Invalid, problems[RegexField.Item])
        assertEquals(ConfigProblem.Reason.TooLong, problems[RegexField.Total])
        assertFalse(RegexField.Date in problems)
        val missing = ParserConfig(itemRegex = """(?<name>\w+)""").problems().single()
        assertEquals(ConfigProblem.Reason.MissingGroup, missing.reason)
        assertEquals("total", missing.detail)
        assertTrue(columnLayout.problems().isEmpty())
        assertTrue(ParserConfig.GENERIC.problems().isEmpty())
    }

    @Test fun nestedQuantifiersAreRefusedUpFront() {
        listOf("""(a+)+$""", """^(?<name>(.*a){16})(?<total>\d+)$""", """((x*)y)*""", """(?:\d+\s)*""").forEach {
            assertTrue(it, SafeRegex.hasNestedQuantifier(it))
            assertNull(it, SafeRegex.compile(it))
        }
        listOf("""(?<name>.+?)\s+(?<total>\d+[.,]\d{2})$""", """\(a+\)+""", """[(a+)+]x""", """(?<d>\d{1,2})[./](?<m>\d{1,2})""").forEach {
            assertFalse(it, SafeRegex.hasNestedQuantifier(it))
        }
        val problem = ParserConfig(itemRegex = """^(?<name>(.*a){16})(?<total>\d+)$""").problems().single()
        assertEquals(ConfigProblem.Reason.Invalid, problem.reason)
    }

    @Test fun aCatastrophicRegexIsCutOffInsteadOfHangingTheScan() {
        val config = ParserConfig(itemRegex = "^(?<name>" + "(?:.*a)".repeat(10) + ")(?<total>\\d+)$")
        val lines = listOf("a".repeat(60) + "!", "MILK 0,89")
        val started = System.nanoTime()
        val r = ReceiptParser.parse(lines, today, config)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $ms ms", ms < 2_000)
        assertTrue("timedOut=${r.timedOut} after $ms ms", r.timedOut)
        assertTrue("items=${r.items}", r.items.isEmpty())
    }

    @Test fun sanitizedCapsTextsAndWordLists() {
        val c = ParserConfig(
            storeMatch = "  Shop  ", ignoreWords = List(200) { "w$it" } + listOf("  ", "w1"), startMarker = "x".repeat(500),
        ).sanitized()
        assertEquals("Shop", c.storeMatch)
        assertEquals(ParserConfig.MAX_WORDS, c.ignoreWords.size)
        assertEquals(ParserConfig.MAX_TEXT, c.startMarker.length)
    }

    // ---- money text and matching --------------------------------------------------------------------------

    @Test fun moneyTextIsReadWithTheRightDecimalMark() {
        assertEquals(1250L, parseCentsText("12,50", DecimalMark.AUTO))
        assertEquals(123_456L, parseCentsText("1.234,56", DecimalMark.AUTO))
        assertEquals(123_456L, parseCentsText("1,234.56", DecimalMark.AUTO))
        assertEquals(500L, parseCentsText("5", DecimalMark.AUTO))
        assertEquals(100_000L, parseCentsText("1.000", DecimalMark.AUTO)) // three digits after the mark: thousands
        assertEquals(1250L, parseCentsText("€ 12,5", DecimalMark.AUTO))
        assertEquals(1299L, parseCentsText("12.99", DecimalMark.DOT))
        assertNull(parseCentsText("abc", DecimalMark.AUTO))
        assertNull(parseCentsText("9".repeat(25), DecimalMark.AUTO))
        assertNull(parseCentsText("9".repeat(18) + ",50", DecimalMark.AUTO)) // would overflow when times 100
        val garbage = ReceiptParser.parse(listOf("MILK 123.456.789.012.345.678,90", "BREAD 1,20"), today, ParserConfig.GENERIC)
        assertTrue(garbage.items.any { it.netCents == 120L })
    }

    @Test fun matcherRanksTheParserThatReadsTheReceiptBest() {
        val lines = listOf("Shop: Corner Market", "OAT DRINK  2  1,45  2,90", "WATER  3  0,50  1,50", "AMOUNT 4,40 EUR")
        val custom = ParserTemplate("p1", "Corner layout", columnLayout.copy(storeMatch = "corner market"))
        val unrelated = ParserTemplate("p2", "Other", ParserConfig(startMarker = "never appears"))
        val ranked = ParserMatcher.evaluateAll(lines, today, listOf(unrelated, custom))
        assertEquals(3, ranked.size)
        assertEquals("p1", ranked.first().parser?.id)
        assertTrue(ranked.first().addsUp)
        assertTrue(ranked.first().textMatches)
        assertEquals(0, ranked.last().score)
        assertTrue(ranked.last().receipt.items.isEmpty())
    }

    @Test fun addsUpAllowsOneCentAndReportsTheShortfall() {
        val lines = listOf("SHOP", "MILK 0,89", "TOTAL 1,54")
        val e = ParserMatcher.evaluate(lines, today, null)
        assertFalse(e.addsUp)
        assertEquals(65L, e.shortCents)
        assertNull(ParserMatcher.evaluate(listOf("SHOP", "MILK 0,89"), today, null).shortCents)
    }
}
