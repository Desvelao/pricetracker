package app.example.pricetracker.domain

import java.time.LocalDate
import java.time.YearMonth

/** What the spending views need to know about one purchase. */
data class PurchaseSummary(
    val id: String,
    val storeId: String,
    val date: LocalDate,
    val totalCents: Long,
    /** "receipt" or "shopping". */
    val source: String,
    val currency: String = "EUR",
    /** When the kept receipt photo last changed; null means none. */
    val photoVersion: Long? = null,
)

/** One line of a purchase: what was bought and what it cost. */
data class PurchaseLineSummary(
    val id: String,
    val productId: String?,
    val label: String,
    /** A count, or kg/litres for a weighed line. */
    val quantity: Double,
    val unitCents: Long,
    val lineCents: Long,
)

data class MonthTotal(val month: YearMonth, val cents: Long, val purchases: Int)
data class StoreSpend(val storeId: String, val cents: Long, val purchases: Int)

/** Spending per month and per store. Pure: callers pass only live (not deleted) purchases. */
object SpendingCalculator {
    /** The [months] months ending at [last], oldest first, with empty months present as zero. */
    fun monthly(purchases: List<PurchaseSummary>, last: YearMonth, months: Int = 12): List<MonthTotal> {
        val byMonth = purchases.groupBy { YearMonth.from(it.date) }
        return (months - 1 downTo 0).map { back ->
            val month = last.minusMonths(back.toLong())
            val list = byMonth[month].orEmpty()
            MonthTotal(month, list.sumOf { it.totalCents }, list.size)
        }
    }

    /** One month's spend per store, biggest first. */
    fun byStore(purchases: List<PurchaseSummary>, month: YearMonth): List<StoreSpend> =
        purchases.filter { YearMonth.from(it.date) == month }
            .groupBy { it.storeId }
            .map { (storeId, list) -> StoreSpend(storeId, list.sumOf { it.totalCents }, list.size) }
            .sortedWith(compareByDescending<StoreSpend> { it.cents }.thenBy { it.storeId })

    /** The month's purchases, newest first. */
    fun inMonth(purchases: List<PurchaseSummary>, month: YearMonth): List<PurchaseSummary> =
        purchases.filter { YearMonth.from(it.date) == month }.sortedWith(compareByDescending<PurchaseSummary> { it.date }.thenBy { it.id })
}
