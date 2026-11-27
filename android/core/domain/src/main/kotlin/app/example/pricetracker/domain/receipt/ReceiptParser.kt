package app.example.pricetracker.domain.receipt

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * One item line of a receipt. [lineCents] is what the line costs before any discount; [unitCents] is the price of
 * one unit (or of one kg or litre when [weighed]); [quantity] is a count, or a weight in kg or litres when [weighed].
 */
data class ParsedLine(
    val rawText: String,
    val quantity: Double,
    val unitCents: Long?,
    val lineCents: Long,
    val weighed: Boolean,
    val discountCents: Long = 0,
    /** For a weighed line: "kg" or "l" (grams and millilitres are converted). */
    val unit: String? = null,
) {
    /** What was actually paid for the line. */
    val netCents: Long get() = lineCents - discountCents
}

data class ParsedReceipt(
    val storeName: String?,
    val date: LocalDate?,
    val items: List<ParsedLine>,
    val totalCents: Long?,
    /** A custom regex ran out of its time budget on at least one line (that line counts as "no match"). */
    val timedOut: Boolean = false,
)

/**
 * Reads receipt text lines (from [LineRebuilder], or straight from a PDF) into items, a date, a store name and a
 * total. Pure: it never invents data, and whatever it cannot read is left for the review screen. Without a config it
 * is the generic parser; a [ParserConfig] adapts it to one kind of receipt (see [parse]).
 */
object ReceiptParser {
    private data class Money(val cents: Long, val negative: Boolean, val start: Int, val end: Int)

    private sealed interface ItemResult {
        data class Add(val line: ParsedLine) : ItemResult
        data class ReplaceLast(val line: ParsedLine) : ItemResult
        data object None : ItemResult
    }

    // 12,50  1.234,56  1 ,20  "1, 20": at least two decimals, optional thousands groups. Weights ("0,742") have three
    // decimals and are rejected by the trailing (?!\d).
    private val MONEY = Regex("""(?<!\d)(\d{1,3}(?:[.,]\d{3}){1,3}|\d{1,6})\s?[.,]\s?(\d{2})(?!\d)""")
    private val MONEY_COMMA = Regex("""(?<!\d)(\d{1,3}(?:\.\d{3}){1,3}|\d{1,6})\s?,\s?(\d{2})(?!\d)""")
    private val MONEY_DOT = Regex("""(?<!\d)(\d{1,3}(?:,\d{3}){1,3}|\d{1,6})\s?\.\s?(\d{2})(?!\d)""")

