package app.example.pricetracker.domain.textimport

import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.receipt.AliasMatcher
import app.example.pricetracker.domain.receipt.Suggestion

sealed interface ImportDecision {
    data class Match(val productId: String) : ImportDecision
    data object New : ImportDecision
    data object Skip : ImportDecision
}

data class DraftLine(
    val raw: String,
    val name: String,
    val quantity: Int,
    val checked: Boolean,
    val decision: ImportDecision,
    val suggestions: List<Suggestion> = emptyList(),
    /** The existing product whose name equals this line's (not just a similar one), if any. */
    val exactId: String? = null,
)

data class ImportPlan(val newProducts: List<PlanNew>, val matches: List<PlanMatch>, val tag: String) {
    data class PlanNew(val name: String, val quantity: Int)
    data class PlanMatch(val productId: String, val quantity: Int)
}

/**
 * A pasted list on its way to the catalogue. Only an exact (normalised) name matches by itself; similar names are
 * suggestions. Checked lines are skipped unless [includeChecked]. Nothing is saved until the user confirms.
 */
data class ImportDraft(
    val lines: List<DraftLine>,
    val includeChecked: Boolean = false,
    val tag: String = "from-keep",
) {
    /** What will really happen to a line: a checked line is skipped while [includeChecked] is off. */
    fun effective(line: DraftLine): ImportDecision =
        if (line.checked && !includeChecked) ImportDecision.Skip else line.decision

    val newCount get() = lines.count { effective(it) is ImportDecision.New }
    val matchedCount get() = lines.count { effective(it) is ImportDecision.Match }
    val skippedCount get() = lines.count { effective(it) is ImportDecision.Skip }
    val canSave get() = newCount + matchedCount > 0

    fun withDecision(index: Int, decision: ImportDecision) = replace(index) { it.copy(decision = decision) }
    fun withName(index: Int, name: String) = replace(index) { it.copy(name = name) }
    fun withQuantity(index: Int, quantity: Int) = replace(index) { it.copy(quantity = quantity.coerceIn(1, 99)) }
    fun withIncludeChecked(value: Boolean) = copy(includeChecked = value)
    fun withTag(value: String) = copy(tag = value)

    private fun replace(index: Int, f: (DraftLine) -> DraftLine) =
        copy(lines = lines.mapIndexed { i, l -> if (i == index) f(l) else l })

    /** Merges lines that end up on the same product or the same new name, adding their quantities. */
    fun toPlan(): ImportPlan {
        val news = LinkedHashMap<String, ImportPlan.PlanNew>()
        val matches = LinkedHashMap<String, ImportPlan.PlanMatch>()
        for (line in lines) {
            val name = line.name.trim()
            when (val d = effective(line)) {
                is ImportDecision.Match -> matches.merge(d.productId, ImportPlan.PlanMatch(d.productId, line.quantity)) { a, b ->
                    a.copy(quantity = (a.quantity + b.quantity).coerceAtMost(99))
                }
                ImportDecision.New -> {
                    val key = AliasMatcher.normalise(name).ifEmpty { name.lowercase() }
                    if (name.isNotEmpty()) news.merge(key, ImportPlan.PlanNew(name, line.quantity)) { a, b ->
                        a.copy(quantity = (a.quantity + b.quantity).coerceAtMost(99))
                    }
                }
                ImportDecision.Skip -> Unit
            }
        }
        return ImportPlan(news.values.toList(), matches.values.toList(), tag.trim())
    }

    companion object {
        fun build(parsed: List<ImportLine>, products: List<Product>, tag: String = "from-keep"): ImportDraft {
            val byKey = products.groupBy { AliasMatcher.normalise(it.name) }.filterKeys { it.isNotEmpty() }
            val merged = LinkedHashMap<String, ImportLine>()
            for (line in parsed) {
                val key = AliasMatcher.normalise(line.name)
                if (key.isEmpty()) continue
                merged.merge(key, line) { a, b ->
                    a.copy(quantity = (a.quantity + b.quantity).coerceAtMost(99), checked = a.checked && b.checked)
                }
            }
            val lines = merged.map { (key, line) ->
                val exact = byKey[key]?.first()
                DraftLine(
                    raw = line.raw, name = line.name, quantity = line.quantity, checked = line.checked,
                    decision = if (exact != null) ImportDecision.Match(exact.id) else ImportDecision.New,
                    suggestions = if (exact != null) emptyList() else AliasMatcher.suggestions(line.name, products),
                    exactId = exact?.id,
                )
            }
            return ImportDraft(lines, tag = tag)
        }
    }
}
