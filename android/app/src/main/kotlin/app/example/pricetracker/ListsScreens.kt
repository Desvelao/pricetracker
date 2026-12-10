package app.example.pricetracker

import app.example.pricetracker.ui.SEARCH_ITEM_KEY
import java.util.Locale
import app.example.pricetracker.ui.rememberNameOrder
import app.example.pricetracker.ui.ClearFiltersChip
import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.domain.TextSearch
import app.example.pricetracker.data.repo.sortOf
import app.example.pricetracker.data.repo.SortKey
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.first
import app.example.pricetracker.ui.afterTripLabel
import app.example.pricetracker.data.repo.AfterTrip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ListEntry
import app.example.pricetracker.data.repo.ListInfo
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.data.repo.active
import app.example.pricetracker.domain.LimitedPlan
import app.example.pricetracker.domain.ListCalculator
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import app.example.pricetracker.domain.ListLine
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.ui.FilterMenu
import app.example.pricetracker.ui.GroupHeader
import app.example.pricetracker.ui.GroupMenu
import app.example.pricetracker.ui.StoreRef
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.data.repo.GroupMode
import kotlinx.coroutines.flow.MutableStateFlow
import app.example.pricetracker.domain.ListResult
import app.example.pricetracker.domain.Product
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.ui.AmountDialog
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.formatAmount
import app.example.pricetracker.ui.unitLabel
import app.example.pricetracker.ui.shareText
import app.example.pricetracker.domain.ListShareFormat
import app.example.pricetracker.domain.ShareText
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// ---- Lists tab ---------------------------------------------------------------------------------------------

/** [household]: the name of the household the list is shared in (sync build), else null. */
data class ListRow(val info: ListInfo, val result: ListResult, val household: String? = null)
/** [rows] is every list; [shown] is what the search and sort leave. */
data class ListsState(val snapshot: Snapshot, val rows: List<ListRow>, val shown: List<ListRow>, val filters: ListsFilters)