    // Dates and times look like prices ("14.11.26", "12.35"), so they are blanked out before prices are searched.
    private val DATE_LIKE = listOf(
        Regex("""\b\d{1,2}[/.\-]\d{1,2}[/.\-]\d{2,4}[ T]+\d{1,2}[:.]\d{2}\b"""),
        Regex("""\b\d{4}[/.\-]\d{1,2}[/.\-]\d{1,2}[ T]+\d{1,2}[:.]\d{2}\b"""),
        Regex("""\b\d{1,2}[/.\-]\d{1,2}[/.\-]\d{2,4}\b"""),
        Regex("""\b\d{4}[/.\-]\d{1,2}[/.\-]\d{1,2}\b"""),
        Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b"""),
    )

    /** One parse run: the config compiled once (words to regexes, patterns to safe regexes). */
    private class Ctx(val config: ParserConfig) {
        var timedOut = false
        val money: Regex = when (config.decimal) { DecimalMark.COMMA -> MONEY_COMMA; DecimalMark.DOT -> MONEY_DOT; DecimalMark.AUTO -> MONEY }
        val monthFirst = config.dateOrder == DateOrder.MONTH_FIRST
        val start = config.startMarker.takeIf { it.isNotBlank() }?.let(ReceiptKeywords::fold)
        val end = config.endMarker.takeIf { it.isNotBlank() }?.let(ReceiptKeywords::fold)
        private val builtIn = config.keepBuiltIn
        private val ignoreWords = words(config.ignoreWords)
        private val totalWords = words(config.totalWords)
        private val discountWords = words(config.discountWords)
        val itemRegex = regex(config.itemRegex)?.takeIf { SafeRegex.hasGroup(config.itemRegex, "name") && SafeRegex.hasGroup(config.itemRegex, "total") }
        val totalRegex = regex(config.totalRegex)
        val dateRegex = regex(config.dateRegex)
        val storeRegex = regex(config.storeRegex)
        val ignoreRegex = regex(config.ignoreRegex)
        val discountRegex = regex(config.discountRegex)

        fun isIgnored(folded: String, raw: String) =
            (builtIn && ReceiptKeywords.ignore.containsMatchIn(folded)) || ignoreWords?.containsMatchIn(folded) == true ||
                (ignoreRegex?.let { find(it, raw) != null } ?: false)
        fun isTotalLine(folded: String) = (builtIn && ReceiptKeywords.total.containsMatchIn(folded)) || totalWords?.containsMatchIn(folded) == true
        fun isDiscountStart(folded: String, raw: String) =
            (builtIn && ReceiptKeywords.discountStart.containsMatchIn(folded)) || discountWords?.containsMatchIn(folded) == true ||
                (discountRegex?.let { find(it, raw) != null } ?: false)
        private val tooSlow = HashSet<Regex>()

        /** A regex that ran out of time once is skipped for the rest of the run, so one bad pattern costs one budget. */
        fun find(regex: Regex, text: String): MatchResult? =
            if (regex in tooSlow) null else SafeRegex.find(regex, text) { timedOut = true; tooSlow += regex }

        private fun regex(pattern: String) = SafeRegex.compile(pattern)
        private fun words(list: List<String>): Regex? = list.map(ReceiptKeywords::fold).filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }
            ?.joinToString("|", prefix = "(?<![\\p{L}\\p{N}])(?:", postfix = ")(?![\\p{L}\\p{N}])") { Regex.escape(it) }?.let(::Regex)
    }

    private val WEIGHT = Regex("""(\d+[.,]\d{1,3})\s*(kgs?|grs?|g|lt|l|ml)\b""", RegexOption.IGNORE_CASE)
    private val OPERATOR = Regex("""(?<![\p{L}\p{N}])[xX*×@](?![\p{L}\p{N}])""")
    private val QTY_LEAD_X = Regex("""^\W*(\d{1,3})\s*[xX*×@]\s*(?=\S)""")
    private val QTY_TRAIL_X = Regex("""(\d{1,3})\s*[xX*×@]\s*$""")
    private val QTY_LEAD = Regex("""^\W*(\d{1,2})\s+(?=\p{L})""")
    private val QTY_COLUMN = Regex("""\s(\d{1,3})\s*$""")
    private val QTY_COLUMN_SPACED = Regex("""\s{2,}(\d{1,3})\s*$""")

    /**
     * [config] adapts the parse to one kind of receipt: item window (start and end marker), quantity and price layout,
     * decimal mark, date order, extra ignore/total/discount words and optional regexes. A config that does nothing
     * (the default) is the generic parser.
     */
    fun parse(lines: List<String>, today: LocalDate? = null, config: ParserConfig = ParserConfig.GENERIC): ParsedReceipt {
        val ctx = Ctx(config)
        val items = mutableListOf<ParsedLine>()
        var total: Long? = null
        var footer = false
        var pending: String? = null
        var firstItemIndex = -1
        var started = ctx.start == null

        for ((index, raw) in lines.withIndex()) {
            val line = raw.trim()
            if (line.isEmpty() || footer) continue
            val folded = ReceiptKeywords.fold(line)
            if (!started) { if (ctx.start?.let(folded::contains) == true) started = true; continue }
            if (ReceiptKeywords.columnHeader.containsMatchIn(folded)) { pending = null; continue }
            val masked = mask(line)
            val prices = findMoney(masked, ctx)

            val reachedEnd = ctx.end?.let(folded::contains) == true
            ctx.totalRegex?.let { rx ->
                val m = ctx.find(rx, line)
                val cents = m?.let { SafeRegex.group(it, "total") ?: SafeRegex.firstGroup(it) }?.let { parseCentsText(it, config.decimal) }
                if (cents != null) {
                    total = cents
                    if (items.isNotEmpty() || reachedEnd) footer = true
                    pending = null
                    return@let true
                }
                null
            }?.let { if (it) continue }

            if (prices.isNotEmpty() && (ctx.isTotalLine(folded) || (reachedEnd && ReceiptKeywords.total.containsMatchIn(folded)))) {
                // "TOTAL DESCUENTOS 0,50" and "TOTAL IVA 1,33" are summaries, not the amount to pay and not items.
                if (!ReceiptKeywords.notTotal.containsMatchIn(folded)) {
                    total = prices.last().cents
                    // After the total come tax tables, payment and thank-yous: nothing there is an item.
                    if (items.isNotEmpty() || reachedEnd) footer = true
                }
                pending = null
                continue
            }
            if (reachedEnd) { footer = true; continue }
            if (ctx.isIgnored(folded, line)) { pending = null; continue }
            if (ctx.itemRegex == null && prices.isEmpty()) {
                pending = if (looksLikeName(folded)) cleanName(line) else null
                continue
            }
            if (prices.isNotEmpty()) {
                val last = prices.last()
                if (last.negative || ctx.isDiscountStart(folded, line)) {
                    if (items.isNotEmpty()) items[items.lastIndex] = items.last().let { it.copy(discountCents = it.discountCents + last.cents) }
                    pending = null
                    continue
                }
            }
            val result = if (ctx.itemRegex != null) regexItem(line, ctx) else parseItem(masked, prices, pending, items.lastOrNull(), ctx)
            when (result) {
                is ItemResult.Add -> { if (firstItemIndex < 0) firstItemIndex = index; items.add(result.line) }
                is ItemResult.ReplaceLast -> items[items.lastIndex] = result.line
                ItemResult.None -> {}
            }
            pending = null
        }

        val headerEnd = if (firstItemIndex >= 0) firstItemIndex else minOf(lines.size, 8)
        val header = lines.subList(0, headerEnd).map { it.trim() }
        val store = ctx.storeRegex?.let { rx -> storeFromRegex(rx, lines, ctx) }
            ?: header.firstOrNull { plausibleStore(it, ctx) }?.let(::cleanStore)
        val date = customDate(lines, today, ctx) ?: findDate(lines, today, ctx.monthFirst)
        return ParsedReceipt(store, date, items, total, ctx.timedOut)
    }

    /** An item read by the parser's own regex: named groups `name`, `total`, and optionally `qty` and `unit`. */
    private fun regexItem(line: String, ctx: Ctx): ItemResult {
        val m = ctx.itemRegex?.let { ctx.find(it, line) } ?: return ItemResult.None
        val name = SafeRegex.group(m, "name")?.let(::cleanName).orEmpty()
        val total = SafeRegex.group(m, "total")?.let { parseCentsText(it, ctx.config.decimal) } ?: return ItemResult.None
        if (name.none { it.isLetter() }) return ItemResult.None
        val qty = SafeRegex.group(m, "qty")?.trim()?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() } ?: 1.0
        // A fractional quantity is a weight in kg.
        val weighed = qty != Math.rint(qty)
        val unit = SafeRegex.group(m, "unit")?.let { parseCentsText(it, ctx.config.decimal) }
            ?: if (qty > 1 || weighed) (total / qty).roundToLong() else total
        return ItemResult.Add(ParsedLine(name, qty, unit, total, weighed, unit = if (weighed) "kg" else null))
    }

    private fun storeFromRegex(rx: Regex, lines: List<String>, ctx: Ctx): String? {
        for (line in lines) {
            val m = ctx.find(rx, line) ?: continue
            val text = SafeRegex.group(m, "name") ?: SafeRegex.firstGroup(m) ?: m.value
            val clean = cleanStore(text)
            if (clean.isNotBlank()) return clean
        }
        return null
    }

    private fun customDate(lines: List<String>, today: LocalDate?, ctx: Ctx): LocalDate? {
        val rx = ctx.dateRegex ?: return null
        for (line in lines) {
            val m = ctx.find(rx, line) ?: continue
            val day = SafeRegex.group(m, "d")?.trim()?.toIntOrNull() ?: continue
            val monthText = SafeRegex.group(m, "m")?.trim()?.lowercase() ?: continue
            val month = monthText.toIntOrNull() ?: ReceiptKeywords.months[ReceiptKeywords.fold(monthText)] ?: continue
            val year = SafeRegex.group(m, "y")?.trim()?.toIntOrNull()?.let { if (it < 100) 2000 + it else it } ?: continue
            val d = date(year, month, day) ?: continue
            if (d.year in 2000..2100 && (today == null || !d.isAfter(today.plusDays(1)))) return d
        }
        return null
    }

    // ---- items ---------------------------------------------------------------------------------------------

    private fun parseItem(masked: String, allPrices: List<Money>, pending: String?, previous: ParsedLine?, ctx: Ctx): ItemResult {
        val prices = if (ctx.config.price == PriceStyle.LINE_TOTAL) listOf(allPrices.last()) else allPrices
        val lastPrice = prices.last()
        // A tax code after the last price ("1,20 A") is not part of the name.
        val tail = masked.substring(lastPrice.end).trim()
        val text = if (tail.length <= 2) masked.substring(0, lastPrice.end) else masked
        val builder = StringBuilder(text)
        for (p in prices.reversed()) if (p.end <= builder.length) builder.replace(p.start, p.end, " ")
        val rest = builder.toString().replace(Regex("""[€$£]|\beur\b""", RegexOption.IGNORE_CASE), " ")

        val weight = WEIGHT.find(rest)
        if (weight != null) {
            val nameBits = cleanName(
                rest.removeRange(weight.range).replace(ReceiptKeywords.perUnitMarker, " ").replace(OPERATOR, " "),
            )
            val marker = ReceiptKeywords.perUnitMarker.containsMatchIn(rest)
            val threeDecimals = weight.groupValues[1].takeLastWhile { it.isDigit() }.length == 3
            if (marker || threeDecimals || nameBits.count { it.isLetter() } < 2) {
                return weighedItem(weight, nameBits, prices, marker, pending, previous)
            }
        }

        var quantity = 1
        var working = rest
        val style = ctx.config.quantity
        val allowBefore = style == QuantityStyle.AUTO || style == QuantityStyle.BEFORE
        val allowAfter = style == QuantityStyle.AUTO || style == QuantityStyle.AFTER
        val allowColumn = style == QuantityStyle.AUTO || style == QuantityStyle.COLUMN
        val leadX = if (allowBefore) QTY_LEAD_X.find(working) else null
        val trailX = if (allowAfter) QTY_TRAIL_X.find(working) else null
        val lead = if (allowBefore) QTY_LEAD.find(working) else null
        when {
            leadX != null -> { quantity = leadX.groupValues[1].toInt(); working = working.removeRange(leadX.range) }
            trailX != null -> { quantity = trailX.groupValues[1].toInt(); working = working.removeRange(trailX.range) }
            lead != null && lead.groupValues[1].toInt() in 1..20 -> { quantity = lead.groupValues[1].toInt(); working = working.removeRange(lead.range) }
            allowColumn && prices.size >= 2 -> {
                // "Oat drink 1L  2  1,45  2,90": a quantity column between the name and the two prices.
                val column = QTY_COLUMN.find(working)
                val k = column?.groupValues?.get(1)?.toInt()
                if (column != null && k != null && k >= 1 && abs(prices[prices.size - 2].cents * k - lastPrice.cents) <= k) {
                    quantity = k
                    working = working.removeRange(column.range)
                }
            }
            allowColumn -> {
                // "Milk 1L    2    1,78": one price and a quantity column set apart by two or more spaces.
                val column = QTY_COLUMN_SPACED.find(working)
                val k = column?.groupValues?.get(1)?.toInt()
                if (column != null && k != null && k in 1..99 && working.substring(0, column.range.first).any { it.isLetter() }) {
                    quantity = k
                    working = working.removeRange(column.range)
                }
            }
        }
        if (quantity < 1) quantity = 1

        val name = cleanName(working).ifBlank { pending.orEmpty() }
        if (name.none { it.isLetter() }) return ItemResult.None

        val total = lastPrice.cents
        var unit = if (prices.size >= 2) prices[prices.size - 2].cents else null
        if (unit != null && quantity == 1 && unit > 0 && total > unit && total % unit == 0L && total / unit in 2..99 && style != QuantityStyle.NONE) {
            quantity = (total / unit).toInt() // "Water  0,50  1,50" means three at 0,50 each
        } else if (unit != null && quantity == 1 && unit > 0 && ctx.config.price == PriceStyle.UNIT_THEN_TOTAL && style != QuantityStyle.NONE) {
            // The layout says "unit price, then total", so the quantity is whatever turns one into the other.
            quantity = (total.toDouble() / unit).roundToLong().coerceIn(1, 99).toInt()
        }
        if (quantity == 1 || unit == null) unit = if (quantity > 1) (total.toDouble() / quantity).roundToLong() else total
        return ItemResult.Add(ParsedLine(name, quantity.toDouble(), unit, total, weighed = false))
    }

    private fun weighedItem(
        weight: MatchResult, nameBits: String, prices: List<Money>, marker: Boolean, pending: String?, previous: ParsedLine?,
    ): ItemResult {
        val value = weight.groupValues[1].replace(',', '.').toDouble()
        val unitName = weight.groupValues[2].lowercase()
        val kg = when (unitName) { "g", "gr", "grs", "ml" -> value / 1000 else -> value }
        val unitLabel = if (unitName == "l" || unitName == "lt" || unitName == "ml") "l" else "kg"
        val last = prices.last().cents
        val total: Long
        val unit: Long?
        var derivedTotal = false
        when {
            prices.size >= 2 -> { unit = prices.first().cents; total = last }
            marker -> { unit = prices[0].cents; total = (kg * unit).roundToLong(); derivedTotal = true }
            else -> { total = last; unit = if (kg > 0) (total / kg).roundToLong() else null }
        }
        val name = nameBits.ifBlank { pending.orEmpty() }
        if (name.isBlank()) {
            // A detail-only line ("0,742 kg x 2,15 €/kg") under an item that already has its total.
            if (derivedTotal && previous != null && !previous.weighed && abs(previous.lineCents - total) <= 3) {
                return ItemResult.ReplaceLast(previous.copy(quantity = kg, unitCents = unit, weighed = true, unit = unitLabel))
            }
            return ItemResult.None
        }
        return ItemResult.Add(ParsedLine(name, kg, unit, total, weighed = true, unit = unitLabel))
    }

    // ---- money, names, store, date -------------------------------------------------------------------------

    private fun mask(line: String): String {
        var s = line
        for (regex in DATE_LIKE) s = regex.replace(s) { " ".repeat(it.value.length) }
        return s
    }

    private fun findMoney(masked: String, ctx: Ctx): List<Money> = ctx.money.findAll(masked).mapNotNull { m ->
        // Groups are capped by the regex, but a garbage OCR line must never throw: skip what does not fit a Long.
        val whole = m.groupValues[1].filter(Char::isDigit).toLongOrNull() ?: return@mapNotNull null
        if (whole > Long.MAX_VALUE / 100 - 1) return@mapNotNull null
        Money(whole * 100 + m.groupValues[2].toLong(), isNegative(masked, m.range.first), m.range.first, m.range.last + 1)
    }.toList()

    /** A single minus right before the number (a currency symbol may sit between). A run of dashes is a leader line. */
    private fun isNegative(text: String, start: Int): Boolean {
        var i = start - 1
        while (i >= 0 && text[i] in "€$£") i--
        if (i < 0 || text[i] !in "-−–") return false
        return i == 0 || text[i - 1] !in "-−–"
    }

    private fun looksLikeName(folded: String): Boolean {
        val letters = folded.count { it.isLetter() }
        return letters >= 3 && letters >= folded.count { it.isDigit() }
    }

    private fun cleanName(text: String): String =
        text.replace(Regex("""[|_~=*]+"""), " ")
            .replace(Regex("""\.{2,}"""), " ")
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""^[^\p{L}\p{N}]+|[^\p{L}\p{N}%)]+$"""), "")
            .trim()

    private fun plausibleStore(line: String, ctx: Ctx): Boolean {
        if (line.isEmpty()) return false
        val folded = ReceiptKeywords.fold(line)
        val letters = folded.count { it.isLetter() }
        val digits = folded.count { it.isDigit() }
        if (letters < 3 || digits.toDouble() / folded.length >= 0.3) return false
        if (ReceiptKeywords.ignore.containsMatchIn(folded) || ReceiptKeywords.columnHeader.containsMatchIn(folded)) return false
        return findMoney(mask(line), ctx).isEmpty() && findDate(listOf(line), null) == null
    }

    private fun cleanStore(line: String): String {
        var s = line.trim()
        repeat(2) { s = ReceiptKeywords.legalSuffix.replace(s, "").trim() }
        return s.trim(' ', ',', '.', '-', '*', ':').replace(Regex("""\s+"""), " ")
    }

    private val DMY = Regex("""\b(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{4}|\d{2})\b""")
    private val YMD = Regex("""\b(\d{4})[/.\-](\d{1,2})[/.\-](\d{1,2})\b""")
    private val D_MON_Y = Regex("""\b(\d{1,2})\s*([a-z]{3,10})\.?,?\s*(\d{4}|\d{2})\b""")
    private val MON_D_Y = Regex("""\b([a-z]{3,10})\.?\s*(\d{1,2}),?\s*(\d{4})\b""")

    /** The first plausible date in the text; day first for numeric dates unless the second number cannot be a month. */
    fun findDate(lines: List<String>, today: LocalDate?, monthFirst: Boolean = false): LocalDate? {
        for (raw in lines) {
            val line = ReceiptKeywords.fold(raw)
            val candidates = buildList {
                YMD.findAll(line).forEach { add(date(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt())) }
                DMY.findAll(line).forEach { m ->
                    var d = if (monthFirst) m.groupValues[2].toInt() else m.groupValues[1].toInt()
                    var mo = if (monthFirst) m.groupValues[1].toInt() else m.groupValues[2].toInt()
                    if (mo > 12 && d <= 12) { val t = d; d = mo; mo = t }
                    add(date(year(m.groupValues[3]), mo, d))
                }
                D_MON_Y.findAll(line).forEach { m ->
                    ReceiptKeywords.months[m.groupValues[2]]?.let { add(date(year(m.groupValues[3]), it, m.groupValues[1].toInt())) }
                }
                MON_D_Y.findAll(line).forEach { m ->
                    ReceiptKeywords.months[m.groupValues[1]]?.let { add(date(m.groupValues[3].toInt(), it, m.groupValues[2].toInt())) }
                }
            }
            candidates.filterNotNull().firstOrNull { d -> d.year in 2000..2100 && (today == null || !d.isAfter(today.plusDays(1))) }
                ?.let { return it }
        }
        return null
    }

    private fun year(text: String): Int = text.toInt().let { if (it < 100) 2000 + it else it }
    private fun date(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()
}
