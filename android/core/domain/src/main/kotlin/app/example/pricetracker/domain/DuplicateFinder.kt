package app.example.pricetracker.domain

/** Two products that probably are the same item, and why. */
data class DuplicateCandidate(val productA: String, val productB: String, val sharedCodes: List<String>)

/**
 * Finds likely duplicate products. On one phone a barcode belongs to one product (saving it moves it), so a shared code
 * only appears after sync brings in a product another device created for the same item.
 */
object DuplicateFinder {
    /** [codes] are (productId, barcode) pairs of live products. Each pair of products is reported once, ordered by id. */
    fun byBarcode(codes: List<Pair<String, String>>): List<DuplicateCandidate> {
        val byCode = codes.map { (id, code) -> id to canonical(code.trim()) }
            .filter { it.second.isNotEmpty() }
            .groupBy({ it.second }, { it.first })
            .mapValues { it.value.distinct().sorted() }
            .filterValues { it.size > 1 }
        val shared = linkedMapOf<Pair<String, String>, MutableList<String>>()
        for ((code, ids) in byCode.toSortedMap()) {
            for (i in ids.indices) for (j in i + 1 until ids.size) shared.getOrPut(ids[i] to ids[j]) { mutableListOf() }.add(code)
        }
        return shared.map { (pair, c) -> DuplicateCandidate(pair.first, pair.second, c) }
            .sortedWith(compareBy({ it.productA }, { it.productB }))
    }

    /** A 12-digit UPC-A and its 13-digit EAN-13 form (leading 0) are one code: both become the 13-digit form. */
    private fun canonical(code: String): String =
        if (code.length in 12..13 && code.all { it in '0'..'9' }) code.padStart(13, '0') else code
}
