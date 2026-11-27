package app.example.pricetracker.domain

import app.example.pricetracker.domain.receipt.ProductRef
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchaseEditTest {

    @Test fun aDiscountSurvivesQuantityAndUnitEdits() {
        val oil = LineAmounts.of(1.0, 795, 695)
        assertEquals(100L, oil.discountCents)
        assertEquals(1490L, oil.withQuantity(2.0).lineCents)
        assertEquals(795L, oil.withQuantity(2.0).unitCents)
        assertEquals(800L, oil.withUnit(900).lineCents)
        assertEquals(0L, oil.withUnit(50).lineCents) // never negative
    }

    @Test fun aNewPaidAmountKeepsTheFullPriceOfADiscountedLine() {
        val oil = LineAmounts.of(1.0, 795, 695).withLine(595)
        assertEquals(795L, oil.unitCents)
        assertEquals(200L, oil.discountCents)
        val above = oil.withLine(850)
        assertEquals(850L, above.unitCents)
        assertEquals(0L, above.discountCents)
    }

    @Test fun withoutADiscountTheUnitPriceFollowsThePaidAmount() {
        val milk = LineAmounts.of(2.0, 90, 180).withLine(170)
        assertEquals(85L, milk.unitCents)
        assertEquals(0L, milk.discountCents)
    }

    @Test fun roundingIsNotADiscount() {
        assertEquals(0L, LineAmounts.of(0.742, 199, 147).discountCents)
        assertEquals(0L, LineAmounts.of(3.0, 67, 200).discountCents)
        assertEquals(0L, LineAmounts.of(3.0, 33, 100).discountCents) // paid above unit x quantity
    }

    private fun line(id: String?, cents: Long) = EditLine(id, ProductRef.Existing("p"), "x", 1.0, cents, cents)
    private val draft = PurchaseDraft("s", LocalDate.of(2026, 11, 1), 500, listOf(line("a", 100), line("b", 300)))

    @Test fun theTotalMovesByTheSameAmountAsTheLines() {
        assertEquals(550L, draft.add(line(null, 50)).totalCents)
        assertEquals(480L, draft.replace(0, line("a", 80)).totalCents)
        val removed = draft.remove(1)
        assertEquals(200L, removed.totalCents)
        assertEquals(setOf("b"), removed.removedIds)
        assertEquals(400L, draft.useSum().totalCents)
        assertTrue(draft.add(line(null, 50)).remove(2).removedIds.isEmpty())
    }

    @Test fun severalLinesAreRemovedTogether() {
        val three = draft.add(line(null, 50))
        val left = three.remove(setOf(0, 2))
        assertEquals(listOf("b"), left.lines.map { it.id })
        assertEquals(setOf("a"), left.removedIds)
        assertEquals(400L, left.totalCents) // 550 less 100 and 50
        assertEquals(three, three.remove(emptySet<Int>()))
    }

    @Test fun aNewQuantityMovesTheLineAndTheTotalAndKeepsTheDiscount() {
        val oil = PurchaseDraft("s", LocalDate.of(2026, 11, 1), 1590, listOf(EditLine("a", ProductRef.Existing("p"), "oil", 2.0, 795, 1490)))
        val three = oil.withQuantity(0, 3.0)!!
        assertEquals(2285L, three.lines[0].lineCents)
        assertEquals(795L, three.lines[0].unitCents)
        assertEquals(2385L, three.totalCents) // the difference to the lines stays
        assertEquals(oil, three.withQuantity(0, 2.0))
    }

    @Test fun aQuantityThatWouldLoseTheDiscountOrIsNotPositiveIsRefused() {
        val three = PurchaseDraft("s", LocalDate.of(2026, 11, 1), 200, listOf(EditLine("a", ProductRef.Existing("p"), "x", 3.0, 100, 150)))
        assertNull(three.withQuantity(0, 1.0))
        assertEquals(50L, three.withQuantity(0, 2.0)!!.lines[0].lineCents)
        assertNull(draft.withQuantity(0, 0.0))
    }

    @Test fun aFractionMakesANewProductOneSoldByWeight() {
        val added = draft.add(EditLine(null, ProductRef.New("Ham", perKg = false), "Ham", 1.0, 100, 100))
        assertEquals(ProductRef.New("Ham", perKg = true), added.withQuantity(2, 0.5)!!.lines[2].product)
    }

    @Test fun savingNeedsALineAndATotal() {
        assertTrue(draft.canSave)
        assertFalse(draft.remove(1).remove(0).canSave)
        assertFalse(draft.copy(totalCents = null).canSave)
    }
}
