package app.example.pricetracker.domain.receipt

import kotlin.math.abs

enum class ParserMode { FRIENDLY, ADVANCED }
enum class QuantityStyle { AUTO, BEFORE, AFTER, COLUMN, NONE }
enum class PriceStyle { AUTO, LINE_TOTAL, UNIT_THEN_TOTAL }
enum class DecimalMark { AUTO, COMMA, DOT }
enum class DateOrder { AUTO, DAY_FIRST, MONTH_FIRST }

/**
 * How one kind of receipt is laid out. The default value is the built-in generic parser. [mode] only says which tab
 * the editor opens: every field below always applies, and a regex (advanced) replaces the matching built-in step
 * only when it is set and valid, so switching tabs never loses anything.
 *
 * Regexes run case-insensitively on the text of one receipt line, with a length cap and a time budget
 * ([SafeRegex]), because a parser can arrive through a backup or from sync and must never freeze a scan.
 */
data class ParserConfig(
    val mode: ParserMode = ParserMode.FRIENDLY,
    /** Text that identifies this kind of receipt (for example the shop name as printed). Used to rank parsers. */
    val storeMatch: String = "",
    val quantity: QuantityStyle = QuantityStyle.AUTO,
    val price: PriceStyle = PriceStyle.AUTO,
    val decimal: DecimalMark = DecimalMark.AUTO,
    val dateOrder: DateOrder = DateOrder.AUTO,
    /** Items start after the first line containing this text (empty: from the top). */
    val startMarker: String = "",
    /** Items stop at the first line containing this text (empty: at the total). */
    val endMarker: String = "",
    val ignoreWords: List<String> = emptyList(),
    val discountWords: List<String> = emptyList(),
    val totalWords: List<String> = emptyList(),
    /** Keep the generic ignore, total and discount words next to the ones above. */
    val keepBuiltIn: Boolean = true,
    /** Named groups: `name` and `total` are required; `qty`, `unit` (unit price) are optional. */
    val itemRegex: String = "",
    /** Group `total` (or the first group) holds the amount to pay. */
    val totalRegex: String = "",
    /** Groups `d`, `m`, `y` (m may be a month name). */
    val dateRegex: String = "",
    /** Group `name` (or the first group, or the whole match) is the store name. */
    val storeRegex: String = "",
    val ignoreRegex: String = "",
    val discountRegex: String = "",
) {
    /** Problems that make a regex unusable. Empty when every set regex is fine. */
    fun problems(): List<ConfigProblem> = buildList {
        for ((field, pattern) in regexFields()) {
            if (pattern.isBlank()) continue
            if (pattern.length > MAX_REGEX_LENGTH) { add(ConfigProblem(field, ConfigProblem.Reason.TooLong)); continue }
            val compiled = SafeRegex.compile(pattern)
            if (compiled == null) { add(ConfigProblem(field, ConfigProblem.Reason.Invalid)); continue }
            if (field == RegexField.Item) {
                for (group in listOf("name", "total")) {
                    if (!SafeRegex.hasGroup(pattern, group)) add(ConfigProblem(field, ConfigProblem.Reason.MissingGroup, group))
                }
            }
        }
    }

    val isGeneric: Boolean get() = this == GENERIC

    /** Trims texts and caps list sizes so a stored or pulled config stays small. */
    fun sanitized(): ParserConfig = copy(
        storeMatch = storeMatch.trim().take(MAX_TEXT), startMarker = startMarker.trim().take(MAX_TEXT), endMarker = endMarker.trim().take(MAX_TEXT),
        ignoreWords = ignoreWords.cleanWords(), discountWords = discountWords.cleanWords(), totalWords = totalWords.cleanWords(),
        itemRegex = itemRegex.trim().take(MAX_REGEX_LENGTH * 2), totalRegex = totalRegex.trim().take(MAX_REGEX_LENGTH * 2),
        dateRegex = dateRegex.trim().take(MAX_REGEX_LENGTH * 2), storeRegex = storeRegex.trim().take(MAX_REGEX_LENGTH * 2),
        ignoreRegex = ignoreRegex.trim().take(MAX_REGEX_LENGTH * 2), discountRegex = discountRegex.trim().take(MAX_REGEX_LENGTH * 2),
    )

    private fun regexFields() = listOf(
        RegexField.Item to itemRegex, RegexField.Total to totalRegex, RegexField.Date to dateRegex,
        RegexField.Store to storeRegex, RegexField.Ignore to ignoreRegex, RegexField.Discount to discountRegex,
    )

    private fun List<String>.cleanWords() = map { it.trim().take(MAX_TEXT) }.filter { it.isNotEmpty() }.distinct().take(MAX_WORDS)

    companion object {
        val GENERIC = ParserConfig()
        const val MAX_REGEX_LENGTH = 300
        const val MAX_TEXT = 80
        const val MAX_WORDS = 60
    }
}

