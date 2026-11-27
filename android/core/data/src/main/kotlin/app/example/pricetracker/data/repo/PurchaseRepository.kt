package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AliasDao
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.PriceRecordEntity
import app.example.pricetracker.data.db.ProductDao
import app.example.pricetracker.data.db.PurchaseDao
import app.example.pricetracker.data.db.PurchaseEntity
import app.example.pricetracker.data.db.PurchaseLineEntity
import app.example.pricetracker.data.db.ReceiptAliasEntity
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.PurchaseDraft
import app.example.pricetracker.domain.PurchaseLineSummary
import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.receipt.AliasMatcher
import app.example.pricetracker.domain.receipt.ProductRef
import app.example.pricetracker.domain.receipt.ReceiptAlias
import app.example.pricetracker.domain.receipt.SavePlan
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** `sourceRef` of a line added in the editor: there is no receipt text and no list item behind it. */
private const val ADDED_LINE = "manual"

internal fun PurchaseEntity.toSummary() =
    PurchaseSummary(id, storeId, LocalDate.ofEpochDay(dateEpochDay), totalCents, source, currency, photoUpdatedAt)

internal fun PurchaseLineEntity.toSummary() = PurchaseLineSummary(id, productId, label, quantity, unitCents, lineCents)

/** Remembered receipt aliases: (store, normalised receipt text) -> product. */
@Singleton
class AliasRepository @Inject constructor(private val db: AppDatabase, private val time: TimeSource) {
    private val aliases get() = db.aliases()

    /** Every remembered name, one per store and key: the one [mapFor] would use. */
    fun observe(): Flow<List<ReceiptAlias>> = aliases.observeLive().map { rows ->
        rows.sortedBy { it.updatedAt }.associateBy { it.storeId to it.aliasKey }.values
            .map { ReceiptAlias(it.id, it.storeId, it.aliasKey, it.productId) }
    }

    /**
     * Adds a name ([id] null) or changes one. The saved row is the only one left for its store and key; a name that
     * moves to another store or text leaves nothing behind at the old one. Returns false when [text] cannot be used.
     * Does nothing when the edited name was deleted meanwhile.
     */
    suspend fun save(id: String?, storeId: String, productId: String, text: String): Boolean {
        val key = AliasMatcher.keyOf(text) ?: return false
        db.withTransaction {
            val now = time.nowMillis()
            val edited = id?.let { aliases.get(it) }
            if (id != null && (edited == null || edited.deletedAt != null)) return@withTransaction
            if (edited != null && (edited.storeId != storeId || edited.aliasKey != key)) {
                retire(aliases.liveWith(edited.storeId, edited.aliasKey).filter { it.id != edited.id }, now)
            }
            val target = edited ?: aliases.find(storeId, key)
            val row = target?.copy(storeId = storeId, aliasKey = key, productId = productId, deletedAt = null)
                ?: ReceiptAliasEntity(time.newId(), storeId, key, productId, now, now, null)
            retire(aliases.liveWith(storeId, key).filter { it.id != row.id }, now)
            if (row != target) aliases.upsert(row.copy(updatedAt = now))
        }
        return true
    }

    /** Forgets a name: every row with its store and key, so a duplicate that came by sync does not take its place. */
    suspend fun delete(id: String) = db.withTransaction {
        val row = aliases.get(id) ?: return@withTransaction
        retire(aliases.liveWith(row.storeId, row.aliasKey), time.nowMillis())
    }

    private suspend fun retire(rows: List<ReceiptAliasEntity>, now: Long) {
        if (rows.isNotEmpty()) aliases.upsertAll(rows.map { it.copy(deletedAt = now, updatedAt = now) })
    }

    /** Key to product id for one store. When a key was remembered twice, the latest wins. */
    suspend fun mapFor(storeId: String): Map<String, String> =
        aliases.liveFor(storeId).sortedBy { it.updatedAt }.associate { it.aliasKey to it.productId }

