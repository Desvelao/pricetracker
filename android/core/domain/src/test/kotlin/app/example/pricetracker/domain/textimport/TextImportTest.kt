package app.example.pricetracker.domain.textimport

import app.example.pricetracker.domain.Product
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextImportTest {
    private fun names(text: String) = TextImportParser.parse(text).map { it.name to it.quantity }

    @Test fun stripsCheckboxMarksAndDetectsChecked() {
        val lines = TextImportParser.parse("☐ Milk\n☑ Eggs\n[ ] Bread\n[x] Rice\n- [ ] Salt\n- [X] Sugar\n• Tea\n* Jam\n- Oil")
        assertEquals(listOf("Milk", "Eggs", "Bread", "Rice", "Salt", "Sugar", "Tea", "Jam", "Oil"), lines.map { it.name })
        assertEquals(listOf(false, true, false, true, false, true, false, false, false), lines.map { it.checked })
    }

    @Test fun readsQuantities() {
        assertEquals(
            listOf("Yogurt" to 2, "Milk" to 3, "Apples" to 4, "Bread" to 1, "7 up" to 1),
            names("2x Yogurt\n3 x Milk\nApples x4\nBread (1)\n7 up"),
        )
    }

    @Test fun ignoresInformationAfterAnEmDash() {
        assertEquals(
            listOf("Milk" to 2, "Apples" to 1, "Semi-skimmed—milk" to 1),
            names("— Weekly\n- [ ] 2 x Milk — 2,10 € · Lidl\n- [ ] Apples — 1,5 kg — ≈ 3,00 €\n\n— Best split: 6,00 €\nSemi-skimmed—milk"),
        )
    }

    @Test fun dropsBlankAndMarkOnlyLinesAndCapsInput() {
        assertTrue(names("\n  \n☐\n- \n!!!").isEmpty())
        assertEquals(TextImportParser.MAX_LINES, TextImportParser.parse((1..2000).joinToString("\n") { "item $it" }).size)
        assertEquals(TextImportParser.MAX_NAME, TextImportParser.parse("a".repeat(500)).single().name.length)
    }

    private val milk = Product("p1", "Milk 1L")
    private val oil = Product("p2", "Olive oil extra virgin 1L")

    @Test fun exactNameMatchesAndSimilarOnlySuggests() {
        val draft = ImportDraft.build(TextImportParser.parse("milk 1l\nOlive oil 1L\nBread"), listOf(milk, oil))
        assertEquals(ImportDecision.Match("p1"), draft.lines[0].decision)
        assertEquals(ImportDecision.New, draft.lines[1].decision)
        assertEquals("p2", draft.lines[1].suggestions.first().productId)
        assertEquals(ImportDecision.New, draft.lines[2].decision)
    }

    @Test fun duplicateLinesCollapseAndQuantitiesAdd() {
        val draft = ImportDraft.build(TextImportParser.parse("2x Bread\nbread\nBREAD x3"), emptyList())
        assertEquals(1, draft.lines.size)
        assertEquals(6, draft.lines[0].quantity)
    }

    @Test fun checkedLinesAreSkippedUntilIncluded() {
        val draft = ImportDraft.build(TextImportParser.parse("☑ Eggs\n☐ Bread"), emptyList())
        assertEquals(1, draft.newCount)
        assertEquals(1, draft.skippedCount)
        assertEquals(listOf("Bread"), draft.toPlan().newProducts.map { it.name })
        val all = draft.withIncludeChecked(true)
        assertEquals(2, all.newCount)
    }

    @Test fun planMergesRenamedDuplicatesAndNeedsSomethingToSave() {
        var draft = ImportDraft.build(TextImportParser.parse("Bread\nRolls"), emptyList()).withName(1, "bread")
        assertEquals(listOf(ImportPlan.PlanNew("Bread", 2)), draft.toPlan().newProducts)
        draft = draft.withDecision(0, ImportDecision.Skip).withDecision(1, ImportDecision.Skip)
        assertFalse(draft.canSave)
    }

    @Test fun aHugeSingleLineIsCutBeforeAnyRegexRuns() {
        val started = System.nanoTime()
        val lines = TextImportParser.parse("milk " + " ".repeat(1_000_000) + "x")
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
        assertEquals(1, lines.size)
    }
}