enum class RegexField { Item, Total, Date, Store, Ignore, Discount }

data class ConfigProblem(val field: RegexField, val reason: Reason, val detail: String? = null) {
    enum class Reason { TooLong, Invalid, MissingGroup }
}

/** A saved parser: a name and its [config]. The built-in generic parser is not a template (it has no id). */
data class ParserTemplate(val id: String, val name: String, val config: ParserConfig)

/** Thrown from inside a regex match that ran past its time budget. */
internal class RegexTimeout : RuntimeException(null, null, false, false)

/**
 * Regex use for user-supplied patterns: matching is cut off after a time budget (a catastrophic pattern such as
 * `(a+)+$` would otherwise hang the scan), lines are capped, and anything invalid simply does not match.
 */
object SafeRegex {
    private const val MAX_LINE = 400
    private const val BUDGET_MS = 40L

    fun compile(pattern: String): Regex? =
        if (pattern.isBlank() || pattern.length > ParserConfig.MAX_REGEX_LENGTH || hasNestedQuantifier(pattern)) null
        else runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()

    /**
     * True when a group that holds a repeat (`*`, `+`, `{n,m}`) is itself repeated, as in `(a+)+` or `(.*a){16}`: the
     * classic catastrophic-backtracking shape. The time budget below only works where the engine reads the text through
     * [CharSequence.get] (the JVM); Android's matcher copies the text and matches natively, so such patterns are
     * refused up front, on every platform.
     */
    fun hasNestedQuantifier(pattern: String): Boolean {
        val stack = ArrayDeque<Boolean>() // per open group: does it contain a repeat?
        var inClass = false
        var i = 0
        fun quantifierAt(j: Int): Boolean {
            if (j >= pattern.length) return false
            return when (pattern[j]) {
                '*', '+' -> true
                '{' -> Regex("""\{\d+(,\d*)?}""").matchAt(pattern, j) != null
                else -> false
            }
        }
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\\' -> i++ // skip the escaped character
                inClass -> if (c == ']') inClass = false
                c == '[' -> inClass = true
                c == '(' -> {
                    stack.addLast(false)
                    if (pattern.getOrNull(i + 1) == '?') {
                        i++ // the '?'
                        when (pattern.getOrNull(i + 1)) {
                            ':', '=', '!' -> i++
                            '<' -> if (pattern.getOrNull(i + 2) == '=' || pattern.getOrNull(i + 2) == '!') i += 2
                                   else i = pattern.indexOf('>', i).let { if (it < 0) pattern.length else it }
                        }
                    }
                }
                c == ')' -> {
                    val holdsRepeat = if (stack.isEmpty()) false else stack.removeLast()
                    val repeated = quantifierAt(i + 1)
                    if (holdsRepeat && repeated) return true
                    if ((holdsRepeat || repeated) && stack.isNotEmpty()) { stack.removeLast(); stack.addLast(true) }
                }
                c == '*' || c == '+' || (c == '{' && quantifierAt(i)) -> if (stack.isNotEmpty()) { stack.removeLast(); stack.addLast(true) }
            }
            i++
        }
        return false
    }

    fun hasGroup(pattern: String, name: String): Boolean = Regex("""\(\?<$name>""").containsMatchIn(pattern)

    /** The first match in [text], or null when none, or when the budget ran out (then [onTimeout] is called). */
    fun find(regex: Regex, text: String, onTimeout: () -> Unit = {}): MatchResult? {
        val capped = if (text.length > MAX_LINE) text.substring(0, MAX_LINE) else text
        return try {
            regex.find(Deadline(capped, System.nanoTime() + BUDGET_MS * 1_000_000), 0)
        } catch (_: RegexTimeout) {
            onTimeout()
            null
        }
    }

    /** The text of the first numbered group, or null when the pattern has none. */
    fun firstGroup(match: MatchResult): String? = if (match.groups.size > 1) match.groups[1]?.value else null

    /** The text of a named group, or null when the pattern has no such group or it did not take part. */
    fun group(match: MatchResult, name: String): String? =
        runCatching { match.groups[name]?.value }.getOrNull()

    private class Deadline(private val text: String, private val deadline: Long) : CharSequence {
        private var reads = 0
        override val length: Int get() = text.length
        override fun get(index: Int): Char {
            if ((++reads and 0x3FF) == 0 && System.nanoTime() > deadline) throw RegexTimeout()
            return text[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)
        override fun toString(): String = text
    }
}

