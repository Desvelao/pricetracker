package app.example.pricetracker.domain

import app.example.pricetracker.domain.receipt.ProductRef
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * The numbers of one purchase line while it is edited. [unitCents] is the price before any discount, [lineCents] what
 * was paid. The discount is not stored with a purchase, so it is derived once by [of] and carried through the edits: a
 * discount must never turn into the regular price.
 */
data class LineAmounts(val quantity: Double, val unitCents: Long, val lineCents: Long, val discountCents: Long = 0) {
    private val gross: Long get() = (unitCents * quantity).roundToLong()

    fun withQuantity(quantity: Double) = copy(quantity = quantity).recalculated()
    fun withUnit(unitCents: Long) = copy(unitCents = unitCents).recalculated()

    /**
     * A new paid amount. With a discount, an amount up to the gross price only changes the discount. Otherwise the amount
     * is the price, so the unit price follows.
     */
    fun withLine(cents: Long): LineAmounts = when {
        discountCents > 0 && cents <= gross -> copy(lineCents = cents, discountCents = gross - cents)
        quantity > 0 -> copy(unitCents = (cents / quantity).roundToLong(), lineCents = cents, discountCents = 0)
        else -> copy(lineCents = cents, discountCents = 0)
    }

    private fun recalculated() = copy(lineCents = (gross - discountCents).coerceAtLeast(0))

    companion object {
        fun of(quantity: Double, unitCents: Long, lineCents: Long): LineAmounts {
            val difference = (unitCents * quantity).roundToLong() - lineCents
            // A unit price rounded to whole cents can be half a cent out per unit: that is not a discount.
            val discount = if (difference > maxOf(1.0, ceil(quantity / 2))) difference else 0
            return LineAmounts(quantity, unitCents, lineCents, discount)
        }
    }
}

/** One line of a purchase being edited. A null [id] is a line added now. */
data class EditLine(
    val id: String?,
    /** Null only for a saved line whose product is unknown, until one is chosen. */
    val product: ProductRef?,
    val label: String,
    val quantity: Double,
    val unitCents: Long,
    val lineCents: Long,
)

/**
 * A saved purchase being edited. Immutable; line changes move the total by the same amount, so a difference between the
 * printed total and the sum of the lines survives. A null total means the field is empty or unreadable.
 */
data class PurchaseDraft(
    val storeId: String,
    val date: LocalDate,
    val totalCents: Long?,
    val lines: List<EditLine>,
    val removedIds: Set<String> = emptySet(),
) {
    val linesCents: Long get() = lines.sumOf { it.lineCents }

    /** An empty purchase is not saved: it is deleted instead. */
    val canSave: Boolean get() = totalCents != null && lines.isNotEmpty() && lines.all { it.id != null || it.product != null }

    fun add(line: EditLine) = copy(lines = lines + line, totalCents = shifted(line.lineCents))

    fun replace(index: Int, line: EditLine) = copy(
        lines = lines.mapIndexed { i, old -> if (i == index) line else old },
        totalCents = shifted(line.lineCents - lines[index].lineCents),
    )

    fun remove(index: Int): PurchaseDraft {
        val line = lines[index]
        return copy(
            lines = lines.filterIndexed { i, _ -> i != index },
            removedIds = line.id?.let { removedIds + it } ?: removedIds,
            totalCents = shifted(-line.lineCents),
        )
    }

    /** Removes several lines; from the end, so the remaining indices stay valid. */
    fun remove(indices: Set<Int>) = indices.sortedDescending().fold(this) { draft, index -> draft.remove(index) }

    /**
     * A new quantity for one line: the unit price stays, the line and the total follow, a discount is kept. Null when the
     * quantity is not positive, or too small for the line's discount (which would then be lost, as it is not stored).
     */
    fun withQuantity(index: Int, quantity: Double): PurchaseDraft? {
        val line = lines[index]
        if (quantity == line.quantity) return this
        val amounts = LineAmounts.of(line.quantity, line.unitCents, line.lineCents)
        if (quantity <= 0 || amounts.discountCents > (line.unitCents * quantity).roundToLong()) return null
        // As in the line editor: a fraction makes a product created here one sold by weight.
        val product = (line.product as? ProductRef.New)?.copy(perKg = quantity % 1.0 != 0.0) ?: line.product
        return replace(index, line.copy(product = product, quantity = quantity, lineCents = amounts.withQuantity(quantity).lineCents))
    }

    fun useSum() = copy(totalCents = linesCents)

    private fun shifted(delta: Long) = totalCents?.let { (it + delta).coerceAtLeast(0) }
}
