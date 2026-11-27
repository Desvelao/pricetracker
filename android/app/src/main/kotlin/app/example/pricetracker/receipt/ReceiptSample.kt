package app.example.pricetracker.receipt

import app.example.pricetracker.PriceBook
import app.example.pricetracker.data.repo.AliasRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.receipt.AliasMatcher
import app.example.pricetracker.domain.receipt.ParsedReceipt
import app.example.pricetracker.domain.receipt.ReceiptDraft
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * The text recognised from the last receipt that was read, kept in memory only. The parser editor compares its current
 * rules with this text, so a receipt is read once (by a scan, or loaded in the editor) and every edit is tested
 * against the same lines without reading the photo or PDF again.
 */
@Singleton
class ReceiptSample @Inject constructor() {
    /** Recognised (or pasted) lines, null until something was read. */
    val lines = MutableStateFlow<List<String>?>(null)

    /** Where the lines came from. */
    val origin = MutableStateFlow(Origin.None)

    enum class Origin { None, Scan, Loaded, Pasted }

    fun set(lines: List<String>, origin: Origin) { this.lines.value = lines; this.origin.value = origin }
    fun clear() { lines.value = null; origin.value = Origin.None }
}

/** Turns a parsed receipt into the draft the review screen edits (store match, remembered aliases, product hints). */
@Singleton
class ReceiptDraftFactory @Inject constructor(
    private val book: PriceBook,
    private val aliases: AliasRepository,
    private val time: TimeSource,
) {
    suspend fun build(parsed: ParsedReceipt): ReceiptDraft {
        val snapshot = book.snapshot.first()
        val store = AliasMatcher.matchStore(parsed.storeName, snapshot.stores)
        val remembered = store?.let { aliases.mapFor(it.id) }.orEmpty()
        return ReceiptDraft.create(parsed, snapshot.stores, snapshot.products, { remembered }, time.today(), aliases.knownTexts())
    }
}