/**
 * Money written as text, for amounts a custom regex captured. The decimal mark is the last `.` or `,` when it has one
 * or two digits after it (or the one chosen in the parser); anything else is a thousands separator.
 */
private const val MAX_WHOLE = Long.MAX_VALUE / 100 - 1

internal fun parseCentsText(text: String, mark: DecimalMark): Long? {
    val t = text.filter { it.isDigit() || it == '.' || it == ',' }
    if (t.none { it.isDigit() }) return null
    val sep = t.lastIndexOfAny(charArrayOf('.', ','))
    if (sep < 0) return t.toLongOrNull()?.takeIf { it <= MAX_WHOLE }?.times(100)
    val decimals = t.substring(sep + 1)
    val isDecimal = when (mark) {
        DecimalMark.COMMA -> t[sep] == ','
        DecimalMark.DOT -> t[sep] == '.'
        DecimalMark.AUTO -> decimals.length in 1..2
    } && decimals.length in 1..2
    val whole = (if (isDecimal) t.substring(0, sep) else t).filter { it.isDigit() }
    val wholeValue = (if (whole.isEmpty()) 0L else whole.toLongOrNull() ?: return null).takeIf { it <= MAX_WHOLE } ?: return null
    val frac = if (isDecimal) decimals.padEnd(2, '0').toLong() else 0L
    return wholeValue * 100 + frac
}

/** How well one parser read one receipt, for ranking parsers against each other. */
data class ParserEvaluation(
    /** Null for the built-in generic parser. */
    val parser: ParserTemplate?,
    val receipt: ParsedReceipt,
    /** The parser's identifying text appears on the receipt. */
    val textMatches: Boolean,
) {
    val linesCents: Long get() = receipt.items.sumOf { it.netCents }
    val addsUp: Boolean get() = receipt.items.isNotEmpty() && receipt.totalCents != null && abs(receipt.totalCents - linesCents) <= 1
    /** Total minus the lines: positive means lines are missing, null when no total was read. */
    val shortCents: Long? get() = receipt.totalCents?.let { it - linesCents }
    val score: Int
        get() = if (receipt.items.isEmpty()) 0 else
            (if (addsUp) 1000 else 0) + minOf(receipt.items.size, 60) * 10 + (if (textMatches) 20 else 0) +
                (if (receipt.storeName != null) 5 else 0) + (if (receipt.date != null) 3 else 0)
}

object ParserMatcher {
    /** True when [template]'s identifying text appears in any of [lines]. */
    fun textMatches(template: ParserTemplate?, lines: List<String>): Boolean {
        val needle = template?.config?.storeMatch?.takeIf { it.isNotBlank() }?.let(ReceiptKeywords::fold) ?: return false
        return lines.any { ReceiptKeywords.fold(it).contains(needle) }
    }

    fun evaluate(lines: List<String>, today: java.time.LocalDate?, template: ParserTemplate?): ParserEvaluation =
        ParserEvaluation(template, ReceiptParser.parse(lines, today, template?.config ?: ParserConfig.GENERIC), textMatches(template, lines))

    /** The generic parser and every template run on the same text, best first (ties keep the given order). */
    fun evaluateAll(lines: List<String>, today: java.time.LocalDate?, templates: List<ParserTemplate>): List<ParserEvaluation> =
        (listOf<ParserTemplate?>(null) + templates).map { evaluate(lines, today, it) }.sortedByDescending { it.score }
}
