package app.example.pricetracker.domain

import java.time.LocalDate
import java.util.Locale

/**
 * Localised words and templates for shared text (filled from string resources by the app). Templates use
 * positional `%1$s` arguments and are formatted with [locale].
 */
data class ShareLabels(
    val locale: Locale,
    /** "%1$s at %2$s": price, store. */
    val priceAt: String,
    val offer: String,
    /** "offer until %1$s": date. */
    val offerUntil: String,
    val stale: String,
    val noPrice: String,
    /** "Lowest: %1$s at %2$s": price, store. */
    val lowest: String,
    /** "Best split: %1$s". */
    val bestSplit: String,
    /** "All at %1$s: %2$s": store, total. */
    val allAt: String,
    /** "Spending: %1$s": month. */
    val spendingTitle: String,
    /** "Total: %1$s". */
    val total: String,
    /** "Purchases: %1$d, average %2$s". */
    val purchases: String,
) {
    fun format(template: String, vararg args: Any): String = String.format(locale, template, *args)
}

/** How a shopping list is written: a checklist (with or without prices) or plain bullets. */
enum class ListShareFormat { CHECKLIST_PRICES, CHECKLIST, BULLETS }

/**
 * Plain text for sharing to other apps. Callers pass resolved names and formatters (money, dates, amounts), so this
 * stays pure. Lists use the syntax the app's own text import reads (`- [ ] 2 x Milk`); everything after ` — ` on a
 * line, and every line starting with `— `, is information the import ignores.
 */
object ShareText {
    /** Upper bound of item lines in one text, so an intent stays far below the Binder limit. */
    const val MAX_LINES = 500
    const val INFO = " — "

    /** One price of one product at one store. [unitPrice] is preformatted ("1,05 €/L"), when known. */
    data class PriceRow(
        val store: String, val cents: Long, val date: LocalDate, val isOffer: Boolean = false, val offerEnd: LocalDate? = null,
        val stale: Boolean = false, val unitPrice: String? = null,
    )

    /** One list item. [amount] is the preformatted estimated amount of a weighed item ("1,5 kg"). */
    data class ListRow(
        val name: String, val quantity: Int, val amount: String? = null, val ticked: Boolean = false,
        val cents: Long? = null, val store: String? = null,
    )

    data class StoreRow(val product: String, val price: PriceRow)

    /** One purchase line; [quantity] is preformatted ("2", "0,742"). */
    data class PurchaseRow(val label: String, val quantity: String?, val cents: Long, val unit: String? = null)

    data class StoreSpendRow(val store: String, val cents: Long, val purchases: Int)

    /** "Milk — 1,05 € at Mercadona, 5 Dec 2026 (offer until 10 Dec 2026)". */
    fun priceLine(product: String, row: PriceRow, l: ShareLabels, money: (Long) -> String, date: (LocalDate) -> String): String =
        product + INFO + l.format(l.priceAt, money(row.cents), row.store) + ", " + date(row.date) + notes(row, l, date).wrap()

    /** A product's current prices: its name line, the lowest price, then one line per store (cheapest first). */
    fun productPrices(
        title: String, rows: List<PriceRow>, l: ShareLabels, money: (Long) -> String, date: (LocalDate) -> String,
    ): String = buildString {
        append(title)
        val sorted = rows.sortedWith(compareBy<PriceRow> { it.cents }.thenByDescending { it.date })
        val best = sorted.firstOrNull()
        if (best == null) {
            append('\n').append(l.noPrice)
            return@buildString
        }
        append('\n').append(l.format(l.lowest, money(best.cents), best.store))
        for (r in sorted.take(MAX_LINES)) {
            append("\n- ").append(r.store).append(": ").append(money(r.cents))
            r.unitPrice?.let { append(" (").append(it).append(')') }
            append(" · ").append(date(r.date))
            notes(r, l, date).takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
        }
    }

