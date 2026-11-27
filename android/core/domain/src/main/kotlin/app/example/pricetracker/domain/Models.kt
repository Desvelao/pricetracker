package app.example.pricetracker.domain

import java.time.LocalDate

/** A generic item you compare across stores (not one exact SKU). */
data class Product(
    val id: String,
    val name: String,
    val brand: String? = null,
    /** Package size in [packUnit] (1.5 with "L", 500.0 with "g", 1.0 with "unit"). */
    val packSize: Double? = null,
    val packUnit: String? = null,
    /** Priced per one [packUnit] (any unit: kg, L, m, dozen...): a record is the price of one such unit, the amount is only known at the till. */
    val pricedPerUnit: Boolean = false,
    val category: String? = null,
    val notes: String? = null,
    val favourite: Boolean = false,
    /** Free-form labels, stored trimmed and lower-case. */
    val tags: List<String> = emptyList(),
    /** Several barcodes can point at one product (store-brand variants). */
    val barcodes: List<String> = emptyList(),
    /** When the photo file last changed (changes whenever a new photo is saved); null means no photo. */
    val photoVersion: Long? = null,
) {
    val hasPhoto: Boolean get() = photoVersion != null
}

data class Store(
    val id: String,
    val name: String,
    val notes: String? = null,
    /** Optional kind of store ("hardware"); a categorised store only shows on lists with items of that category. */
    val category: String? = null,
    /** The receipt parser used when scanning at this store; null means the built-in generic parser. */
    val parserId: String? = null,
)

/** One dated, append-only price for a product at a store. Money is whole cents. */
data class PriceRecord(
    val id: String,
    val productId: String,
    val storeId: String,
    val cents: Long,
    val currency: String,
    val recordedOn: LocalDate,
    /** Used only to order records recorded on the same day. */
    val createdAtMillis: Long = 0,
    val isOffer: Boolean = false,
    /** Last day the offer applies; null means open-ended. */
    val offerEnd: LocalDate? = null,
    /** Overrides the product's pack size when this store sells a different pack. */
    val packSize: Double? = null,
    /** Where the record came from: "manual", "shopping", "review" (later: "receipt"). */
    val source: String = "manual",
    /** Who recorded it (sync account) and on which device; null for a local-only record. */
    val recordedBy: String? = null,
    val deviceName: String? = null,
)

/** The price that currently applies for a product at one store. */
data class CurrentPrice(
    val storeId: String,
    val cents: Long,
    val recordedOn: LocalDate,
    val isOffer: Boolean,
    val stale: Boolean,
    val recordId: String,
    /** The record's own pack size when this store sells a different pack; null means the product's size. */
    val packSize: Double? = null,
    /** Last day of the offer; null for a regular price or an open-ended offer. */
    val offerEnd: LocalDate? = null,
)

/**
 * [amount] is the estimated kg/litres for a product sold by weight (null for a counted item); the cost factor is
 * then the amount instead of the count, and the total is an estimate.
 */
data class ListItem(val productId: String, val quantity: Int, val amount: Double? = null) {
    val factor: Double get() = amount ?: quantity.toDouble()

    /** Cost of this item at a price of [cents] (per piece, or per kg/l when [amount] is set). */
    fun costOf(cents: Long): Long = if (amount == null) cents * quantity else Math.round(cents * amount)
}
