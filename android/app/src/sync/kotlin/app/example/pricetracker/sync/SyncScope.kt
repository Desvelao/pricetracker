package app.example.pricetracker.sync

import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import dev.synckit.android.inTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A kind of data the user can stop this phone syncing (Settings > Sync, "What this phone syncs"). */
enum class SyncGroup { PRODUCTS, STORES, LISTS, PURCHASES, PRODUCT_PHOTOS, RECEIPT_PHOTOS }

/**
 * What this phone syncs: the groups that are on. Device-local. Dependent data follows its parents: a price or a receipt
 * name needs its product and its store, a list item its list and its product, photos their product or purchase. A
 * paused type is neither sent ([OutboxDrain]) nor applied ([TableAdapter] parks it, see [Paused]); the server and other
 * phones keep what they had. Feeds, feed rules and the shared settings are not part of it.
 */
data class SyncScope(val on: Set<SyncGroup>) {
    operator fun contains(g: SyncGroup) = g in on

    fun syncs(type: String): Boolean = when (type) {
        "product", "barcode", "tag", "product_link" -> SyncGroup.PRODUCTS in on
        "store", "parser" -> SyncGroup.STORES in on
        "price", "alias" -> SyncGroup.PRODUCTS in on && SyncGroup.STORES in on
        "list" -> SyncGroup.LISTS in on
        "item" -> SyncGroup.LISTS in on && SyncGroup.PRODUCTS in on
        "purchase", "purchase_line" -> SyncGroup.PURCHASES in on
        else -> true
    }

    val productPhotos: Boolean get() = SyncGroup.PRODUCT_PHOTOS in on && SyncGroup.PRODUCTS in on
    val receiptPhotos: Boolean get() = SyncGroup.RECEIPT_PHOTOS in on && SyncGroup.PURCHASES in on

    fun with(group: SyncGroup, enabled: Boolean) = SyncScope(if (enabled) on + group else on - group)

    companion object {
        /** Everything but receipt photos (they hold card digits and loyalty numbers: opt-in). */
        val DEFAULT = SyncScope(SyncGroup.entries.toSet() - SyncGroup.RECEIPT_PHOTOS)
        /** Every type whose sync can be paused. */
        val TYPES = listOf("product", "barcode", "tag", "product_link", "store", "parser", "price", "alias", "list", "item", "purchase", "purchase_line")

        fun decode(text: String?): SyncScope? =
            text?.let { t -> SyncScope(t.split(',').mapNotNull { n -> SyncGroup.entries.firstOrNull { it.name == n } }.toSet()) }

        fun encode(scope: SyncScope): String = scope.on.map { it.name }.sorted().joinToString(",")
    }
}

/**
 * The phone's [SyncScope], kept in `pt_state` (`sync_scope`). It is read on first use, also from synckit's adapters
 * when a background sync starts the process, so it needs nothing but the database.
 */
@Singleton
class SyncScopeStore @Inject constructor(private val db: AppDatabase) {
    private val state = MutableStateFlow(SyncScope.DEFAULT)
    @Volatile private var loaded = false

    val flow: StateFlow<SyncScope> get() { current; return state.asStateFlow() }

    val current: SyncScope get() {
        if (!loaded) synchronized(this) {
            if (!loaded) runCatching { load() }.onSuccess { state.value = it; loaded = true }
        }
        return state.value
    }

    private fun load(): SyncScope {
        val sdb = db.openHelper.writableDatabase
        SyncScope.decode(SyncMeta.state(sdb, KEY))?.let { return it }
        // Before the switches there was only the receipt photos flag.
        return if (SyncMeta.flag(sdb, LEGACY_RECEIPTS)) SyncScope.DEFAULT.with(SyncGroup.RECEIPT_PHOTOS, true) else SyncScope.DEFAULT
    }

    /** Saves [scope] (the caller runs this on a database thread, inside its transaction when it has one). */
    fun save(scope: SyncScope) {
        val sdb = db.openHelper.writableDatabase
        SyncMeta.setState(sdb, KEY, SyncScope.encode(scope))
        SyncMeta.setState(sdb, LEGACY_RECEIPTS, null)
        state.value = scope
        loaded = true
    }

    /**
     * Turns [group] on or off. Off pauses it: nothing is sent, and what other phones send is parked ([Paused]); the
     * server keeps what it had. On catches up both ways: the parked records are applied (fields edited here meanwhile
     * are kept) and the whole table is queued, so the drain sends what changed here. Returns whether something now
     * syncs that did not (the caller then syncs).
     */
    suspend fun set(time: TimeSource, group: SyncGroup, on: Boolean): Boolean {
        val before = current
        val after = before.with(group, on)
        if (after == before) return false
        val sdb = db.openHelper.writableDatabase
        val resumed = SyncScope.TYPES.filter { after.syncs(it) && !before.syncs(it) }
        // This phone's rows of the parked records, read before the transaction (DAOs cannot run inside it).
        val parkedIds = withContext(Dispatchers.IO) { Paused.of(sdb, resumed).groupBy({ it.type }, { it.id }) }
        val locals = parkedIds.flatMap { (type, ids) ->
            SyncCodec.byType[type]?.load(db.sync(), ids).orEmpty().map { (id, payload) -> (type to id) to payload }
        }.toMap()
        withContext(Dispatchers.IO) {
            sdb.inTransaction {
                save(after)
                val adapters = SyncCodec.tables.associate { it.type to TableAdapter(it, time) { current } }
                Paused.replay(this, Paused.of(this, resumed), locals, adapters::get, Paused.maxTime(time.nowMillis()))
                for (type in resumed) {
                    val t = SyncCodec.byType[type] ?: continue
                    execSQL("INSERT INTO sync_outbox (tbl, rowId) SELECT ?, id FROM ${t.table}", arrayOf(t.type))
                }
                if (after.productPhotos && !before.productPhotos) {
                    execSQL("INSERT INTO sync_outbox (tbl, rowId) SELECT 'product', id FROM product WHERE photoUpdatedAt IS NOT NULL AND deletedAt IS NULL")
                }
                if (after.receiptPhotos && !before.receiptPhotos) {
                    execSQL("INSERT INTO sync_outbox (tbl, rowId) SELECT 'purchase', id FROM purchase WHERE photoUpdatedAt IS NOT NULL AND deletedAt IS NULL")
                }
            }
        }
        return resumed.isNotEmpty() || (after.productPhotos && !before.productPhotos) || (after.receiptPhotos && !before.receiptPhotos)
    }

    private companion object {
        const val KEY = "sync_scope"
        const val LEGACY_RECEIPTS = "sync_receipt_photos"
    }
}
