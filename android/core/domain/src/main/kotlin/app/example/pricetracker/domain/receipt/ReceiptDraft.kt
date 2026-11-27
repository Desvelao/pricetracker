package app.example.pricetracker.domain.receipt

import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import kotlin.math.roundToLong

/** What the user decided for one receipt line on the review screen. */
sealed interface LineDecision {
    /** Not decided yet: saving is blocked until every line is matched, created as a product, or skipped. */
    data object Unresolved : LineDecision
    data class Matched(val productId: String) : LineDecision
    data class NewProduct(val name: String) : LineDecision
    /** Not an item (OCR noise, a bag fee you do not track): left out of the purchase and the prices. */
    data object Skip : LineDecision
}

data class DraftLine(
    val parsed: ParsedLine,
    val decision: LineDecision,
    /** True when a remembered alias matched this line without the user's help (the "hit rate"). */
    val autoMatched: Boolean,
    val suggestions: List<Suggestion>,
    /** Marked on the review screen: the price is saved as an offer. */
    val isOffer: Boolean = false,
    /** Last day of the offer; null means open-ended. */
    val offerEnd: LocalDate? = null,
    /** Names to remember for the product instead of the printed text; null means the printed text, empty means none. */
    val aliasTexts: List<String>? = null,
) {
    val rememberedTexts: List<String> get() = aliasTexts ?: listOf(parsed.rawText)

    /** A weighed line only gets a price record when the product is sold by weight; every other kept line does. */
    fun savesPrice(isPerKgProduct: (String) -> Boolean): Boolean = when (val d = decision) {
        is LineDecision.Matched -> !parsed.weighed || isPerKgProduct(d.productId)
        is LineDecision.NewProduct -> true
        LineDecision.Unresolved, LineDecision.Skip -> false
    }

    /** The unit price before any discount. */
    private val grossUnitCents: Long
        get() = parsed.unitCents
            ?: if (parsed.quantity > 0) (parsed.lineCents / parsed.quantity).roundToLong() else parsed.lineCents

    /**
     * The price to record for this line: the gross unit price, so a discount never becomes the regular price. A line
     * marked as an offer records what was really paid per unit.
     */
    val recordCents: Long
        get() {
            if (!isOffer || parsed.discountCents <= 0 || parsed.quantity <= 0) return grossUnitCents
            val net = (parsed.netCents / parsed.quantity).roundToLong()
            return if (net > 0) net else grossUnitCents
        }

    internal val unitCents: Long get() = grossUnitCents
}

/** Do the lines add up to the printed total? A difference means a misread line or a missed discount. */
data class ReceiptCheck(val linesCents: Long, val totalCents: Long?, val differenceCents: Long?) {
    val addsUp: Boolean get() = differenceCents == 0L
}

/** A product a plan line refers to: an existing one, or one to create. */
sealed interface ProductRef {
    data class Existing(val productId: String) : ProductRef
    /** [perKg] is true for a weighed line: the new product is sold by weight or volume ([unit] "kg" or "l", size 1). */
    data class New(val name: String, val perKg: Boolean, val unit: String = "kg") : ProductRef
}

data class PlanLine(
    val label: String,
    val product: ProductRef,
    /** A count, or kg/litres for a weighed line. */
    val quantity: Double,
    val unitCents: Long,
    /** Before any discount. */
    val grossCents: Long,
    /** What was paid for the line (gross minus discount). */
    val netCents: Long,
    /** The price to append as a price record, or null when this line must not create one. */
    val recordUnitCents: Long?,
    val recordOffer: Boolean = false,
    val recordOfferEnd: LocalDate? = null,
    /** The receipt texts to remember as names of the product. */
    val aliasTexts: List<String> = listOf(label),
)

/** Everything the data layer needs to save a reviewed receipt in one transaction. */
data class SavePlan(
    val storeId: String,
    val date: LocalDate,
    val currency: String,
    /** The receipt's printed total, or the sum of the lines when none was read. */
    val totalCents: Long,
    val lines: List<PlanLine>,
)

/**
 * A scanned receipt being reviewed. Immutable: every edit returns a new draft, so the review screen can keep it in
 * a state flow. The only things saved are what the user confirmed.
 */
