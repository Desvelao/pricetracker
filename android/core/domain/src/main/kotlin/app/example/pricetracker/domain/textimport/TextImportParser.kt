package app.example.pricetracker.domain.textimport

/** One line of a pasted list: the product name, how many, and whether the source marked it as done. */
data class ImportLine(val raw: String, val name: String, val quantity: Int, val checked: Boolean)

/**
 * Turns pasted text (a Google Keep checklist, a notes app, a chat message) into lines. Input from a share intent is
 * untrusted, so the number and length of lines are capped.
 */
object TextImportParser {
    const val MAX_LINES = 500
    const val MAX_NAME = 120
    /** Longer lines are cut before any regex runs: shared text is untrusted and a huge line must not backtrack. */
    private const val MAX_LINE_CHARS = 400

    private val MARKER = Regex("""^\s*(?:[-*•–]\s+)?(?:\[\s*([xX✓✔]?)\s*]|([☐☑✓✔✅□■]))\s*""")
    private val BULLET = Regex("""^\s*[-*•–]\s+""")
    private val LEADING_QTY = Regex("""^(\d{1,2})\s*[xX×]\s+(\S.*)$""")
    private val TRAILING_QTY = Regex("""^(.*\S)\s+[xX×]\s*(\d{1,2})$""")
    private val PAREN_QTY = Regex("""^(.*\S)\s*\((\d{1,2})\)$""")
    private const val CHECKED_MARKS = "☑✓✔✅■"
    private val INFO = Regex("""(?:^|\s)—(?:\s|$)""")

    fun parse(text: String): List<ImportLine> =
        text.lineSequence().take(MAX_LINES * 2).mapNotNull(::parseLine).take(MAX_LINES).toList()

    private fun parseLine(full: String): ImportLine? {
        val raw = full.take(MAX_LINE_CHARS)
        var rest = raw.trim()
        var checked = false
        val marker = MARKER.find(rest)
        if (marker != null) {
            checked = marker.groups[1]?.value?.isNotEmpty() == true || marker.groups[2]?.value?.let { it in CHECKED_MARKS.map(Char::toString) } == true
            rest = rest.substring(marker.range.last + 1)
        } else {
            BULLET.find(rest)?.let { rest = rest.substring(it.range.last + 1) }
        }
        // An em dash between spaces (or at the start) begins information, as in the app's own shared lists
        // ("- [ ] Apples — 1,5 kg — 3,00 €", "— Best split: 6,00 €"): only the text before it is the item.
        INFO.find(rest)?.let { rest = rest.substring(0, it.range.first) }
        rest = rest.trim()
        var quantity = 1
        LEADING_QTY.find(rest)?.let { quantity = it.groupValues[1].toInt(); rest = it.groupValues[2] }
            ?: TRAILING_QTY.find(rest)?.let { quantity = it.groupValues[2].toInt(); rest = it.groupValues[1] }
            ?: PAREN_QTY.find(rest)?.let { quantity = it.groupValues[2].toInt(); rest = it.groupValues[1] }
        val name = rest.trim().take(MAX_NAME).trim()
        if (name.none(Char::isLetterOrDigit)) return null
        return ImportLine(raw.trim().take(MAX_NAME), name, quantity.coerceIn(1, 99), checked)
    }
}