    /**
     * A shopping list. [title] (the list name) and the totals are info lines (`— ...`), so pasting the text into the
     * app's text import gives back only the items.
     */
    fun list(
        title: String, rows: List<ListRow>, format: ListShareFormat, result: ListResult?, l: ShareLabels,
        money: (Long) -> String, storeName: (String) -> String,
    ): String = buildString {
        append("— ").append(title)
        for (r in rows.take(MAX_LINES)) {
            append('\n')
            append(
                when (format) {
                    ListShareFormat.BULLETS -> "- "
                    else -> if (r.ticked) "- [x] " else "- [ ] "
                },
            )
            if (r.amount == null && r.quantity > 1) append(r.quantity).append(" x ")
            append(r.name)
            r.amount?.let { append(INFO).append(it) }
            if (format == ListShareFormat.CHECKLIST_PRICES) {
                append(INFO)
                if (r.cents == null) append(l.noPrice)
                else {
                    if (r.amount != null) append("≈ ")
                    append(money(r.cents))
                    r.store?.let { append(" · ").append(it) }
                }
            }
        }
        if (format == ListShareFormat.CHECKLIST_PRICES && result != null && result.lines.any { it.lineCents != null }) {
            val approx = if (result.estimated) "≈ " else ""
            append("\n\n— ").append(l.format(l.bestSplit, approx + money(result.bestSplitCents)))
            result.cheapestSingleStore?.let { append("\n— ").append(l.format(l.allAt, storeName(it.storeId), approx + money(it.totalCents))) }
        }
    }

    /** A store and the current prices of the products shown for it. */
    fun store(
        name: String, details: List<String>, rows: List<StoreRow>, l: ShareLabels, money: (Long) -> String, date: (LocalDate) -> String,
    ): String = buildString {
        append(name)
        details.filter { it.isNotBlank() }.forEach { append('\n').append(it.trim()) }
        if (rows.isNotEmpty()) append('\n')
        for (r in rows.take(MAX_LINES)) {
            append("\n- ").append(r.product).append(": ").append(money(r.price.cents))
            r.price.unitPrice?.let { append(" (").append(it).append(')') }
            append(" · ").append(date(r.price.date))
            notes(r.price, l, date).takeIf { it.isNotEmpty() }?.let { append(" · ").append(it) }
        }
    }

    /** One month of spending: total, number of purchases and average, then each store (largest first). */
    fun spendingMonth(month: String, totalCents: Long, purchases: Int, byStore: List<StoreSpendRow>, l: ShareLabels, money: (Long) -> String): String =
        buildString {
            append(l.format(l.spendingTitle, month))
            append('\n').append(l.format(l.total, money(totalCents)))
            if (purchases > 0) append('\n').append(l.format(l.purchases, purchases, money(totalCents / purchases)))
            for (s in byStore.sortedByDescending { it.cents }.take(MAX_LINES)) {
                append("\n- ").append(s.store).append(": ").append(money(s.cents)).append(" (").append(s.purchases).append(')')
            }
        }

    /** One purchase, like a receipt: store and date, its lines (quantity, label, amount paid), the total. */
    fun purchase(store: String, day: String, rows: List<PurchaseRow>, totalCents: Long, l: ShareLabels, money: (Long) -> String): String =
        buildString {
            append(store).append(" · ").append(day)
            for (r in rows.take(MAX_LINES)) {
                append("\n- ")
                r.quantity?.let { append(it).append(r.unit?.let { u -> " $u " } ?: " x ") }
                append(r.label).append(": ").append(money(r.cents))
            }
            append('\n').append(l.format(l.total, money(totalCents)))
        }

    private fun notes(row: PriceRow, l: ShareLabels, date: (LocalDate) -> String): String = listOfNotNull(
        when {
            !row.isOffer -> null
            row.offerEnd != null -> l.format(l.offerUntil, date(row.offerEnd))
            else -> l.offer
        },
        l.stale.takeIf { row.stale },
    ).joinToString(", ")

    private fun String.wrap() = if (isEmpty()) "" else " ($this)"
}
