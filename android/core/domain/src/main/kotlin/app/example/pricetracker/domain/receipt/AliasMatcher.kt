package app.example.pricetracker.domain.receipt

import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import kotlin.math.max
import kotlin.math.min

data class Suggestion(val productId: String, val score: Double)

/** A remembered receipt name: at this store, a line that normalises to [key] means this product. */
data class ReceiptAlias(val id: String, val storeId: String, val key: String, val productId: String)

/**
 * Receipt names are abbreviated and specific to each store ("LECHE ENT 1L"), so accuracy comes from remembered
 * aliases: (store, normalised receipt text) points to a product. Text with no alias gets ranked suggestions that the
 * user confirms; nothing is matched on similarity alone.
 */
object AliasMatcher {
    /** Longer keys are dropped by backup import and sync. */
    const val MAX_KEY_LENGTH = 200

    /** The key to remember for [text], or null when nothing usable is left of it or it is too long. */
    fun keyOf(text: String): String? = normalise(text).takeIf { it.isNotEmpty() && it.length <= MAX_KEY_LENGTH }

    /**
     * The alias key of a receipt text: lower case, no accents, punctuation turned into spaces, single-letter tokens
     * (tax codes) dropped. Sizes stay in the key, so "COLA 2L" and "COLA 33CL" are different products.
     */
    fun normalise(text: String): String =
        ReceiptKeywords.fold(text)
            .replace(Regex("""[^a-z0-9]+"""), " ")
            .split(' ')
            .filter { it.length >= 2 || it.all(Char::isDigit) && it.isNotEmpty() }
            .joinToString(" ")

    /** The best products for a receipt text, most similar first, none below [threshold]. */
    fun suggestions(
        rawText: String,
        products: List<Product>,
        limit: Int = 3,
        threshold: Double = 0.55,
        knownTexts: Map<String, List<String>> = emptyMap(),
    ): List<Suggestion> {
        val raw = tokens(rawText)
        if (raw.isEmpty()) return emptyList()
        return products
            .map { p ->
                val byName = score(raw, tokens(listOfNotNull(p.name, p.brand).joinToString(" ")))
                // Texts remembered for this product at any store (suggestion only, never an automatic match).
                val byAlias = knownTexts[p.id].orEmpty().maxOfOrNull { score(raw, tokens(it)) } ?: 0.0
                Suggestion(p.id, max(byName, byAlias))
            }
            .filter { it.score >= threshold }
            .sortedByDescending { it.score }
            .take(limit)
    }

    /** The store whose name matches the name printed on the receipt, if any. */
    fun matchStore(detectedName: String?, stores: List<Store>): Store? {
        val detected = normalise(detectedName ?: return null)
        if (detected.isEmpty()) return null
        stores.firstOrNull { normalise(it.name).let { n -> n.isNotEmpty() && (n == detected || containsWords(detected, n) || containsWords(n, detected)) } }
            ?.let { return it }
        val detectedTokens = detected.split(' ')
        return stores
            .map { it to score(detectedTokens, tokens(it.name)) }
            .filter { it.second >= 0.75 }
            .maxByOrNull { it.second }
            ?.first
    }

    /** True when [part] (at least 3 characters) appears in [whole] as whole words, so "dia" is not found in "media markt". */
    private fun containsWords(whole: String, part: String): Boolean =
        part.length >= 3 && " $whole ".contains(" $part ")

    private fun tokens(text: String): List<String> = normalise(text).split(' ').filter { it.isNotEmpty() }

    /** F-score over tokens, where an abbreviation or a small typo still counts as a (partial) match. */
    private fun score(a: List<String>, b: List<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val precision = a.sumOf { x -> b.maxOf { y -> similarity(x, y) } } / a.size
        val recall = b.sumOf { y -> a.maxOf { x -> similarity(x, y) } } / b.size
        return if (precision + recall == 0.0) 0.0 else 2 * precision * recall / (precision + recall)
    }

    private fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val s = when {
            a.length >= 3 && b.startsWith(a) -> 0.9    // LECH -> leche
            b.length >= 3 && a.startsWith(b) -> 0.85
            else -> 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)
        }
        return if (s >= 0.7) s else 0.0
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            previous = current
        }
        return previous[b.length]
    }
}
