package app.example.pricetracker.domain.receipt

import kotlin.math.abs

/** One recognised word with its bounding box in image pixels (what the OCR engine reports). */
data class OcrWord(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Double get() = (left + right) / 2.0
    val centerY: Double get() = (top + bottom) / 2.0
    val height: Int get() = bottom - top
}

/**
 * Turns recognised words back into text lines. The OCR engine's own line grouping is not trusted: on a receipt the
 * item name and its price sit far apart (two columns) and are often split into separate blocks.
 *
 * A photo is rarely straight. Over the wide gap between a name and its price a small tilt moves the text by more than
 * a line height, so the tilt is estimated first (median slope between words a few word-heights apart on the same
 * row) and removed from every word's vertical position. Lines are then clusters of words at the same corrected height.
 */
object LineRebuilder {
    fun rebuild(words: List<OcrWord>): List<String> {
        val usable = words.filter { it.text.isNotBlank() && it.height > 0 }
        if (usable.isEmpty()) return emptyList()
        val heights = usable.map { it.height }.sorted()
        val medianHeight = heights[heights.size / 2]
        val tolerance = medianHeight * 0.6
        val slope = estimateSlope(usable, medianHeight)

        fun y(word: OcrWord) = word.centerY - slope * word.centerX

        val lines = mutableListOf<MutableList<OcrWord>>()
        var currentMean = 0.0
        for (word in usable.sortedBy(::y)) {
            val last = lines.lastOrNull()
            if (last != null && abs(y(word) - currentMean) <= tolerance) {
                last.add(word)
                currentMean += (y(word) - currentMean) / last.size
            } else {
                lines.add(mutableListOf(word))
                currentMean = y(word)
            }
        }
        return lines.map { line -> line.sortedBy { it.left }.joinToString(" ") { it.text.trim() } }
    }

    /** Vertical drift per horizontal pixel, from word pairs 3 to 10 word-heights apart that are on the same row. */
    private fun estimateSlope(words: List<OcrWord>, medianHeight: Int): Double {
        val slopes = mutableListOf<Double>()
        for (a in words) for (b in words) {
            val dx = b.centerX - a.centerX
            val dy = b.centerY - a.centerY
            if (dx >= 3 * medianHeight && dx <= 10 * medianHeight && abs(dy) <= 0.5 * medianHeight) slopes.add(dy / dx)
        }
        if (slopes.size < 3) return 0.0
        slopes.sort()
        return slopes[slopes.size / 2]
    }
}
