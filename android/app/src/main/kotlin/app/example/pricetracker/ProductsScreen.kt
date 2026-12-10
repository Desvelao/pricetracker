package app.example.pricetracker

import app.example.pricetracker.ui.rememberNameOrder
import app.example.pricetracker.ui.StoreRef
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.ui.GroupMenu
import app.example.pricetracker.ui.GroupHeader
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.data.repo.GroupKey
import java.util.Locale
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.PriceStatusMenu
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.ClearFiltersChip
import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.data.repo.sortOf
import app.example.pricetracker.data.repo.SortKey
import app.example.pricetracker.data.repo.SettingsRepository
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ProductBulkEditor
import app.example.pricetracker.data.repo.ProductMerger
import app.example.pricetracker.ui.unitLabel
import app.example.pricetracker.ui.FilterMenu
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.TagEditor
import kotlinx.coroutines.launch
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.domain.RemoteMatcher
import app.example.pricetracker.domain.Product
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.receipt.ReceiptSourceSheet
import app.example.pricetracker.ui.ProductPhoto
import app.example.pricetracker.ui.ReceiptIcon
import app.example.pricetracker.ui.ScanIcon
import app.example.pricetracker.ui.ageText
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** A followed feed's product, shown like one of this user's products (its price, unit price) for filtering. */
data class FeedRow(val remote: app.example.pricetracker.domain.RemoteProduct, val row: ProductRow)

data class FeedState(
    val rows: List<FeedRow>,
    val total: Int,
    val filters: ProductsFilters,
    /** Feed stores that price something, as (remote store id, name). */
    val stores: List<Pair<String, String>>,
    val categories: List<String>,
) {
    /** Filters other than the search (shared with Mine) and the sort. */
    val narrowed: Boolean get() = filters.storeFilter != null || filters.categoryFilter != null || filters.price != PriceStatus.ANY
}

data class ProductRow(
    val product: Product,
    val headline: CurrentPrice?,
    val storeName: String?,
    /** Percent change of the headline store's price against its price 30 days ago, or null when unknown. */
    val trendPercent: Int?,
    /** Price per kg / litre / unit of the headline price, when the pack size is known. */
    val unit: PriceResolver.UnitPrice?,
)

data class ProductsState(
    val snapshot: Snapshot,
    val rows: List<ProductRow>,
    /** Categories and tags in use, and the stores, in alphabetical order. */
    val categories: List<String>,
    val tags: List<String>,
    val stores: List<Pair<String, String>>,
    val filters: ProductsFilters,
    /** Product ids chosen for a bulk action; empty outside selection mode. */
    val selected: Set<String> = emptySet(),
    val selecting: Boolean = false,
    /** The user's own feeds (sync build), the feeds that hold products, and which feeds each product is in. */
    val feeds: List<app.example.pricetracker.domain.OwnFeed> = emptyList(),
    val feedsInUse: List<app.example.pricetracker.domain.OwnFeed> = emptyList(),
    val feedMarks: Map<String, List<app.example.pricetracker.domain.OwnFeed>> = emptyMap(),
)

