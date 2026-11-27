package app.example.pricetracker.domain.receipt

import app.example.pricetracker.domain.MonthTotal
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.SpendingCalculator
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiptDraftTest {
    private val today = LocalDate.of(2026, 11, 20)
    private val stores = listOf(Store("mercadona", "Mercadona"), Store("dia", "Super Dia"))
    private val products = listOf(
        Product("milk", "Leche entera"),
        Product("oil", "Aceite oliva virgen"),
        Product("banana", "Platano", packSize = 1.0, packUnit = "kg"),
        Product("cheese", "Queso fresco", packSize = 250.0, packUnit = "g"),
    )

    private fun parsed(name: String) = ReceiptParser.parse(
        checkNotNull(javaClass.getResourceAsStream("/receipts/$name")).bufferedReader().readLines(), today,
    )

    private fun draft(aliases: Map<String, String> = emptyMap()) =
        ReceiptDraft.create(parsed("es_supermercado.txt"), stores, products, { aliases }, today)

    @Test fun storeDateAndTotalComeFromTheReceipt() {
        val d = draft()
        assertEquals("mercadona", d.storeId)
        assertEquals(LocalDate.of(2026, 11, 14), d.date)
        assertEquals(1459L, d.totalCents)
        assertEquals(6, d.lines.size)
    }

    @Test fun aliasesMatchAutomaticallyAndTheRestWaitsWithSuggestions() {
        val aliases = mapOf(
            AliasMatcher.normalise("LECHE ENTERA 1L") to "milk",
            AliasMatcher.normalise("ACEITE OLIVA VIRGEN 1L") to "oil",
            AliasMatcher.normalise("OLD LINE") to "gone-product", // product deleted since: ignored
        )
        val d = draft(aliases)
        assertEquals(2, d.autoMatchedCount)
        assertEquals(4, d.unresolvedCount)
        assertFalse(d.canSave)
        assertEquals(LineDecision.Matched("milk"), d.lines[0].decision)
        assertTrue(d.lines[0].autoMatched)
    }

    @Test fun savingNeedsEveryLineDecidedAndAStore() {
        var d = draft()
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.NewProduct("Item $it")) }
        assertTrue(d.canSave)
        assertFalse(d.withStore(null, emptyMap(), products).canSave)
        assertFalse(draft().withDecision(0, LineDecision.Skip).canSave)
        // all skipped: nothing to save
        var skipped = draft()
        skipped.lines.indices.forEach { skipped = skipped.withDecision(it, LineDecision.Skip) }
        assertFalse(skipped.canSave)
    }

    @Test fun sumCheckIgnoresSkippedLinesAndReportsTheDifference() {
        var d = draft()
        assertEquals(1459L, d.check.linesCents)
        assertTrue(d.check.addsUp)
        d = d.withDecision(2, LineDecision.Skip) // bread, 0,65
        assertEquals(1394L, d.check.linesCents)
        assertEquals(65L, d.check.differenceCents)
        assertFalse(d.check.addsUp)
        assertNull(d.withTotal(null).check.differenceCents)
    }

    @Test fun userDecisionsSurviveAStoreChangeButAutoMatchesAreRedone() {
        val aliasesA = mapOf(AliasMatcher.normalise("LECHE ENTERA 1L") to "milk")
        var d = draft(aliasesA)
        d = d.withDecision(2, LineDecision.NewProduct("Pan")) // by hand
        val other = d.withStore("dia", mapOf(AliasMatcher.normalise("LECHE ENTERA 1L") to "oil"), products)
        assertEquals(LineDecision.Matched("oil"), other.lines[0].decision) // auto match re-evaluated
        assertEquals(LineDecision.NewProduct("Pan"), other.lines[2].decision) // hand decision kept
        val none = d.withStore("dia", emptyMap(), products)
        assertEquals(LineDecision.Unresolved, none.lines[0].decision)
    }

    @Test fun aliasTextsFromOtherStoresBecomeSuggestionsButNeverAutoMatch() {
        val known = mapOf("milk" to listOf(AliasMatcher.normalise("QUESO FRESCO BURGOS")))
        val none = AliasMatcher.suggestions("QUESO FRESCO BURGOS 250G", products)
        assertTrue(none.none { it.productId == "milk" })
        val withKnown = AliasMatcher.suggestions("QUESO FRESCO BURGOS", products, knownTexts = known)
        assertEquals("milk", withKnown.first().productId)
        val d = draft().withStore("dia", emptyMap(), products, known)
        assertTrue(d.lines.none { it.autoMatched })
    }

    @Test fun chosenNamesSurviveEditsAndReachThePlan() {
        var d = draft()
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.NewProduct("Item $it")) }
        d = d.withAliasTexts(0, listOf(" LECHE ", "", "LECHE", "LECHE ENT")).withAliasTexts(1, emptyList())
        d = d.withStore("dia", emptyMap(), products).withLine(0, d.lines[0].parsed.copy(lineCents = 100))
        val plan = d.toSavePlan("EUR") { false }
        assertEquals(listOf("LECHE", "LECHE ENT"), plan.lines[0].aliasTexts)
        assertEquals(emptyList<String>(), plan.lines[1].aliasTexts)
        assertEquals(listOf(plan.lines[2].label), plan.lines[2].aliasTexts)
        // Going back to the printed text is no change at all.
        assertNull(d.withAliasTexts(0, listOf(d.lines[0].parsed.rawText)).lines[0].aliasTexts)
    }

    @Test fun savePlanKeepsGrossPriceForRecordsAndNetForSpend() {
        var d = draft()
        val decisions = listOf(
            LineDecision.Matched("milk"), LineDecision.NewProduct("Yogur"), LineDecision.NewProduct("Pan"),
            LineDecision.Matched("banana"), LineDecision.Matched("oil"), LineDecision.NewProduct("Galletas"),
        )
        decisions.forEachIndexed { i, dec -> d = d.withDecision(i, dec) }
        val plan = d.toSavePlan("EUR") { id -> products.first { it.id == id }.packUnit == "kg" }

        assertEquals("mercadona", plan.storeId)
        assertEquals(1459L, plan.totalCents)
        val oil = plan.lines[4]
        assertEquals(795L, oil.grossCents)
        assertEquals(695L, oil.netCents)
        assertEquals(795L, oil.recordUnitCents) // the promotion never becomes the regular price
        val yogurt = plan.lines[1]
        assertEquals(45L, yogurt.recordUnitCents)
        assertEquals(2.0, yogurt.quantity, 0.0)
        val banana = plan.lines[3]
        assertEquals(215L, banana.recordUnitCents) // per-kg product: price per kg
        assertEquals(160L, banana.netCents)
        assertEquals(ProductRef.New("Galletas", perKg = false), plan.lines[5].product)
    }

    @Test fun aLineMarkedAsOfferRecordsWhatWasPaidPerUnit() {
        var d = draft()
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.NewProduct("Item $it")) }
        val end = d.date.plusDays(7)
        d = d.withOffer(4, true, end).withOffer(1, true)
        val plan = d.toSavePlan("EUR") { false }

        val discounted = plan.lines[4]
        assertEquals(695L, discounted.recordUnitCents)
        assertEquals(795L, discounted.unitCents) // the purchase line keeps gross, so the discount stays visible
        assertTrue(discounted.recordOffer)
        assertEquals(end, discounted.recordOfferEnd)
        val plain = plan.lines[1] // no discount: the unit price, open-ended
        assertEquals(45L, plain.recordUnitCents)
        assertTrue(plain.recordOffer)
        assertNull(plain.recordOfferEnd)
        assertFalse(plan.lines[0].recordOffer)

        // Several units: the discount is spread over them.
        val two = d.withLine(1, d.lines[1].parsed.copy(discountCents = 10)).toSavePlan("EUR") { false }.lines[1]
        assertEquals(40L, two.recordUnitCents)
    }

    @Test fun anOfferNeverEndsBeforeTheReceiptAndSurvivesAStoreChange() {
        var d = draft().withDecision(0, LineDecision.NewProduct("Leche"))
        d = d.withOffer(0, true, d.date.minusDays(3)).withStore("dia", emptyMap(), products)
        assertTrue(d.lines[0].isOffer)
        d.lines.indices.drop(1).forEach { d = d.withDecision(it, LineDecision.Skip) }
        assertEquals(d.date, d.toSavePlan("EUR") { false }.lines.single().recordOfferEnd)
        assertNull(d.withOffer(0, false, d.date).lines[0].offerEnd)
    }

    @Test fun aWeighedPackProductLineCannotBeAnOffer() {
        var d = draft()
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.Skip) }
        d = d.withDecision(3, LineDecision.Matched("cheese")).withOffer(3, true)
        assertFalse(d.lines[3].savesPrice { false })
        assertFalse(d.toSavePlan("EUR") { false }.lines.single().recordOffer)
    }

    @Test fun aWeighedLineForAPackProductCreatesNoPriceRecord() {
        var d = draft()
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.Skip) }
        d = d.withDecision(3, LineDecision.Matched("cheese")) // weighed banana line matched to a 250 g pack product
        val line = d.toSavePlan("EUR") { false }.lines.single()
        assertNull(line.recordUnitCents)
        assertEquals(160L, line.netCents) // still counts as spend
    }

    @Test fun aNewProductFromAWeighedLineIsSoldByWeight() {
        var d = draft()
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.Skip) }
        d = d.withDecision(3, LineDecision.NewProduct("Platano"))
        val line = d.toSavePlan("EUR") { false }.lines.single()
        assertEquals(ProductRef.New("Platano", perKg = true), line.product)
        assertEquals(215L, line.recordUnitCents)
    }

    @Test fun unmatchedStoreAndMissingTotalFallBack() {
        val noStore = ReceiptDraft.create(ReceiptParser.parse(listOf("Milk 1,00", "Bread 2,00")), stores, products, { emptyMap() }, today)
        assertNull(noStore.storeId)
        assertEquals(today, noStore.date)
        assertNull(noStore.totalCents)
        var d = noStore.withStore("dia", emptyMap(), products)
        d.lines.indices.forEach { d = d.withDecision(it, LineDecision.NewProduct("x$it")) }
        assertEquals(300L, d.toSavePlan("EUR") { false }.totalCents) // sum of lines when no total was read
    }
}

