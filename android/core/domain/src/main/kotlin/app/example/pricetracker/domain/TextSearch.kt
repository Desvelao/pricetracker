package app.example.pricetracker.domain

import app.example.pricetracker.domain.receipt.ReceiptKeywords
import java.text.Collator
import java.util.Locale

/** The one matching rule of every search box: case and accents are ignored, and words may come in any order. */
object TextSearch {
    /** True when every word of [query] appears in at least one of [fields]. A blank query matches everything. */
    fun matches(query: String, fields: List<String?>): Boolean {
        val words = ReceiptKeywords.fold(query).split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val folded = fields.mapNotNull { it?.let(ReceiptKeywords::fold) }
        return words.all { word -> folded.any { word in it } }
    }

    fun matches(query: String, text: String): Boolean = matches(query, listOf(text))

    /** Products are found by name, brand or barcode. */
    fun matches(query: String, product: Product): Boolean =
        matches(query, listOf(product.name, product.brand) + product.barcodes)
}

/** Alphabetical order of names as a reader of [locale] expects it: accented letters sort with their base letter. */
fun nameOrder(locale: Locale = Locale.ROOT): Comparator<String> {
    val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    return Comparator { a, b -> collator.compare(a, b) }
}