@HiltViewModel
class ProductsViewModel @Inject constructor(
    book: PriceBook, catalog: CatalogRepository, private val merger: ProductMerger, private val bulk: ProductBulkEditor,
    private val settings: SettingsRepository, private val gate: SyncGate,
    private val feedImport: app.example.pricetracker.data.repo.FeedImport,
) : ViewModel() {
    /** Signed in to a sync server (sync build): followed feeds and pull to refresh are offered. */
    val signedIn = gate.active.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val syncing = gate.syncing.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    fun refresh() = gate.requestSync()

    /** Showing the products of followed feeds instead of this user's own. */
    val feedsMode = MutableStateFlow(false)

    /** The Feeds view's own filters (store, price, category, sort); the search box is shared with Mine. */
    private val feedFilters = MutableStateFlow(ProductsFilters())
    fun setFeedStore(id: String?) { feedFilters.value = feedFilters.value.copy(storeFilter = id) }
    fun setFeedCategory(c: String?) { feedFilters.value = feedFilters.value.copy(categoryFilter = c) }
    fun setFeedPrice(p: PriceStatus) { feedFilters.value = feedFilters.value.copy(price = p) }
    fun setFeedSort(s: ProductSort) { feedFilters.value = feedFilters.value.copy(sort = s) }
    fun clearFeedFilters() { feedFilters.value = ProductsFilters(sort = feedFilters.value.sort) }

    /** Followed feeds' products as rows (their cheapest current price, or the chosen store's), filtered like Mine. */
    // Lazy: it reads [filters] and [locale], declared further down.
    val feedState by lazy { combine(book.snapshot, filters, feedFilters, locale) { snap, mine, chosen, loc ->
        val f = chosen.copy(query = mine.query)
        val names = nameOrder(loc)
        val current = RemoteMatcher.currentByRemoteProduct(snap.remote, snap.today)
        val all = snap.remote.products.map { r ->
            val product = Product(
                r.id, r.name, brand = r.brand, packSize = r.packSize, packUnit = r.packUnit, pricedPerUnit = r.pricedPerUnit,
                category = r.category, barcodes = r.barcodes,
            )
            val list = current[r.id].orEmpty()
            val head = if (f.storeFilter != null) list.firstOrNull { it.storeId == f.storeFilter } else list.firstOrNull()
            FeedRow(r, ProductRow(product, head, head?.let { snap.storeName(it.storeId) }, null, head?.let { PriceResolver.unitPrice(it, product) }))
        }
        val shown = filterProducts(all.map { it.row }, f, names).map { it.product.id }
        val byId = all.associateBy { it.remote.id }
        FeedState(
            rows = shown.mapNotNull { byId[it] }, total = all.size, filters = f,
            stores = current.values.flatten().map { it.storeId }.distinct()
                .map { it to (snap.remoteStoreById[it]?.name ?: "") }.sortedWith { a, b -> names.compare(a.second, b.second) },
            categories = snap.remote.products.mapNotNull { it.category }.distinct().sortedWith(names),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null) }

    /** Copies a feed product into this user's products, linked (its prices count). */
    fun addFromFeed(remote: app.example.pricetracker.domain.RemoteProduct, onAdded: (String) -> Unit) {
        viewModelScope.launch { onAdded(feedImport.addFromFeed(remote)) }
    }
    fun linkFeed(localProductId: String, remote: app.example.pricetracker.domain.RemoteProduct) {
        viewModelScope.launch { feedImport.link(localProductId, remote) }
    }
    private val locale = MutableStateFlow(Locale.ROOT)
    fun setLocale(l: Locale) { locale.value = l }
    /** Every tag in use, for the suggestions in the bulk tag dialog. */
    val knownTags = catalog.observeAllTags().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Pairs of products sharing a barcode (after a sync brought in another device's copy of the same item). */
    val duplicates = catalog.observeDuplicates().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Merges [dropId] into [keepId]. */
    fun merge(keepId: String, dropId: String) { viewModelScope.launch { merger.merge(keepId, dropId) } }

    private val filters = MutableStateFlow(ProductsFilters())
    private val selection = MutableStateFlow<Set<String>?>(null)

    fun startSelecting(id: String) { selection.value = setOf(id) }
    fun toggleSelected(id: String) {
        val now = selection.value.orEmpty()
        selection.value = if (id in now) now - id else now + id
    }
    fun selectAll(ids: Collection<String>) { selection.value = ids.toSet() }
    fun stopSelecting() { selection.value = null }

    private fun selectedIds(): Set<String> = state.value?.selected.orEmpty()

    fun editTags(add: List<String>, remove: List<String>) {
        val ids = selectedIds()
        viewModelScope.launch { bulk.editTags(ids, add, remove); selection.value = null }
    }
    fun applyCategory(category: String?) {
        val ids = selectedIds()
        viewModelScope.launch { bulk.setCategory(ids, category); selection.value = null }
    }
    fun deleteSelected() {
        val ids = selectedIds()
        viewModelScope.launch { bulk.delete(ids); selection.value = null }
    }
    suspend fun affectedRecords(): Int = bulk.affectedRecords(selectedIds())

    fun setQuery(v: String) = filters.update { it.copy(query = v) }
    fun setStore(id: String?) = filters.update { it.copy(storeFilter = id) }
    fun setCategory(c: String?) = filters.update { it.copy(categoryFilter = c) }
    fun setTag(t: String?) = filters.update { it.copy(tagFilter = t) }
    fun setFeed(id: String?) = filters.update { it.copy(feedFilter = id) }
    /** Adds the selected products to a feed or removes them (product rules; a store or "all" rule still keeps a product in). */
    fun setSelectedInFeed(feedId: String, on: Boolean) {
        val ids = selectedIds()
        viewModelScope.launch { gate.setProductsInFeed(feedId, ids, on); selection.value = null }
    }
    fun setFavouritesOnly(on: Boolean) = filters.update { it.copy(favouritesOnly = on) }
    fun setPrice(p: PriceStatus) = filters.update { it.copy(price = p) }
    fun setSort(s: ProductSort) { viewModelScope.launch { settings.setSort(SortKey.PRODUCTS, s) } }
    fun clearFilters() { filters.value = ProductsFilters() }
    fun setGroup(mode: GroupMode) { viewModelScope.launch { settings.setGroup(GroupKey.PRODUCTS, mode) } }

    private fun MutableStateFlow<ProductsFilters>.update(block: (ProductsFilters) -> ProductsFilters) { value = block(value) }

    val state = combine(book.snapshot, filters, selection, locale, gate.feedSetup) { snap, chosen, sel, loc, feedSetup ->
        val marks = app.example.pricetracker.domain.FeedMembership.byProduct(feedSetup, snap.ownStoresByProduct)
        // A feed filter whose feed is gone is ignored (the feed was deleted on another phone).
        val feedFilter = chosen.feedFilter?.takeIf { id -> feedSetup.feeds.any { it.id == id } }
        val f = chosen.copy(sort = snap.settings.sortOf(SortKey.PRODUCTS, ProductSort.NAME), feedFilter = feedFilter)
        val all = snap.products.map { p ->
            val head = if (f.storeFilter != null) snap.currentByProduct[p.id].orEmpty().firstOrNull { it.storeId == f.storeFilter } else snap.headline(p.id)
            ProductRow(p, head, head?.let { snap.storeName(it.storeId) }, head?.let { trend(snap, p.id, it, 30) }, head?.let { PriceResolver.unitPrice(it, p) })
        }
        val names = nameOrder(loc)
        val inFeed = feedFilter?.let { id -> marks.filterValues { list -> list.any { it.id == id } }.keys }
        val rows = filterProducts(all, f, names, inFeed)
        // A bulk action only reaches rows on screen: one hidden by a filter is kept selected but not acted on.
        val visible = rows.mapTo(HashSet()) { it.product.id }
        ProductsState(
            snap, rows, snap.products.mapNotNull { it.category }.distinct().sortedWith(names), snap.allTags.sortedWith(names),
            snap.stores.map { it.id to it.name }.sortedWith { a, b -> names.compare(a.second, b.second) }, f,
            selected = sel.orEmpty().filter { it in visible }.toSet(), selecting = sel != null,
            feeds = feedSetup.feeds, feedsInUse = feedSetup.feeds.filter { feed -> marks.values.any { list -> list.any { it.id == feed.id } } },
            feedMarks = marks,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private fun trend(snap: Snapshot, productId: String, head: CurrentPrice, days: Long): Int? {
        val cutoff = snap.today.minusDays(days)
        val old = snap.recordsByProduct[productId].orEmpty()
            .filter { it.storeId == head.storeId && !it.recordedOn.isAfter(cutoff) && !it.isOffer }
            .maxByOrNull { it.recordedOn } ?: return null
        if (old.cents == 0L) return null
        return (((head.cents - old.cents) * 100.0) / old.cents).roundToInt()
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ProductsScreen(
    onOpenProduct: (String) -> Unit,
    onAddProduct: () -> Unit,
    onAddPrice: (String) -> Unit,
    onScan: () -> Unit,
    onOpenStale: () -> Unit,
    onReceiptStarted: () -> Unit,
    onImportText: () -> Unit,
    onOpenFeeds: () -> Unit = {},
    vm: ProductsViewModel = hiltViewModel(),
) {
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    val feedsMode by vm.feedsMode.collectAsStateWithLifecycle()
    var receiptSheet by remember { mutableStateOf(false) }
    val state by vm.state.collectAsStateWithLifecycle()
    val s = state ?: return
    val f = s.filters
    val money = rememberMoney(s.snapshot.settings.currency)
    val colors = LocalPriceColors.current
    val staleCount = s.snapshot.staleEntries.size
    val duplicates by vm.duplicates.collectAsStateWithLifecycle()
    var reviewDuplicates by remember { mutableStateOf(false) }
    var bulkDialog by remember { mutableStateOf<String?>(null) } // "tags", "category", "feeds" or "delete"
    val locale = currentLocale()
    androidx.compose.runtime.LaunchedEffect(locale) { vm.setLocale(locale) }
    androidx.activity.compose.BackHandler(enabled = s.selecting) { vm.stopSelecting() }
    val order = rememberNameOrder()
    val mode = s.snapshot.settings.groupOf(GroupKey.PRODUCTS)
    val groups = groupedBy(
        mode, s.rows, category = { it.product.category }, tags = { it.product.tags }, order = order, onlyTag = f.tagFilter,
        // The store of the price the row shows.
        store = { row -> row.headline?.let { StoreRef(it.storeId, row.storeName ?: "") } },
    )
    if (reviewDuplicates) {
        if (duplicates.isEmpty()) reviewDuplicates = false
        AlertDialog(
            onDismissRequest = { reviewDuplicates = false }, title = { Text(stringResource(R.string.duplicates_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    duplicates.forEach { d ->
                        val a = s.snapshot.productById[d.productA]
                        val b = s.snapshot.productById[d.productB]
                        if (a != null && b != null) {
                            // Keep the product with more price records (it holds more history); a tie keeps the first.
                            val aCount = s.snapshot.recordsByProduct[a.id].orEmpty().size
                            val bCount = s.snapshot.recordsByProduct[b.id].orEmpty().size
                            val (keep, drop) = if (bCount > aCount) b to a else a to b
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${a.name} / ${b.name}", style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.duplicates_reason, d.sharedCodes.joinToString()), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { vm.merge(keep.id, drop.id) }) { Text(stringResource(R.string.duplicates_keep, keep.name)) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { reviewDuplicates = false }) { Text(stringResource(R.string.duplicates_close)) } },
        )
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (s.selecting) {
                // Four buttons fit one row at the normal font size; at a large one Feeds moves to a second row.
                val feedsOwnRow = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
                val none = s.selected.isEmpty()
                val tight = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                // One line at the normal size; a large font may wrap a label rather than cut it.
                val lines = if (feedsOwnRow) Int.MAX_VALUE else 1
                val feedsButton: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
                    OutlinedButton(onClick = { bulkDialog = "feeds" }, enabled = !none, modifier = Modifier.weight(1f), contentPadding = tight) {
                        Text(stringResource(R.string.feeds_short), maxLines = 1)
                    }
                }
                SelectionBar(
                    count = s.selected.size, onClose = vm::stopSelecting, onSelectAll = { vm.selectAll(s.rows.map { it.product.id }) },
                    windowInsets = WindowInsets(0),
                    moreActions = if (feedsOwnRow && s.feeds.isNotEmpty()) feedsButton else null,
                ) {
                    OutlinedButton(onClick = { bulkDialog = "tags" }, enabled = !none, modifier = Modifier.weight(1f), contentPadding = tight) { Text(stringResource(R.string.tags), maxLines = lines) }
                    OutlinedButton(onClick = { bulkDialog = "category" }, enabled = !none, modifier = Modifier.weight(1f), contentPadding = tight) { Text(stringResource(R.string.category), maxLines = lines) }
                    if (!feedsOwnRow && s.feeds.isNotEmpty()) feedsButton()
                    OutlinedButton(
                        onClick = { bulkDialog = "delete" }, enabled = !none, modifier = Modifier.weight(1f),
                        contentPadding = tight,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.delete), maxLines = lines) }
                }
            } else androidx.compose.foundation.layout.FlowRow(
                // At large font sizes the buttons drop under the title instead of squeezing it into "Produ-cts".
                Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp),
                verticalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.tab_products), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f), softWrap = false)
                SyncStatusAction()
                androidx.compose.material3.TextButton(onClick = onImportText) { Text(stringResource(R.string.import_text)) }
                FilledTonalButton(onClick = { receiptSheet = true }) {
                    Icon(ReceiptIcon, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.receipt), Modifier.padding(start = 8.dp))
                }
            }
            ListSearchField(
                f.query, vm::setQuery, stringResource(R.string.search_products), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                trailing = { IconButton(onClick = onScan) { Icon(ScanIcon, contentDescription = stringResource(R.string.scan_barcode), tint = MaterialTheme.colorScheme.primary) } },
            )
            if (signedIn && !s.selecting) FeedsModeRow(feedsMode, s.snapshot.remote.products.size) { vm.feedsMode.value = it }
            if (signedIn && feedsMode && !s.selecting) {
                val feed by vm.feedState.collectAsStateWithLifecycle()
                val fs = feed
                if (fs != null) {
                    val ff = fs.filters
                    // The same filters as Mine, less favourites and tags (feed products have neither).
                    androidx.compose.foundation.layout.Row(
                        Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (fs.narrowed) ClearFiltersChip(vm::clearFeedFilters)
                        if (fs.stores.isNotEmpty()) FilterMenu(
                            label = ff.storeFilter?.let { id -> fs.stores.firstOrNull { it.first == id }?.second } ?: stringResource(R.string.filter_store_any),
                            selected = ff.storeFilter != null,
                            options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + fs.stores,
                            current = ff.storeFilter, onPick = vm::setFeedStore,
                        )
                        PriceStatusMenu(ff.price, PriceStatus.entries, vm::setFeedPrice)
                        if (fs.categories.isNotEmpty()) FilterMenu(
                            label = ff.categoryFilter ?: stringResource(R.string.filter_category_any),
                            selected = ff.categoryFilter != null,
                            options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + fs.categories.map { it to it },
                            current = ff.categoryFilter, onPick = vm::setFeedCategory,
                        )
                        FilterMenu(
                            label = stringResource(R.string.sort_prefix, stringResource(sortLabel(ff.sort))),
                            selected = false,
                            // No price-rise sort: feed prices have no 30-day trend here.
                            options = ProductSort.entries.filter { it != ProductSort.PRICE_RISE }.map { it to stringResource(sortLabel(it)) },
                            current = ff.sort, onPick = vm::setFeedSort,
                        )
                    }
                    RefreshBox(enabled = true, refreshing = syncing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
                        FeedProductsList(
                            snapshot = s.snapshot, rows = fs.rows, total = fs.total, money = money,
                            onOpenProduct = onOpenProduct, onOpenFeeds = onOpenFeeds,
                            onAdd = { r -> vm.addFromFeed(r, onOpenProduct) }, onLink = vm::linkFeed,
                        )
                    }
                }
            } else {
            // One scrolling row instead of a wrapped block: the filters no longer take half of the first screen.
            androidx.compose.foundation.layout.Row(
                Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // First in the row, so it is on screen without scrolling.
                if (f.isActive) ClearFiltersChip(vm::clearFilters)
                FilterChip(
                    selected = f.favouritesOnly, onClick = { vm.setFavouritesOnly(!f.favouritesOnly) },
                    label = { Text(stringResource(R.string.filter_favourites)) },
                    leadingIcon = { Text("★", Modifier.clearAndSetSemantics { }) },
                )
                FilterMenu(
                    label = f.storeFilter?.let { s.snapshot.storeById[it]?.name } ?: stringResource(R.string.filter_store_any),
                    selected = f.storeFilter != null,
                    options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + s.stores,
                    current = f.storeFilter, onPick = vm::setStore,
                )
                PriceStatusMenu(f.price, PriceStatus.entries, vm::setPrice)
                if (s.tags.isNotEmpty()) FilterMenu(
                    label = f.tagFilter?.let { stringResource(R.string.filter_tag_value, it) } ?: stringResource(R.string.filter_tag_any),
                    selected = f.tagFilter != null,
                    options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + s.tags.map { it to it },
                    current = f.tagFilter, onPick = vm::setTag,
                )
                if (s.feedsInUse.isNotEmpty()) FilterMenu(
                    label = f.feedFilter?.let { id -> s.feeds.firstOrNull { it.id == id }?.name }?.let { stringResource(R.string.filter_feed_value, it) }
                        ?: stringResource(R.string.filter_feed_any),
                    selected = f.feedFilter != null,
                    options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + s.feedsInUse.map { it.id to it.name },
                    current = f.feedFilter, onPick = vm::setFeed,
                )
                if (s.categories.isNotEmpty()) FilterMenu(
                    label = f.categoryFilter ?: stringResource(R.string.filter_category_any),
                    selected = f.categoryFilter != null,
                    options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + s.categories.map { it to it },
                    current = f.categoryFilter, onPick = vm::setCategory,
                )
                FilterMenu(
                    label = stringResource(R.string.sort_prefix, stringResource(sortLabel(f.sort))),
                    selected = false,
                    options = ProductSort.entries.map { it to stringResource(sortLabel(it)) },
                    current = f.sort, onPick = vm::setSort,
                )
                GroupMenu(mode, GroupMode.entries, vm::setGroup)
            }
            if (staleCount > 0) {
                Card(
                    onClick = onOpenStale,
                    colors = CardDefaults.cardColors(containerColor = colors.warningContainer, contentColor = colors.onWarningContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(pluralStringResource(R.plurals.stale_banner, staleCount, staleCount), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.review_action), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (duplicates.isNotEmpty()) {
                Card(
                    onClick = { reviewDuplicates = true },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(pluralStringResource(R.plurals.duplicates_banner, duplicates.size, duplicates.size), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.duplicates_review), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (s.rows.isEmpty()) {
                Text(
                    stringResource(if (s.snapshot.products.isEmpty()) R.string.products_empty else R.string.no_matches),
                    modifier = Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            RefreshBox(enabled = signedIn, refreshing = syncing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                groups.forEach { group ->
                    if (mode != GroupMode.NONE && group.items.isNotEmpty()) item(key = "header-${group.key}") { GroupHeader(group) }
                    // A product with several tags shows in each tag group, so the key includes the group.
                    items(group.items, key = { "${group.key}/${it.product.id}" }) { row ->
                        val id = row.product.id
                        ProductRowCard(
                            row, s.snapshot, money, showTrend = f.sort == ProductSort.PRICE_RISE, selecting = s.selecting, picked = id in s.selected,
                            feeds = s.feedMarks[id].orEmpty(),
                            onClick = { if (s.selecting) vm.toggleSelected(id) else onOpenProduct(id) },
                            onLongClick = { if (s.selecting) vm.toggleSelected(id) else vm.startSelecting(id) },
                            onQuickAdd = { onAddPrice(id) },
                            // Rows glide to their new place when a price changes the order, instead of jumping.
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
            } // RefreshBox
            } // own products
        }
        if (receiptSheet) ReceiptSourceSheet(onDismiss = { receiptSheet = false }, onStarted = { receiptSheet = false; onReceiptStarted() })
        if (!s.selecting) ExtendedFloatingActionButton(
            onClick = onAddProduct,
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text(stringResource(R.string.add_product)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
        val n = s.selected.size
        when (bulkDialog) {
            "tags" -> BulkTagsDialog(
                count = n, onSelection = s.snapshot.products.filter { it.id in s.selected }.flatMap { it.tags }.distinct().sorted(),
                known = vm.knownTags.collectAsStateWithLifecycle().value, onDismiss = { bulkDialog = null },
                onApply = { add, remove -> bulkDialog = null; vm.editTags(add, remove) },
            )
            "category" -> BulkCategoryDialog(
                count = n, known = s.categories, onDismiss = { bulkDialog = null },
                onApply = { bulkDialog = null; vm.applyCategory(it) },
            )
            "feeds" -> BulkFeedDialog(
                count = n, feeds = s.feeds, onDismiss = { bulkDialog = null },
                onApply = { feedId, add -> bulkDialog = null; vm.setSelectedInFeed(feedId, add) },
            )
            "delete" -> {
                var affected by remember { mutableStateOf(0) }
                LaunchedEffect(Unit) { affected = vm.affectedRecords() }
                AlertDialog(
                    onDismissRequest = { bulkDialog = null },
                    title = { Text(pluralStringResource(R.plurals.bulk_delete_products_title, n, n)) },
                    text = {
                        Text(
                            (if (affected > 0) pluralStringResource(R.plurals.delete_affects_records, affected, affected) + " " else "") +
                                stringResource(R.string.bulk_delete_products_hint),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = { bulkDialog = null; vm.deleteSelected() }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = { TextButton(onClick = { bulkDialog = null }) { Text(stringResource(R.string.cancel)) } },
                )
            }
        }
    }
}

private fun sortLabel(s: ProductSort) = when (s) {
    ProductSort.NAME -> R.string.sort_name
    ProductSort.CHEAPEST -> R.string.sort_cheapest
    ProductSort.UNIT_PRICE -> R.string.sort_unit_price
    ProductSort.PRICE_RISE -> R.string.sort_price_rise
    ProductSort.RECENT -> R.string.sort_recent
}

@Composable
private fun BulkTagsDialog(
    count: Int, onSelection: List<String>, known: List<String>, onDismiss: () -> Unit, onApply: (add: List<String>, remove: List<String>) -> Unit,
) {
    var removing by remember { mutableStateOf(false) }
    val toAdd = remember { mutableStateListOf<String>() }
    val toRemove = remember { mutableStateListOf<String>() }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(pluralStringResource(R.plurals.bulk_tags_title, count, count)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !removing, onClick = { removing = false }, label = { Text(stringResource(R.string.bulk_tags_add)) })
                    FilterChip(selected = removing, onClick = { removing = true }, label = { Text(stringResource(R.string.bulk_tags_remove)) })
                }
                if (!removing) {
                    TagEditor(toAdd, known)
                    Text(stringResource(R.string.bulk_tags_add_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (onSelection.isEmpty()) {
                    Text(stringResource(R.string.bulk_tags_none_to_remove), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        onSelection.forEach { tag ->
                            FilterChip(
                                selected = tag in toRemove, label = { Text(tag) },
                                onClick = { if (tag in toRemove) toRemove.remove(tag) else toRemove.add(tag) },
                            )
                        }
                    }
                    Text(stringResource(R.string.bulk_tags_remove_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            val list = if (removing) toRemove else toAdd
            TextButton(onClick = { if (removing) onApply(emptyList(), toRemove.toList()) else onApply(toAdd.toList(), emptyList()) }, enabled = list.isNotEmpty()) {
                Text(stringResource(R.string.apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun BulkCategoryDialog(count: Int, known: List<String>, onDismiss: () -> Unit, onApply: (String?) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(pluralStringResource(R.plurals.bulk_category_title, count, count)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(stringResource(R.string.category)) }, modifier = Modifier.fillMaxWidth())
                if (known.isNotEmpty()) androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    known.forEach { c -> androidx.compose.material3.SuggestionChip(onClick = { text = c }, label = { Text(c) }) }
                }
                Text(stringResource(R.string.bulk_category_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onApply(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.apply)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { onApply(null) }) { Text(stringResource(R.string.clear_category), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ProductRowCard(
    row: ProductRow, snap: Snapshot, money: (Long) -> String, selecting: Boolean, picked: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, onQuickAdd: () -> Unit, modifier: Modifier = Modifier,
    /** Show the price change even when there is a unit price (the list is sorted by it). */
    showTrend: Boolean = false,
    /** The user's feeds this product is shared in (sync build). */
    feeds: List<app.example.pricetracker.domain.OwnFeed> = emptyList(),
) {
    val colors = LocalPriceColors.current
    Card(
        modifier = modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = stringResource(R.string.select_item)),
        colors = CardDefaults.cardColors(containerColor = if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer),
        border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(Modifier.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selecting) Checkbox(checked = picked, onCheckedChange = { onClick() })
            ProductPhoto(row.product, Modifier.size(52.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row.product.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                    if (row.product.favourite) {
                        val fav = stringResource(R.string.favourite)
                        Text(" ★", color = colors.warning, modifier = Modifier.semantics { contentDescription = fav })
                    }
                    FeedMark(feeds, Modifier.padding(start = 6.dp))
                }
                val head = row.headline
                if (head == null) {
                    Text(stringResource(R.string.no_price_yet), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    val parts = buildList {
                        add(row.storeName ?: "")
                        add(ageText(head.recordedOn, snap.today))
                        if (head.stale) add(stringResource(R.string.stale))
                        if (head.isOffer) add(stringResource(R.string.offer))
                    }.joinToString(" · ")
                    Text(parts, style = MaterialTheme.typography.bodySmall, color = if (head.stale) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            row.headline?.let { head ->
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        if (row.product.pricedPerUnit) stringResource(R.string.unit_price, money(head.cents), unitLabel(row.product.packUnit)) else money(head.cents),
                        style = MaterialTheme.typography.titleMedium, color = colors.cheapest,
                    )
                    row.unit?.takeIf { !row.product.pricedPerUnit && !(showTrend && row.trendPercent != null) }?.let { u ->
                        Text(stringResource(R.string.unit_price, money(u.cents), u.perUnit), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } ?: row.trendPercent?.let { pct ->
                        Text(
                            when { pct > 0 -> stringResource(R.string.trend_up, pct); pct < 0 -> stringResource(R.string.trend_down, -pct); else -> stringResource(R.string.trend_flat) },
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (!selecting) FilledTonalIconButton(onClick = onQuickAdd) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.quick_add_price_for, row.product.name))
            }
        }
    }
}