data class ReceiptDraft(
    val storeId: String?,
    val detectedStoreName: String?,
    val date: LocalDate,
    val totalCents: Long?,
    val lines: List<DraftLine>,
) {
    val autoMatchedCount: Int get() = lines.count { it.autoMatched }
    val unresolvedCount: Int get() = lines.count { it.decision is LineDecision.Unresolved }
    private val kept: List<DraftLine> get() = lines.filter { it.decision !is LineDecision.Skip }

    val check: ReceiptCheck
        get() {
            val sum = kept.sumOf { it.parsed.netCents }
            return ReceiptCheck(sum, totalCents, totalCents?.let { it - sum })
        }

    /** A store is chosen, nothing is left undecided, and at least one line will be saved. */
    val canSave: Boolean get() = storeId != null && unresolvedCount == 0 && kept.isNotEmpty()

    fun withStore(
        storeId: String?,
        aliases: Map<String, String>,
        products: List<Product>,
        knownTexts: Map<String, List<String>> = emptyMap(),
    ): ReceiptDraft =
        copy(storeId = storeId, lines = lines.map { rematch(it, aliases, products, knownTexts) })

    fun withDate(date: LocalDate) = copy(date = date)
    fun withTotal(totalCents: Long?) = copy(totalCents = totalCents)
    fun withDecision(index: Int, decision: LineDecision) =
        copy(lines = lines.mapIndexed { i, l -> if (i == index) l.copy(decision = decision, autoMatched = false) else l })

    fun withLine(index: Int, parsed: ParsedLine) =
        copy(lines = lines.mapIndexed { i, l -> if (i == index) l.copy(parsed = parsed) else l })

    fun withOffer(index: Int, isOffer: Boolean, offerEnd: LocalDate? = null) = copy(
        lines = lines.mapIndexed { i, l -> if (i == index) l.copy(isOffer = isOffer, offerEnd = offerEnd.takeIf { isOffer }) else l },
    )

    /** Replaces the names remembered for one line. Blank entries are dropped. */
    fun withAliasTexts(index: Int, texts: List<String>) = copy(
        lines = lines.mapIndexed { i, l ->
            if (i != index) return@mapIndexed l
            val clean = texts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            l.copy(aliasTexts = clean.takeIf { it != listOf(l.parsed.rawText) })
        },
    )

    /**
     * The plan to save. Price records use the gross unit price: a discount lowers what was spent but never becomes the
     * product's regular price (only a line marked as an offer records the discounted price). A weighed line only gets a
     * price record when the product is sold by weight. An offer cannot end before the receipt's date.
     */
    fun toSavePlan(currency: String, isPerKgProduct: (String) -> Boolean): SavePlan {
        val store = requireNotNull(storeId) { "Choose a store first" }
        val planLines = kept.map { line ->
            val p = line.parsed
            val ref = when (val d = line.decision) {
                is LineDecision.Matched -> ProductRef.Existing(d.productId)
                is LineDecision.NewProduct -> ProductRef.New(d.name, perKg = p.weighed, unit = p.unit ?: "kg")
                else -> error("Resolve every line first")
            }
            val record = if (line.savesPrice(isPerKgProduct)) line.recordCents else null
            val offer = record != null && line.isOffer
            PlanLine(
                p.rawText, ref, p.quantity, line.unitCents, p.lineCents, p.netCents, record,
                recordOffer = offer, recordOfferEnd = line.offerEnd?.takeIf { offer }?.let { maxOf(it, date) },
                aliasTexts = line.rememberedTexts,
            )
        }
        return SavePlan(store, date, currency, totalCents ?: check.linesCents, planLines)
    }

    companion object {
        /**
         * Starts a draft from a parsed receipt. The store is matched by name; lines are matched through the store's
         * remembered aliases (key -> product id); everything else gets suggestions and waits for the user.
         */
        fun create(
            parsed: ParsedReceipt,
            stores: List<Store>,
            products: List<Product>,
            aliasesFor: (storeId: String) -> Map<String, String>,
            today: LocalDate,
            knownTexts: Map<String, List<String>> = emptyMap(),
        ): ReceiptDraft {
            val store = AliasMatcher.matchStore(parsed.storeName, stores)
            val aliases = store?.let { aliasesFor(it.id) }.orEmpty()
            val base = parsed.items.map {
                DraftLine(it, LineDecision.Unresolved, autoMatched = false, suggestions = emptyList())
            }
            return ReceiptDraft(store?.id, parsed.storeName, parsed.date ?: today, parsed.totalCents, base)
                .let { draft -> draft.copy(lines = draft.lines.map { rematch(it, aliases, products, knownTexts) }) }
        }

        private fun rematch(line: DraftLine, aliases: Map<String, String>, products: List<Product>, knownTexts: Map<String, List<String>>): DraftLine {
            // Lines the user already decided by hand are never touched.
            if (line.decision !is LineDecision.Unresolved && !line.autoMatched) return line
            val key = AliasMatcher.normalise(line.parsed.rawText)
            val productId = aliases[key]?.takeIf { id -> products.any { it.id == id } }
            return if (productId != null) {
                line.copy(decision = LineDecision.Matched(productId), autoMatched = true, suggestions = emptyList())
            } else {
                line.copy(decision = LineDecision.Unresolved, autoMatched = false, suggestions = AliasMatcher.suggestions(line.parsed.rawText, products, knownTexts = knownTexts))
            }
        }
    }
}