    /** Product id to the receipt texts remembered for it at any store: extra material for suggestions. */
    suspend fun knownTexts(): Map<String, List<String>> =
        aliases.all().filter { it.deletedAt == null }.groupBy({ it.productId }, { it.aliasKey })
}

/**
 * Purchases: every scanned receipt and every ticked shopping list. All writes that touch several tables run in one
 * transaction, so a failed receipt save leaves no half-written purchase, price record or alias behind.
 */
@Singleton
class PurchaseRepository @Inject constructor(
    private val db: AppDatabase,
    private val purchases: PurchaseDao,
    private val aliases: AliasDao,
    private val products: ProductDao,
    private val catalog: CatalogRepository,
    private val prices: PriceRepository,
    private val time: TimeSource,
) {
    // Taken from the database so that editing needs no extra constructor parameter.
    private val priceRows get() = db.prices()

    fun observeAll(): Flow<List<PurchaseSummary>> = purchases.observeAll().map { rows -> rows.map { it.toSummary() } }
    fun observe(id: String): Flow<PurchaseSummary?> = purchases.observe(id).map { it?.toSummary() }
    /** Number of lines per purchase id, for the purchase list. */
    fun observeLineCounts(): Flow<Map<String, Int>> = purchases.observeLineCounts().map { rows -> rows.associate { it.purchaseId to it.n } }

    fun observeLines(purchaseId: String): Flow<List<PurchaseLineSummary>> =
        purchases.observeLines(purchaseId).map { rows -> rows.map { it.toSummary() } }

    /** What was paid for each ticked item of a list: list item id to the cents of its shopping line. */
    fun observeShoppingPaid(listId: String): Flow<Map<String, Long>> =
        purchases.observeListItemLines(listId).map { rows -> rows.associate { it.sourceRef!! to it.lineCents } }

    /** A receipt already saved for this store, day and total: scanning the same paper twice. */
    suspend fun duplicateOf(storeId: String, date: LocalDate, totalCents: Long): PurchaseSummary? =
        purchases.findReceipt(storeId, date.toEpochDay(), totalCents)?.toSummary()

    /** A ticked-list purchase at this store on this day, which a receipt of the same trip would double count. */
    suspend fun shoppingTripAt(storeId: String, date: LocalDate): PurchaseSummary? =
        purchases.shoppingAt(storeId, date.toEpochDay()).firstOrNull()?.toSummary()

    /**
     * Saves a reviewed receipt: new products, the price records (source "receipt"), the purchase with its lines, and the
     * aliases that make the next receipt from this store match by itself. [replaceShopping] soft-deletes the ticked-list
     * purchase of the same store and day, which this receipt replaces. Returns the purchase id.
     */
    suspend fun saveReceipt(plan: SavePlan, replaceShopping: Boolean = false): String = db.withTransaction {
        val now = time.nowMillis()
        val purchaseId = time.newId()
        val createdByName = mutableMapOf<String, String>()
        val lines = mutableListOf<PurchaseLineEntity>()
        for ((index, line) in plan.lines.withIndex()) {
            val productId = when (val ref = line.product) {
                is ProductRef.Existing -> ref.productId
                // Two lines named the same new product become one product, not two.
                is ProductRef.New -> createdByName.getOrPut(ref.name.trim().lowercase()) {
                    catalog.saveProduct(Product("", ref.name, packSize = if (ref.perKg) 1.0 else null, packUnit = if (ref.perKg) ref.unit else null, pricedPerUnit = ref.perKg))
                }
            }
            val recordId = line.recordUnitCents?.let { cents ->
                prices.add(productId, plan.storeId, cents, plan.currency, plan.date, line.recordOffer, line.recordOfferEnd, source = "receipt")
            }
            // One millisecond apart, so the lines read back in the order printed on the receipt.
            lines += PurchaseLineEntity(time.newId(), purchaseId, productId, line.label, line.quantity, line.unitCents, line.netCents, recordId, null, now + index, now, null)
            for (text in line.aliasTexts) learn(plan.storeId, text, productId, now)
        }
        purchases.upsert(PurchaseEntity(purchaseId, plan.storeId, plan.date.toEpochDay(), plan.totalCents, plan.currency, "receipt", null, null, now, now, null))
        purchases.upsertLines(lines)
        if (replaceShopping) {
            for (trip in purchases.shoppingAt(plan.storeId, plan.date.toEpochDay())) {
                purchases.softDeleteLinesOf(trip.id, now)
                purchases.softDelete(trip.id, now)
            }
        }
        purchaseId
    }

    // ---- editing a saved purchase -----------------------------------------------------------------------------

    /**
     * Saves the changes between [original] (what the editor loaded) and [edited], and keeps the price history in step.
     * Only what the user changed is written, so rows that arrived by sync meanwhile are not overwritten. Does nothing
     * when the purchase was deleted meanwhile.
     */
    suspend fun update(id: String, original: PurchaseDraft, edited: PurchaseDraft) = db.withTransaction {
        val purchase = purchases.get(id)?.takeIf { it.deletedAt == null } ?: return@withTransaction
        val now = time.nowMillis()
        val storeId = if (edited.storeId != original.storeId) edited.storeId else purchase.storeId
        val day = if (edited.date != original.date) edited.date.toEpochDay() else purchase.dateEpochDay
        val total = edited.totalCents?.takeIf { it != original.totalCents } ?: purchase.totalCents
        val before = original.lines.associateBy { it.id }
        val after = edited.lines.filter { it.id != null }.associateBy { it.id }
        val createdByName = mutableMapOf<String, String>()
        val current = purchases.liveLines(id)

        suspend fun productId(ref: ProductRef): String = when (ref) {
            is ProductRef.Existing -> ref.productId
            is ProductRef.New -> createdByName.getOrPut(ref.name.trim().lowercase()) {
                catalog.saveProduct(Product("", ref.name, packSize = if (ref.perKg) 1.0 else null, packUnit = if (ref.perKg) ref.unit else null, pricedPerUnit = ref.perKg))
            }
        }

        for (row in current) {
            if (row.id in edited.removedIds) {
                recordOf(row, purchase)?.let { if (!isShared(it, row)) prices.delete(it.id) }
                purchases.upsertLine(row.copy(deletedAt = now, updatedAt = now))
                continue
            }
            val change = after[row.id]?.takeIf { it != before[row.id] }
            var next = row
            if (change != null) {
                val old = before.getValue(row.id)
                val chosen = change.product?.takeIf { it != old.product }?.let { productId(it) }
                next = row.copy(
                    productId = chosen ?: row.productId,
                    quantity = if (change.quantity != old.quantity) change.quantity else row.quantity,
                    unitCents = if (change.unitCents != old.unitCents) change.unitCents else row.unitCents,
                    lineCents = if (change.lineCents != old.lineCents) change.lineCents else row.lineCents,
                )
                if (next.productId != row.productId) {
                    val printed = purchase.source == "receipt" && row.sourceRef != ADDED_LINE
                    // Receipt text stays and is remembered for the new product; any other label is just the product name.
                    if (printed) learn(storeId, row.label, next.productId!!, now)
                    else next = next.copy(label = products.get(next.productId!!)?.name ?: row.label)
                }
            }
            next = next.copy(priceRecordId = syncPrice(purchase, row, next, storeId, day))
            if (next != row) purchases.upsertLine(next.copy(updatedAt = now))
        }

        // One millisecond apart after the last line, so added lines read back at the end, in order.
        var createdAt = maxOf(now, (current.maxOfOrNull { it.createdAt } ?: 0) + 1)
        for (line in edited.lines.filter { it.id == null }) {
            val productId = productId(requireNotNull(line.product) { "A new line needs a product" })
            val recordId = if (recordsPrice(productId, line.quantity)) {
                prices.add(productId, storeId, line.unitCents, purchase.currency, LocalDate.ofEpochDay(day), source = purchase.source)
            } else null
            purchases.upsertLine(
                PurchaseLineEntity(
                    time.newId(), id, productId, products.get(productId)?.name ?: line.label, line.quantity, line.unitCents,
                    line.lineCents, recordId, ADDED_LINE, createdAt++, now, null,
                ),
            )
        }

        // Written last: the lines above are matched to their price records through the old store and day.
        if (storeId != purchase.storeId || day != purchase.dateEpochDay || total != purchase.totalCents) {
            purchases.upsert(purchase.copy(storeId = storeId, dateEpochDay = day, totalCents = total, updatedAt = now))
        }
    }

    /** A whole count always has a price; a fraction is a weight or volume, priced only for products sold that way. */
    private suspend fun recordsPrice(productId: String, quantity: Double): Boolean =
        quantity % 1.0 == 0.0 || products.get(productId)?.pricedPerUnit == true

    /** The live price record a saved line stands on, if there is one. */
    private suspend fun recordOf(line: PurchaseLineEntity, purchase: PurchaseEntity): PriceRecordEntity? {
        line.priceRecordId?.let { id -> return priceRows.get(id)?.takeIf { it.deletedAt == null } }
        if (purchase.source != "shopping") return null
        val productId = line.productId ?: return null
        return priceRows.findShopping(productId, purchase.storeId, purchase.dateEpochDay, line.unitCents)
    }

    private suspend fun isShared(record: PriceRecordEntity, line: PurchaseLineEntity): Boolean =
        purchases.otherLinesUsing(line.id, record.id, record.productId, record.storeId, record.recordedOn, record.cents) > 0

    /**
     * Brings the price history in step with one edited line ([purchase] and [old] are as saved, the rest is new).
     * Returns the id of the record the line stands on now. A record another line also stands on is left as it is, and
     * a new one is written instead.
     */
    private suspend fun syncPrice(
        purchase: PurchaseEntity, old: PurchaseLineEntity, new: PurchaseLineEntity, storeId: String, day: Long,
    ): String? {
        val productChanged = new.productId != old.productId
        val storeChanged = storeId != purchase.storeId
        val dayChanged = day != purchase.dateEpochDay
        val unitChanged = new.unitCents != old.unitCents
        val quantityChanged = new.quantity != old.quantity
        if (!productChanged && !storeChanged && !dayChanged && !unitChanged && !quantityChanged) return old.priceRecordId
        val productId = new.productId ?: return old.priceRecordId
        val record = recordOf(old, purchase)
        val shared = record != null && isShared(record, old)
        suspend fun drop() { if (record != null && !shared) prices.delete(record.id) }
        suspend fun add(cents: Long, on: Long, at: String) =
            prices.add(productId, at, cents, purchase.currency, LocalDate.ofEpochDay(on), source = purchase.source)
        // An offer that recorded the discounted price (not the line's unit price) keeps recording what was paid per unit.
        fun priceAfterEdit(r: PriceRecordEntity): Long = when {
            !unitChanged -> r.cents
            r.isOffer && r.cents != old.unitCents && new.quantity > 0 -> Math.round(new.lineCents / new.quantity)
            else -> new.unitCents
        }
        // As in a bulk date change: an offer never ends before the day it was seen.
        fun offerEndOn(r: PriceRecordEntity, on: Long) = r.offerEnd?.let { LocalDate.ofEpochDay(maxOf(it, on)) }

        if (productChanged) {
            drop()
            if (!recordsPrice(productId, new.quantity)) return null
            if (record == null || !record.isOffer) return add(new.unitCents, day, storeId)
            // The wrong product was matched: the offer was still an offer.
            return prices.add(
                productId, storeId, priceAfterEdit(record), purchase.currency, LocalDate.ofEpochDay(day),
                true, offerEndOn(record, day), source = purchase.source,
            )
        }
        val eligible = recordsPrice(productId, new.quantity)
        if (quantityChanged && !eligible && recordsPrice(productId, old.quantity)) {
            drop()
            return null
        }
        if (record == null) return if (unitChanged && eligible) add(new.unitCents, day, storeId) else old.priceRecordId
        if (!storeChanged && !dayChanged && !unitChanged) return old.priceRecordId

        val cents = priceAfterEdit(record)
        val on = if (dayChanged) day else record.recordedOn
        // A record never changes store, and a shared one never changes at all: the old one goes (unless shared) and a
        // new one takes its place.
        if (storeChanged || shared) {
            drop()
            return prices.add(
                productId, if (storeChanged) storeId else record.storeId, cents, record.currency, LocalDate.ofEpochDay(on),
                record.isOffer, offerEndOn(record, on), record.packSize, record.source,
            )
        }
        prices.correct(record.id, cents, LocalDate.ofEpochDay(on), record.isOffer, offerEndOn(record, on))
        return record.id
    }

    private suspend fun learn(storeId: String, label: String, productId: String, now: Long) {
        val key = AliasMatcher.keyOf(label) ?: return
        val existing = aliases.find(storeId, key)
        when {
            existing == null -> aliases.upsert(ReceiptAliasEntity(time.newId(), storeId, key, productId, now, now, null))
            existing.productId != productId || existing.deletedAt != null ->
                aliases.upsert(existing.copy(productId = productId, deletedAt = null, updatedAt = now))
        }
    }

    // ---- ticked shopping lists --------------------------------------------------------------------------------

    /**
     * Records what was paid for one ticked list item. Idempotent per list item: ticking again updates the same line.
     * All lines of one list, store and day form one "shopping" purchase.
     */
    suspend fun recordShoppingLine(
        listId: String, storeId: String, itemId: String, productId: String,
        quantity: Int, unitCents: Long, date: LocalDate, currency: String,
        /** Real kg/litres of a weighed item ([unitCents] is then the price of one kg/l); the line quantity is this amount. */
        amount: Double? = null,
        /** What was paid for the line when known (a weighed item's till total); else unit price times quantity or amount. */
        paidCents: Long? = null,
    ) = db.withTransaction {
        val now = time.nowMillis()
        val day = date.toEpochDay()
        val purchase = purchases.findShopping(listId, storeId, day)
            ?: PurchaseEntity(time.newId(), storeId, day, 0, currency, "shopping", listId, null, now, now, null).also { purchases.upsert(it) }
        val existing = purchases.lineForItem(itemId)
        val adjustment = adjustmentOf(purchase.id)
        if (existing != null && existing.purchaseId != purchase.id && existing.deletedAt == null) {
            // Ticked on another day: that day's trip loses the line.
            val left = adjustmentOf(existing.purchaseId)
            purchases.upsertLine(existing.copy(deletedAt = now, updatedAt = now))
            recompute(existing.purchaseId, now, left)
        }
        val reuse = existing?.takeIf { it.purchaseId == purchase.id }
        purchases.upsertLine(
            PurchaseLineEntity(
                reuse?.id ?: time.newId(), purchase.id, productId, products.get(productId)?.name.orEmpty(),
                amount ?: quantity.toDouble(), unitCents,
                paidCents ?: if (amount != null) Math.round(unitCents * amount) else unitCents * quantity, null, itemId, reuse?.createdAt ?: now, now, null,
            ),
        )
        recompute(purchase.id, now, adjustment)
    }

    /**
     * A ticked item's quantity (a count, or the measured amount) changed: the shopping line keeps its unit price and
     * follows the new quantity. No line or the same quantity, no change.
     */
    suspend fun updateShoppingQuantity(itemId: String, quantity: Double) = db.withTransaction {
        val now = time.nowMillis()
        val line = purchases.lineForItem(itemId)?.takeIf { it.deletedAt == null } ?: return@withTransaction
        if (quantity <= 0 || quantity == line.quantity) return@withTransaction
        val adjustment = adjustmentOf(line.purchaseId)
        purchases.upsertLine(line.copy(quantity = quantity, lineCents = Math.round(line.unitCents * quantity), updatedAt = now))
        recompute(line.purchaseId, now, adjustment)
    }

    /** Unticking removes the line; a trip with no lines left disappears. */
    suspend fun removeShoppingLine(itemId: String) = db.withTransaction {
        val now = time.nowMillis()
        val line = purchases.lineForItem(itemId)?.takeIf { it.deletedAt == null } ?: return@withTransaction
        val adjustment = adjustmentOf(line.purchaseId)
        purchases.upsertLine(line.copy(deletedAt = now, updatedAt = now))
        recompute(line.purchaseId, now, adjustment)
    }

    /** How far a purchase's total is from the sum of its lines: not zero only when the total was edited by hand. */
    private suspend fun adjustmentOf(purchaseId: String): Long {
        val purchase = purchases.get(purchaseId)?.takeIf { it.deletedAt == null } ?: return 0
        val live = purchases.liveLines(purchaseId)
        return if (live.isEmpty()) 0 else purchase.totalCents - live.sumOf { it.lineCents }
    }

    private suspend fun recompute(purchaseId: String, now: Long, adjustment: Long) {
        val purchase = purchases.get(purchaseId) ?: return
        val live = purchases.liveLines(purchaseId)
        if (live.isEmpty()) purchases.softDelete(purchaseId, now)
        else purchases.upsert(purchase.copy(totalCents = (live.sumOf { it.lineCents } + adjustment).coerceAtLeast(0), updatedAt = now, deletedAt = null))
    }

    /** Deletes a purchase and its lines (price records made from it stay: they are real prices you saw). */
    suspend fun delete(id: String) = db.withTransaction {
        val now = time.nowMillis()
        purchases.softDeleteLinesOf(id, now)
        purchases.softDelete(id, now)
    }

    // ---- several purchases at once ----------------------------------------------------------------------------

    /**
     * Deletes purchases and their lines. With [deletePrices] the price records their lines stand on are deleted too,
     * except those a remaining purchase also stands on. Returns the ids deleted, so their photos can be removed.
     */
    suspend fun deleteAll(ids: Collection<String>, deletePrices: Boolean = false): List<String> = db.withTransaction {
        val now = time.nowMillis()
        val live = ids.distinct().mapNotNull { id -> purchases.get(id)?.takeIf { it.deletedAt == null } }
        // Found before deleting, checked after: only then do the remaining lines alone count as users of a record.
        val standing = if (!deletePrices) emptyList() else live.flatMap { purchase ->
            purchases.liveLines(purchase.id).mapNotNull { line -> recordOf(line, purchase)?.let { it to line } }
        }
        for (purchase in live) {
            purchases.softDeleteLinesOf(purchase.id, now)
            purchases.softDelete(purchase.id, now)
        }
        for ((record, line) in standing) if (!isShared(record, line)) prices.delete(record.id)
        live.map { it.id }
    }

    /** Moves purchases to one store; their price records follow as in [update]. */
    suspend fun setStore(ids: Collection<String>, storeId: String) = editEach(ids) { it.copy(storeId = storeId) }

    /** Gives purchases one date; their price records follow as in [update]. */
    suspend fun setDate(ids: Collection<String>, date: LocalDate) = editEach(ids) { it.copy(date = date) }

    private suspend fun editEach(ids: Collection<String>, change: (PurchaseDraft) -> PurchaseDraft) = db.withTransaction {
        for (id in ids.distinct()) {
            val purchase = purchases.get(id)?.takeIf { it.deletedAt == null } ?: continue
            // No lines in the draft: lines are untouched, only what follows from the store or date changes.
            val draft = PurchaseDraft(purchase.storeId, LocalDate.ofEpochDay(purchase.dateEpochDay), purchase.totalCents, emptyList())
            update(id, draft, change(draft))
        }
    }
}