class SpendingCalculatorTest {
    private fun p(id: String, store: String, date: String, cents: Long, source: String = "receipt") =
        PurchaseSummary(id, store, LocalDate.parse(date), cents, source)

    private val purchases = listOf(
        p("1", "a", "2026-11-01", 1000),
        p("2", "b", "2026-11-30", 2500),
        p("3", "a", "2026-11-15", 500, "shopping"),
        p("4", "a", "2026-10-31", 700),
        p("5", "b", "2025-12-02", 900),
        p("6", "a", "2025-11-30", 300), // 12 months back from 2026-11 starts at 2025-12, so this is outside
    )

    @Test fun monthlySeriesIsZeroFilledAndAlignedToMonthBoundaries() {
        val series = SpendingCalculator.monthly(purchases, YearMonth.of(2026, 11), months = 12)
        assertEquals(12, series.size)
        assertEquals(YearMonth.of(2025, 12), series.first().month)
        assertEquals(YearMonth.of(2026, 11), series.last().month)
        assertEquals(MonthTotal(YearMonth.of(2026, 11), 4000, 3), series.last())
        assertEquals(MonthTotal(YearMonth.of(2026, 10), 700, 1), series[10])
        assertEquals(MonthTotal(YearMonth.of(2026, 1), 0, 0), series[1])
        assertEquals(900L, series.first().cents)
        assertTrue(series.none { it.month == YearMonth.of(2025, 11) })
    }

    @Test fun byStoreIsBiggestFirst() {
        val stores = SpendingCalculator.byStore(purchases, YearMonth.of(2026, 11))
        assertEquals(listOf("b" to 2500L, "a" to 1500L), stores.map { it.storeId to it.cents })
        assertEquals(2, stores.last().purchases)
        assertTrue(SpendingCalculator.byStore(purchases, YearMonth.of(2020, 1)).isEmpty())
    }

    @Test fun purchasesInAMonthAreNewestFirst() {
        assertEquals(listOf("2", "3", "1"), SpendingCalculator.inMonth(purchases, YearMonth.of(2026, 11)).map { it.id })
    }
}