@HiltViewModel
class ListsViewModel @Inject constructor(
    book: PriceBook, private val lists: ListRepository, private val settings: SettingsRepository, private val gate: SyncGate,
) : ViewModel() {
    /** Pull to refresh while signed in to a sync server (sync build). */
    val signedIn = gate.active.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val syncing = gate.syncing.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    fun refresh() = gate.requestSync()
    private val filters = MutableStateFlow(ListsFilters())
    fun setQuery(q: String) { filters.value = filters.value.copy(query = q) }
    fun setSort(s: ListSort) { viewModelScope.launch { settings.setSort(SortKey.LISTS, s) } }
    fun clearFilters() { filters.value = ListsFilters() }
    private val locale = MutableStateFlow(Locale.ROOT)
    fun setLocale(l: Locale) { locale.value = l }

    val state = combine(book.snapshot, lists.observeLists(), lists.observeAllEntries(), filters, combine(locale, gate.listHouseholds, ::Pair)) { snap, infos, entries, chosen, (loc, households) ->
        val f = chosen.copy(sort = snap.settings.sortOf(SortKey.LISTS, ListSort.NAME))
        val rows = infos.map { info ->
            ListRow(
                info, ListCalculator.calculate(entries[info.id].orEmpty().active().map { it.item }, snap.currentByProduct, snap.stores, snap.products.associate { it.id to it.category }),
                households[info.id],
            )
        }
        ListsState(snap, rows, filterLists(rows, f, nameOrder(loc)), f)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun create(name: String, onDone: (String) -> Unit) {
        viewModelScope.launch { onDone(lists.create(name)) }
    }
    fun duplicate(id: String, copySuffix: String) { viewModelScope.launch { lists.duplicate(id, copySuffix) } }
    fun delete(id: String) { viewModelScope.launch { lists.delete(id) } }
}

/** "Shared with <household>" under a shared list's name. */
@Composable
private fun SharedLabel(household: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Icon(Icons.Filled.Share, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(R.string.list_shared_with, household), Modifier.padding(start = 4.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
fun ListsScreen(onOpenList: (String) -> Unit, vm: ListsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    val s = state ?: return
    val money = rememberMoney(s.snapshot.settings.currency)
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<ListInfo?>(null) }
    val locale = currentLocale()
    LaunchedEffect(locale) { vm.setLocale(locale) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tab_lists), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                SyncStatusAction()
            }
            if (s.rows.isEmpty()) Text(stringResource(R.string.lists_empty), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                ListSearchField(s.filters.query, vm::setQuery, stringResource(R.string.search_lists), Modifier.padding(horizontal = 16.dp))
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterMenu(
                        label = stringResource(R.string.sort_prefix, stringResource(listSortLabel(s.filters.sort))), selected = false,
                        options = ListSort.entries.map { it to stringResource(listSortLabel(it)) }, current = s.filters.sort, onPick = vm::setSort,
                    )
                    if (s.filters.isActive) ClearFiltersChip(vm::clearFilters)
                }
                if (s.shown.isEmpty()) Text(stringResource(R.string.lists_no_matches), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            RefreshBox(enabled = signedIn, refreshing = syncing, onRefresh = vm::refresh, modifier = Modifier.weight(1f)) {
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(s.shown, key = { it.info.id }) { row ->
                    var menu by remember { mutableStateOf(false) }
                    val copySuffix = stringResource(R.string.list_copy_suffix)
                    Card(onClick = { onOpenList(row.info.id) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(row.info.name, style = MaterialTheme.typography.titleMedium)
                                row.household?.let { SharedLabel(it) }
                                val parts = buildList {
                                    add(pluralStringResource(R.plurals.items_count, row.info.itemCount, row.info.itemCount))
                                    if (row.info.afterTrip(s.snapshot.settings.defaultAfterTrip) == AfterTrip.KEEP) add(stringResource(R.string.after_trip_keep))
                                    if (row.info.itemCount > row.result.unpricedProductIds.size) add(stringResource(R.string.estimated_total, money(row.result.bestSplitCents)))
                                    if (row.result.unpricedProductIds.isNotEmpty()) add(pluralStringResource(R.plurals.unpriced_count, row.result.unpricedProductIds.size, row.result.unpricedProductIds.size))
                                }
                                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.list_actions)) }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.duplicate)) }, onClick = { menu = false; vm.duplicate(row.info.id, copySuffix) })
                                    DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = { menu = false; deleting = row.info })
                                }
                            }
                        }
                    }
                }
            }
            } // RefreshBox
        }
        ExtendedFloatingActionButton(onClick = { creating = true }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.add_list)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp))
    }
    if (creating) NameDialog(stringResource(R.string.add_list), { creating = false }) { name -> creating = false; vm.create(name, onOpenList) }
    deleting?.let { info ->
        AlertDialog(
            onDismissRequest = { deleting = null }, title = { Text(stringResource(R.string.delete_list_title, info.name)) },
            confirmButton = { TextButton(onClick = { vm.delete(info.id); deleting = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun listSortLabel(s: ListSort) = when (s) {
    ListSort.NAME -> R.string.sort_name
    ListSort.TOTAL -> R.string.sort_total
    ListSort.ITEMS -> R.string.sort_items
    ListSort.NEWEST -> R.string.sort_newest
}

// ---- List detail -------------------------------------------------------------------------------------------

/** Which entries the list shows. Display only: totals, plans and shopping mode always use the whole list. */
enum class ListStatus { ALL, INCLUDED, SKIPPED, UNPRICED }

data class ListFilters(
    val query: String = "",
    val category: String? = null,
    val tag: String? = null,
    val status: ListStatus = ListStatus.ALL,
    /** Only the entries that are cheapest at this store. */
    val storeId: String? = null,
) {
    val isActive: Boolean get() = query.isNotBlank() || category != null || tag != null || status != ListStatus.ALL || storeId != null

    /** [line] is null for a skipped entry; its [ListLine.storeId] is null when no store prices the item. */
    fun matches(entry: ListEntry, line: ListLine?, product: Product?): Boolean {
        if (query.isNotBlank() && (product == null || !TextSearch.matches(query, product))) return false
        if (storeId != null && line?.storeId != storeId) return false
        if (category != null && product?.category != category) return false
        if (tag != null && product?.tags?.contains(tag) != true) return false
        return when (status) {
            ListStatus.ALL -> true
            ListStatus.INCLUDED -> !entry.disabled
            ListStatus.SKIPPED -> entry.disabled
            ListStatus.UNPRICED -> !entry.disabled && line?.storeId == null
        }
    }
}

/** The order of a list's items; [ADDED] is the order they were put on the list. */
enum class ListItemSort { ADDED, NAME, LINE_TOTAL }

/** Sorts the shown entries; entries without a price go last when sorting by line total. */
fun sortEntries(
    rows: List<Pair<ListEntry, ListLine?>>, sort: ListItemSort, name: (ListEntry) -> String, names: Comparator<String> = nameOrder(),
): List<Pair<ListEntry, ListLine?>> {
    val byName = Comparator<Pair<ListEntry, ListLine?>> { a, b -> names.compare(name(a.first), name(b.first)) }
    return when (sort) {
        ListItemSort.ADDED -> rows
        ListItemSort.NAME -> rows.sortedWith(byName)
        ListItemSort.LINE_TOTAL -> rows.sortedWith(compareByDescending<Pair<ListEntry, ListLine?>> { it.second?.lineCents ?: -1L }.then(byName))
    }
}

data class ListDetailState(
    val snapshot: Snapshot, val info: ListInfo?, val entries: List<ListEntry>, val result: ListResult,
    /** Cheapest plan with at most two stores; null when nothing is priced or no pair covers the list. */
    val plan: LimitedPlan?,
    val filters: ListFilters = ListFilters(),
    /** Entry ids chosen for a bulk action; empty outside selection mode. */
    val selected: Set<String> = emptySet(),
    val selecting: Boolean = false,
    val sort: ListItemSort = ListItemSort.ADDED,
    /** The entries to show with their price lines, after search, filters and sort. */
    val visible: List<Pair<ListEntry, ListLine?>> = emptyList(),
    /** The whole list in the chosen order, whatever the search and filters (what Share as text sends). */
    val all: List<Pair<ListEntry, ListLine?>> = emptyList(),
)

@HiltViewModel
class ListDetailViewModel @Inject constructor(
    handle: SavedStateHandle, book: PriceBook, private val lists: ListRepository, private val catalog: CatalogRepository,
    private val settings: SettingsRepository, private val purchases: PurchaseRepository,
) : ViewModel() {
    val listId: String = checkNotNull(handle["id"])
    private val filters = MutableStateFlow(ListFilters())
    private val selection = MutableStateFlow<Set<String>?>(null)

    private val locale = MutableStateFlow(Locale.ROOT)
    fun setLocale(l: Locale) { locale.value = l }
    private val view = combine(filters, selection, locale, ::Triple)

    val state = combine(book.snapshot, lists.observeList(listId), lists.observeEntries(listId), view) { snap, info, entries, (f, sel, loc) ->
        val items = entries.active().map { it.item }
        val result = ListCalculator.calculate(items, snap.currentByProduct, snap.stores, snap.products.associate { it.id to it.category })
        val sort = snap.settings.sortOf(SortKey.LIST_ITEMS, ListItemSort.ADDED)
        val nameOf = { e: ListEntry -> snap.productById[e.item.productId]?.name ?: "" }
        val visible = sortEntries(visiblePairs(entries, result, f, snap), sort, nameOf, nameOrder(loc))
        val all = sortEntries(visiblePairs(entries, result, ListFilters(), snap), sort, nameOf, nameOrder(loc))
        // A bulk action only reaches entries on screen: one hidden by a filter is kept selected but not acted on.
        val shownIds = visible.mapTo(HashSet()) { it.first.id }
        ListDetailState(
            snap, info, entries, result, ListCalculator.bestWithMaxStores(items, snap.currentByProduct, maxStores = 2),
            filters = f, selected = sel.orEmpty().filter { it in shownIds }.toSet(), selecting = sel != null, sort = sort, visible = visible,
            all = all,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setSort(s: ListItemSort) { viewModelScope.launch { settings.setSort(SortKey.LIST_ITEMS, s) } }
    fun setStoreFilter(id: String?) { filters.value = filters.value.copy(storeId = id) }
    fun setListGroupMode(mode: GroupMode) { viewModelScope.launch { settings.setListGroupMode(mode) } }

    fun setQuery(v: String) { filters.value = filters.value.copy(query = v) }
    fun setCategory(v: String?) { filters.value = filters.value.copy(category = v) }
    fun setTag(v: String?) { filters.value = filters.value.copy(tag = v) }
    fun setStatus(v: ListStatus) { filters.value = filters.value.copy(status = v) }
    fun clearFilters() { filters.value = ListFilters() }

    fun startSelecting(entryId: String) { selection.value = setOf(entryId) }
    fun toggleSelected(entryId: String) {
        val now = selection.value.orEmpty()
        selection.value = if (entryId in now) now - entryId else now + entryId
    }
    fun selectAll(entryIds: Collection<String>) { selection.value = entryIds.toSet() }
    fun stopSelecting() { selection.value = null }

    /** Skips or re-includes the selected entries. Skipping a ticked one also removes the shopping line it made. */
    fun setSelectedDisabled(disabled: Boolean) {
        val st = state.value ?: return
        val chosen = st.entries.filter { it.id in st.selected }
        viewModelScope.launch {
            lists.setDisabled(chosen.map { it.id }, disabled)
            if (disabled) chosen.filter { it.ticked }.forEach { purchases.removeShoppingLine(it.id) }
            selection.value = null
        }
    }

    fun removeSelected() {
        val st = state.value ?: return
        viewModelScope.launch {
            lists.removeItems(st.selected)
            st.entries.filter { it.id in st.selected && it.ticked }.forEach { purchases.removeShoppingLine(it.id) }
            selection.value = null
        }
    }

    fun addProduct(productId: String) { viewModelScope.launch { lists.addItem(listId, productId) } }
    fun addProducts(productIds: Set<String>) { viewModelScope.launch { lists.addItems(listId, productIds) } }
    fun createAndAdd(name: String) { viewModelScope.launch { lists.addItem(listId, catalog.saveProduct(Product("", name))) } }
    fun setAmount(entry: ListEntry, amount: Double) { viewModelScope.launch { lists.setAmount(entry.id, amount) } }
    fun setQuantity(entry: ListEntry, q: Int) {
        viewModelScope.launch {
            lists.setQuantity(entry.id, q)
            if (entry.ticked) { if (q <= 0) purchases.removeShoppingLine(entry.id) else purchases.updateShoppingQuantity(entry.id, q.toDouble()) }
        }
    }
    fun remove(entry: ListEntry) {
        viewModelScope.launch {
            lists.removeItem(entry.id)
            if (entry.ticked) purchases.removeShoppingLine(entry.id)
        }
    }
    fun setDisabled(entry: ListEntry, disabled: Boolean) {
        viewModelScope.launch {
            lists.setDisabled(entry.id, disabled)
            if (disabled && entry.ticked) purchases.removeShoppingLine(entry.id)
        }
    }
    fun rename(name: String) { viewModelScope.launch { lists.rename(listId, name) } }
    fun setAfterTrip(mode: AfterTrip?) { viewModelScope.launch { lists.setAfterTrip(listId, mode) } }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun ListDetailScreen(onBack: () -> Unit, onStartShopping: (listId: String, storeId: String) -> Unit, vm: ListDetailViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val st = state
    var adding by remember { mutableStateOf(false) }
    var choosingStore by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var removeOne by remember { mutableStateOf<ListEntry?>(null) }
    var sharing by remember { mutableStateOf(false) }
    val visible = st?.visible.orEmpty()
    if (sharing && st != null) ShareListDialog(st, onDismiss = { sharing = false })
    val locale = currentLocale()
    LaunchedEffect(locale) { vm.setLocale(locale) }
    val order = rememberNameOrder()
    androidx.activity.compose.BackHandler(enabled = st?.selecting == true) { vm.stopSelecting() }
    val listState = rememberLazyListState()
    Scaffold(topBar = {
        if (st != null && st.selecting) {
            SelectionBar(count = st.selected.size, onClose = vm::stopSelecting, onSelectAll = { vm.selectAll(visible.map { it.first.id }) }) {
                val none = st.selected.isEmpty()
                OutlinedButton(onClick = { vm.setSelectedDisabled(true) }, enabled = !none, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.bulk_skip)) }
                OutlinedButton(onClick = { vm.setSelectedDisabled(false) }, enabled = !none, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.bulk_include)) }
                OutlinedButton(
                    onClick = { confirmRemove = true }, enabled = !none, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.delete)) }
            }
        } else BackTopBar(st?.info?.name ?: "", onBack) {
            ShareListAction(vm.listId)
            // Sharing as text sits in the overflow menu: the sync build's Share icon shares the list with a household.
            if (st != null) Box {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more_actions)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_as_text)) },
                        leadingIcon = { Icon(Icons.Filled.Share, null) },
                        onClick = { menu = false; sharing = true },
                    )
                }
            }
        }
    }, bottomBar = {
        // The two actions people come for stay on screen however long the list is (not while typing: the keyboard
        // leaves little room, and that room belongs to the search results).
        if (st != null && !st.selecting && !WindowInsets.isImeVisible) Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { adding = true }, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.Add, null); Text(stringResource(R.string.add_item), Modifier.padding(start = 4.dp)) }
                Button(
                    onClick = { choosingStore = true }, enabled = st.snapshot.stores.isNotEmpty() && st.entries.any { !it.disabled },
                    modifier = Modifier.weight(1f),
                ) { Icon(Icons.Filled.ShoppingCart, null); Text(stringResource(R.string.start_shopping), Modifier.padding(start = 8.dp), maxLines = 1) }
            }
        }
    }) { pad ->
        if (st == null) return@Scaffold
        val s = st.snapshot
        val money = rememberMoney(s.settings.currency)
        val colors = LocalPriceColors.current
        val r = st.result
        val locale = currentLocale()
        // Edge-to-edge: the window is not resized for the keyboard, so the list stops above it itself.
        LazyColumn(
            Modifier.padding(pad).consumeWindowInsets(pad).imePadding(), state = listState,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (st.entries.isNotEmpty()) item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        Text(pluralStringResource(R.plurals.best_split_stores, r.bestSplitStoreCount, r.bestSplitStoreCount), style = MaterialTheme.typography.labelLarge)
                        Text((if (r.estimated) "≈ " else "") + money(r.bestSplitCents), style = MaterialTheme.typography.displaySmall)
                        val cheapest = r.cheapestSingleStore
                        if (cheapest != null && r.savingCents != null && r.savingCents!! > 0) {
                            Text(
                                stringResource(R.string.saving_summary, s.storeName(cheapest.storeId), money(cheapest.totalCents), money(r.savingCents!!)),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        // What "best split" means, once, in plain words.
                        Text(stringResource(R.string.best_split_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                        if (r.estimated) Text(stringResource(R.string.estimate_note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                        if (r.bestSplitStale) Text(stringResource(R.string.totals_use_stale), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (st.entries.isEmpty()) item { Text(stringResource(R.string.list_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            val info = st.info
            if (info != null && !st.selecting) item(key = "after-trip") {
                // The first option leaves the list without its own mode: it follows the general setting.
                val followSetting = stringResource(R.string.after_trip_default, stringResource(afterTripLabel(s.settings.defaultAfterTrip)))
                val options = listOf<Pair<AfterTrip?, String>>(null to followSetting) +
                    AfterTrip.entries.map { it to stringResource(afterTripLabel(it)) }
                FilterMenu(
                    label = stringResource(R.string.after_trip_prefix, options.first { it.first == info.afterTripOverride }.second), selected = false,
                    options = options, current = info.afterTripOverride, onPick = vm::setAfterTrip,
                )
            }
            val plan = st.plan
            if (plan != null && plan.storeIds.size >= 2) item {
                TwoStorePlanCard(plan, st, money)
            }
            if (st.entries.isNotEmpty()) item(key = SEARCH_ITEM_KEY) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Focused: scroll the field to the top so the matching items fill the space above the keyboard.
                    ListSearchField(st.filters.query, vm::setQuery, stringResource(R.string.list_search_hint), listState = listState)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterMenu(
                            label = stringResource(R.string.filter_show, stringResource(statusLabel(st.filters.status))),
                            selected = st.filters.status != ListStatus.ALL,
                            options = ListStatus.entries.map { it to stringResource(statusLabel(it)) },
                            current = st.filters.status, onPick = vm::setStatus,
                        )
                        // The stores some item is cheapest at; the chosen one stays offered even when that changes.
                        val bestAt = (r.lines.mapNotNull { it.storeId } + listOfNotNull(st.filters.storeId)).distinct()
                            .map { it to s.storeName(it) }.filter { it.second.isNotEmpty() }.sortedWith { a, b -> order.compare(a.second, b.second) }
                        if (bestAt.isNotEmpty()) FilterMenu(
                            label = st.filters.storeId?.let { stringResource(R.string.filter_best_store, s.storeName(it)) } ?: stringResource(R.string.filter_best_store_any),
                            selected = st.filters.storeId != null,
                            options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + bestAt.map { (id, name) -> id to name },
                            current = st.filters.storeId, onPick = vm::setStoreFilter,
                        )
                        val categories = st.entries.mapNotNull { s.productById[it.item.productId]?.category }.distinct().sortedWith(order)
                        if (categories.isNotEmpty()) FilterMenu(
                            label = st.filters.category ?: stringResource(R.string.filter_category_any),
                            selected = st.filters.category != null,
                            options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + categories.map { it to it },
                            current = st.filters.category, onPick = vm::setCategory,
                        )
                        val tags = st.entries.flatMap { s.productById[it.item.productId]?.tags.orEmpty() }.distinct().sortedWith(order)
                        if (tags.isNotEmpty()) FilterMenu(
                            label = st.filters.tag?.let { stringResource(R.string.filter_tag_value, it) } ?: stringResource(R.string.filter_tag_any),
                            selected = st.filters.tag != null,
                            options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + tags.map { it to it },
                            current = st.filters.tag, onPick = vm::setTag,
                        )
                        FilterMenu(
                            label = stringResource(R.string.sort_prefix, stringResource(itemSortLabel(st.sort))), selected = false,
                            options = ListItemSort.entries.map { it to stringResource(itemSortLabel(it)) }, current = st.sort, onPick = vm::setSort,
                        )
                        GroupMenu(s.settings.listGroupMode, GroupMode.entries, vm::setListGroupMode)
                        if (st.filters.isActive) ClearFiltersChip(vm::clearFilters)
                    }
                }
            }
            if (st.entries.isNotEmpty() && visible.isEmpty()) item(key = "no-matches") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.list_no_matches), style = MaterialTheme.typography.titleSmall)
                }
            }
            val mode = s.settings.listGroupMode
            val groups = groupedBy(
                mode, visible, category = { s.productById[it.first.item.productId]?.category },
                tags = { s.productById[it.first.item.productId]?.tags.orEmpty() }, order = order, onlyTag = st.filters.tag,
                skipped = { it.first.disabled },
                store = { (_, line) -> line?.storeId?.let { id -> StoreRef(id, s.storeName(id)) } },
            )
            if (mode == GroupMode.TAG && groups.sumOf { it.items.size } > visible.size) item(key = "tag-note") {
                Text(stringResource(R.string.group_tag_repeat_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            groups.forEach { group ->
                if (mode != GroupMode.NONE) item(key = "header-${group.key}") {
                    GroupHeader(group, total = group.storeId?.let { storeSubtotal(st.entries, r, it) }?.let { (cents, estimated) -> (if (estimated) "≈ " else "") + money(cents) })
                }
            // A product with several tags shows in each tag group, so the key includes the group.
            items(group.items, key = { "${group.key}/${it.first.id}" }) { (entry, line) ->
                val product = s.productById[entry.item.productId]
                val picked = entry.id in st.selected
                Card(
                    colors = CardDefaults.cardColors(containerColor = if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer),
                    border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                    modifier = Modifier.fillMaxWidth().alpha(if (entry.disabled) 0.55f else 1f).combinedClickable(
                        onClick = { if (st.selecting) vm.toggleSelected(entry.id) },
                        onLongClick = { if (!st.selecting) vm.startSelecting(entry.id) else vm.toggleSelected(entry.id) },
                        onLongClickLabel = stringResource(R.string.select_item),
                    ),
                ) {
                    Row(Modifier.padding(start = if (st.selecting) 4.dp else 16.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (st.selecting) Checkbox(checked = picked, onCheckedChange = { vm.toggleSelected(entry.id) })
                        Column(Modifier.weight(1f)) {
                            Text(
                                product?.name ?: "", style = MaterialTheme.typography.titleMedium,
                                textDecoration = if (entry.disabled) TextDecoration.LineThrough else null,
                            )
                            Text(
                                when {
                                    line == null -> stringResource(R.string.item_skipped)
                                    line.storeId == null -> stringResource(R.string.unpriced_item)
                                    else -> buildString {
                                        append(s.storeName(line.storeId))
                                        append(" · ")
                                        if (entry.item.amount != null) append(stringResource(R.string.unit_price, money(line.unitCents ?: 0), unitLabel(product?.packUnit)))
                                        else append(stringResource(R.string.each_price, money(line.unitCents ?: 0)))
                                        if (line.stale) append(" · " + stringResource(R.string.stale))
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (line != null && (line.storeId == null || line.stale)) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (st.selecting) {
                            Text(entry.item.amount?.let { "${formatAmount(it, locale)} ${unitLabel(product?.packUnit)}" } ?: "× ${entry.item.quantity}", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
                            Text(line?.lineCents?.let(money) ?: "", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleSmall)
                        } else {
                            val weighedAmount = entry.item.amount
                            if (weighedAmount != null) {
                                // Sold by weight: one tap opens the estimated kg/litres; the total is an estimate.
                                var editing by remember { mutableStateOf(false) }
                                val unitLabel = unitLabel(product?.packUnit)
                                TextButton(onClick = { editing = true }) { Text("${formatAmount(weighedAmount, locale)} $unitLabel", style = MaterialTheme.typography.titleMedium) }
                                if (editing) AmountDialog(product?.name ?: "", unitLabel, weighedAmount, { editing = false }) { vm.setAmount(entry, it); editing = false }
                                Text(line?.lineCents?.let { "≈ " + money(it) } ?: "", Modifier.widthIn(min = 64.dp).padding(horizontal = 4.dp), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.End)
                            } else {
                            val lessLabel = stringResource(R.string.decrease_quantity_of, product?.name ?: "")
                            val moreLabel = stringResource(R.string.increase_quantity_of, product?.name ?: "")
                            IconButton(onClick = { vm.setQuantity(entry, entry.item.quantity - 1) }, modifier = Modifier.size(44.dp).semantics { contentDescription = lessLabel }) { Text("−", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
                            Text(entry.item.quantity.toString(), style = MaterialTheme.typography.titleMedium)
                            IconButton(onClick = { vm.setQuantity(entry, entry.item.quantity + 1) }, modifier = Modifier.size(44.dp).semantics { contentDescription = moreLabel }) { Text("+", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary) }
                            Text(line?.lineCents?.let(money) ?: "", Modifier.widthIn(min = 64.dp).padding(horizontal = 4.dp), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.End)
                            }
                            // Skip / include and remove live in a menu, so the row keeps to name, quantity and price.
                            var menu by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more_actions_for, product?.name ?: "")) }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (entry.disabled) R.string.bulk_include else R.string.bulk_skip)) },
                                        onClick = { menu = false; vm.setDisabled(entry, !entry.disabled) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                                        onClick = { menu = false; removeOne = entry },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
            if (r.storeTotals.isNotEmpty()) {
                item { Text(stringResource(R.string.single_store_totals), style = MaterialTheme.typography.titleMedium) }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            r.storeTotals.forEachIndexed { i, t ->
                                if (i > 0) HorizontalDivider()
                                Row(Modifier.padding(vertical = 12.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text(s.storeName(t.storeId), style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            if (t.complete) stringResource(R.string.all_priced, t.pricedItems) else stringResource(R.string.n_of_m_priced, t.pricedItems, t.totalItems),
                                            style = MaterialTheme.typography.bodySmall, color = if (t.complete && !t.stale) MaterialTheme.colorScheme.onSurfaceVariant else colors.warning,
                                        )
                                    }
                                    Text((if (r.estimated) "≈ " else "") + (if (t.complete) money(t.totalCents) else stringResource(R.string.partial_total, money(t.totalCents))), style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }
                    }
                }
            }
            val shoppingBlocker = when {
                s.stores.isEmpty() -> R.string.shopping_needs_store
                st.entries.isNotEmpty() && st.entries.all { it.disabled } -> R.string.shopping_all_skipped
                else -> null
            }
            if (shoppingBlocker != null) item {
                Text(stringResource(shoppingBlocker), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item { Box(Modifier.height(16.dp)) }
        }
        if (adding) MultiProductPickerDialog(
            products = s.products, onList = st.entries.mapTo(HashSet()) { it.item.productId },
            onDismiss = { adding = false },
            onConfirm = { vm.addProducts(it); adding = false }, onCreate = { vm.createAndAdd(it) },
        )
        removeOne?.let { entry ->
            val name = s.productById[entry.item.productId]?.name ?: ""
            AlertDialog(
                onDismissRequest = { removeOne = null },
                title = { Text(stringResource(R.string.remove_item_title, name)) },
                text = { Text(stringResource(R.string.bulk_remove_items_body)) },
                confirmButton = { TextButton(onClick = { removeOne = null; vm.remove(entry) }) { Text(stringResource(R.string.bulk_remove), color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { removeOne = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        if (confirmRemove) {
            val n = st.selected.size
            AlertDialog(
                onDismissRequest = { confirmRemove = false },
                title = { Text(pluralStringResource(R.plurals.bulk_remove_items_title, n, n)) },
                text = { Text(stringResource(R.string.bulk_remove_items_body)) },
                confirmButton = {
                    TextButton(onClick = { confirmRemove = false; vm.removeSelected() }) {
                        Text(stringResource(R.string.bulk_remove), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        if (choosingStore) {
            val suggested = r.cheapestSingleStore?.storeId ?: r.lines.mapNotNull { it.storeId }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            AlertDialog(
                onDismissRequest = { choosingStore = false }, title = { Text(stringResource(R.string.which_store)) },
                text = {
                    Column {
                        s.stores.sortedWith { a, b -> order.compare(a.name, b.name) }.sortedByDescending { it.id == suggested }.forEach { store ->
                            Text(
                                store.name + if (store.id == suggested) "  ★" else "",
                                Modifier.fillMaxWidth().clickable { choosingStore = false; onStartShopping(vm.listId, store.id) }.padding(vertical = 14.dp),
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                },
                confirmButton = {}, dismissButton = { TextButton(onClick = { choosingStore = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

private fun statusLabel(s: ListStatus) = when (s) {
    ListStatus.ALL -> R.string.status_all
    ListStatus.INCLUDED -> R.string.status_included
    ListStatus.SKIPPED -> R.string.status_skipped
    ListStatus.UNPRICED -> R.string.status_unpriced
}

/**
 * What the whole list (whatever the search and filters show) costs at [storeId] in the best split, and whether that
 * includes an estimated amount. [ListResult.lines] covers the active entries, in order.
 */
internal fun storeSubtotal(entries: List<ListEntry>, result: ListResult, storeId: String): Pair<Long, Boolean> {
    val here = entries.active().zip(result.lines).filter { it.second.storeId == storeId }
    return here.sumOf { it.second.lineCents ?: 0L } to here.any { it.first.item.amount != null }
}

private fun itemSortLabel(s: ListItemSort) = when (s) {
    ListItemSort.ADDED -> R.string.sort_added
    ListItemSort.NAME -> R.string.sort_name
    ListItemSort.LINE_TOTAL -> R.string.sort_line_total
}

/**
 * The entries to show, each with its price line (null for a skipped entry), after search and filters.
 * `result.lines` only covers the active entries, in order, so lines are paired before anything is filtered out.
 */
private fun visiblePairs(entries: List<ListEntry>, result: ListResult, filters: ListFilters, snap: Snapshot): List<Pair<ListEntry, ListLine?>> {
    val lines = result.lines.iterator()
    return entries
        .map { it to if (it.disabled) null else lines.next() }
        .filter { (entry, line) -> filters.matches(entry, line, snap.productById[entry.item.productId]) }
}

/** "Two-store plan": the cheapest way to buy the list from at most two stores, and what that costs or saves. */
@Composable
private fun TwoStorePlanCard(plan: LimitedPlan, st: ListDetailState, money: (Long) -> String) {
    val s = st.snapshot
    val colors = LocalPriceColors.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val names = plan.storeIds.joinToString(" + ") { s.storeName(it) }
    val cheapestSingle = st.result.cheapestSingleStore
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.two_store_plan), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text((if (st.result.estimated) "≈ " else "") + money(plan.totalCents), style = MaterialTheme.typography.headlineMedium)
                Text(names, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
            }
            val saving = plan.savingVsSingleCents
            if (saving != null && saving > 0 && cheapestSingle != null) {
                Text(stringResource(R.string.plan_saves, money(saving), s.storeName(cheapestSingle.storeId)), style = MaterialTheme.typography.bodyMedium, color = colors.cheapest)
            }
            val fewer = st.result.bestSplitStoreCount - plan.storeIds.size
            Text(
                when {
                    plan.extraVsBestSplitCents <= 0 -> stringResource(R.string.plan_same_as_split)
                    fewer > 0 -> pluralStringResource(R.plurals.plan_extra_fewer, fewer, money(plan.extraVsBestSplitCents), fewer)
                    else -> stringResource(R.string.plan_extra, money(plan.extraVsBestSplitCents))
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.hide_items else R.string.show_items))
            }
            if (expanded) {
                HorizontalDivider()
                st.entries.forEach { e ->
                    val storeId = plan.assignments[e.item.productId] ?: return@forEach
                    Row(Modifier.padding(vertical = 2.dp)) {
                        Text(stringResource(R.string.name_times_amount, s.productById[e.item.productId]?.name ?: "", e.item.amount?.let { a -> formatAmount(a, currentLocale()) + " " + unitLabel(s.productById[e.item.productId]?.packUnit) } ?: e.item.quantity.toString()), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Text(s.storeName(storeId), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Picks how the list is written, then opens the share sheet. Skipped items are left out; filters are ignored. */
@Composable
private fun ShareListDialog(st: ListDetailState, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val share = app.example.pricetracker.ui.rememberShareTexts(st.snapshot.settings.currency)
    val name = st.info?.name.orEmpty()
    fun send(format: ListShareFormat) {
        val rows = st.all.filterNot { it.first.disabled }.map { (entry, line) ->
            val product = st.snapshot.productById[entry.item.productId]
            ShareText.ListRow(
                name = product?.name.orEmpty(), quantity = entry.item.quantity,
                amount = entry.item.amount?.let { share.amount(it) + " " + unitLabel(product?.packUnit) },
                ticked = entry.ticked, cents = line?.lineCents, store = line?.storeId?.let(st.snapshot::storeName),
            )
        }.filter { it.name.isNotEmpty() }
        context.shareText(name, ShareText.list(name, rows, format, st.result, share.labels, share.money, st.snapshot::storeName))
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_list_format)) },
        text = {
            Column {
                for ((format, label) in listOf(
                    ListShareFormat.CHECKLIST_PRICES to R.string.share_format_checklist_prices,
                    ListShareFormat.CHECKLIST to R.string.share_format_checklist,
                    ListShareFormat.BULLETS to R.string.share_format_bullets,
                )) TextButton(onClick = { send(format) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(label), modifier = Modifier.fillMaxWidth())
                }
                Text(stringResource(R.string.share_format_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
