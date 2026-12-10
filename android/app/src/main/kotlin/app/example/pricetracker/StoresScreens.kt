package app.example.pricetracker

import app.example.pricetracker.ui.shareText
import app.example.pricetracker.ui.SEARCH_ITEM_KEY
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import app.example.pricetracker.ui.rememberNameOrder
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.ui.GroupMenu
import app.example.pricetracker.ui.GroupHeader
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.data.repo.GroupKey
import java.util.Locale
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.PriceStatusMenu
import app.example.pricetracker.ui.ClearFiltersChip
import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.data.repo.sortOf
import app.example.pricetracker.data.repo.SortKey
import app.example.pricetracker.data.repo.SettingsRepository
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.FilterMenu
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.ui.ageText
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class StoresViewModel @Inject constructor(book: PriceBook, private val settings: SettingsRepository) : ViewModel() {
    private val filters = MutableStateFlow(StoresFilters())
    private val locale = MutableStateFlow(Locale.ROOT)
    fun setLocale(l: Locale) { locale.value = l }
    fun setQuery(q: String) { filters.value = filters.value.copy(query = q) }
    fun setStaleOnly(on: Boolean) { filters.value = filters.value.copy(staleOnly = on) }
    fun setCategory(c: String?) { filters.value = filters.value.copy(category = c) }
    fun setSort(s: StoreSort) { viewModelScope.launch { settings.setSort(SortKey.STORES, s) } }
    fun clearFilters() { filters.value = StoresFilters() }

    val state = combine(book.snapshot, filters, locale) { snap, chosen, loc ->
        val f = chosen.copy(sort = snap.settings.sortOf(SortKey.STORES, StoreSort.NAME))
        val rows = storeRows(snap)
        val names = nameOrder(loc)
        StoresState(snap, snap.stores.size, filterStores(rows, f, names), f, rows.flatMap { it.categories }.distinct().sortedWith(names))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
}

/** [total] is every store; [shown] is what the search, filter and sort leave. */
data class StoresState(
    val snapshot: Snapshot, val total: Int, val shown: List<StoreRow>, val filters: StoresFilters,
    /** Categories of the products some store prices. */
    val categories: List<String>,
)

private fun storeSortLabel(s: StoreSort) = when (s) {
    StoreSort.NAME -> R.string.sort_name
    StoreSort.MOST_PRODUCTS -> R.string.sort_most_products
    StoreSort.OLDEST_UPDATE -> R.string.sort_oldest_update
}

private fun storeProductSortLabel(s: StoreProductSort) = when (s) {
    StoreProductSort.NAME -> R.string.sort_name
    StoreProductSort.PRICE -> R.string.sort_price
    StoreProductSort.UNIT_PRICE -> R.string.sort_unit_price
    StoreProductSort.PRICE_GAP -> R.string.sort_price_gap
    StoreProductSort.RECENT -> R.string.sort_recent
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoresScreen(onOpenStore: (String) -> Unit, onAddStore: () -> Unit, vm: StoresViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val st = state ?: return
    val s = st.snapshot
    val f = st.filters
    val colors = LocalPriceColors.current
    val locale = currentLocale()
    LaunchedEffect(locale) { vm.setLocale(locale) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tab_stores), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                SyncStatusAction()
            }
            if (st.total == 0) Text(stringResource(R.string.stores_empty), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else {
                ListSearchField(f.query, vm::setQuery, stringResource(R.string.search_stores), Modifier.padding(horizontal = 16.dp))
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = f.staleOnly, onClick = { vm.setStaleOnly(!f.staleOnly) }, label = { Text(stringResource(R.string.filter_stale_only)) })
                    if (st.categories.isNotEmpty()) FilterMenu(
                        label = f.category ?: stringResource(R.string.filter_category_any),
                        selected = f.category != null,
                        options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + st.categories.map { it to it },
                        current = f.category, onPick = vm::setCategory,
                    )
                    FilterMenu(
                        label = stringResource(R.string.sort_prefix, stringResource(storeSortLabel(f.sort))), selected = false,
                        options = StoreSort.entries.map { it to stringResource(storeSortLabel(it)) }, current = f.sort, onPick = vm::setSort,
                    )
                    if (f.isActive) ClearFiltersChip(vm::clearFilters)
                }
                if (st.shown.isEmpty()) Text(stringResource(R.string.stores_no_matches), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(st.shown, key = { it.store.id }) { row ->
                    val store = row.store
                    val count = row.productCount
                    val last = row.lastUpdate
                    val stale = row.stale
                    Card(onClick = { onOpenStore(store.id) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(store.name, style = MaterialTheme.typography.titleMedium)
                            val line = buildList {
                                add(pluralStringResource(R.plurals.products_count, count, count))
                                add(if (last == null) stringResource(R.string.never_updated) else stringResource(R.string.updated_ago, ageText(last, s.today)))
                                if (stale) add(stringResource(R.string.stale))
                            }.joinToString(" · ")
                            Text(line, style = MaterialTheme.typography.bodySmall, color = if (stale) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = onAddStore, icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.add_store)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
}

@HiltViewModel
class StoreDetailViewModel @Inject constructor(
    handle: SavedStateHandle, book: PriceBook, private val catalog: CatalogRepository, private val settings: SettingsRepository,
) : ViewModel() {
    val storeId: String = checkNotNull(handle["id"])
    private val filters = MutableStateFlow(StoreDetailFilters())
    fun setQuery(q: String) { filters.value = filters.value.copy(query = q) }
    fun setCheapestOnly(on: Boolean) { filters.value = filters.value.copy(cheapestOnly = on) }
    fun setTag(t: String?) { filters.value = filters.value.copy(tag = t) }
    fun setCategory(c: String?) { filters.value = filters.value.copy(category = c) }
    fun setFavouritesOnly(on: Boolean) { filters.value = filters.value.copy(favouritesOnly = on) }
    fun setPrice(p: PriceStatus) { filters.value = filters.value.copy(price = p) }
    fun setSort(s: StoreProductSort) { viewModelScope.launch { settings.setSort(SortKey.STORE_PRODUCTS, s) } }
    fun clearFilters() { filters.value = StoreDetailFilters() }
    fun setGroup(mode: GroupMode) { viewModelScope.launch { settings.setGroup(GroupKey.STORE_PRODUCTS, mode) } }
    private val locale = MutableStateFlow(Locale.ROOT)
    fun setLocale(l: Locale) { locale.value = l }

    val state = combine(book.snapshot, filters, locale) { snap, chosen, loc ->
        val f = chosen.copy(sort = snap.settings.sortOf(SortKey.STORE_PRODUCTS, StoreProductSort.NAME))
        val all = storeProductRows(snap, storeId)
        val names = nameOrder(loc)
        StoreDetailState(
            snap, all.size, filterStoreProducts(all, f, names), f,
            tags = all.flatMap { it.product.tags }.distinct().sortedWith(names),
            categories = all.mapNotNull { it.product.category }.distinct().sortedWith(names),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    suspend fun affected() = catalog.recordsAffectedByStore(storeId)
    fun delete(onDone: () -> Unit) { viewModelScope.launch { catalog.deleteStore(storeId); onDone() } }
}

/** [total] is every product priced here; [shown] is what the search and filters leave. */
data class StoreDetailState(
    val snapshot: Snapshot, val total: Int, val shown: List<StoreProductRow>, val filters: StoreDetailFilters,
    /** Tags and categories of the products priced here. */
    val tags: List<String>, val categories: List<String>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoreDetailScreen(
    onBack: () -> Unit, onEdit: (String) -> Unit, onOpenProduct: (String) -> Unit, onAddPrice: (storeId: String) -> Unit,
    onOpenAliases: (storeId: String) -> Unit,
    vm: StoreDetailViewModel = hiltViewModel(),
    aliasVm: AliasViewModel = hiltViewModel(),
) {
    val aliases by aliasVm.aliases.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val s = state?.snapshot
    val store = s?.storeById?.get(vm.storeId)
    var confirm by remember { mutableStateOf(false) }
    var affected by remember { mutableIntStateOf(0) }
    val locale = currentLocale()
    LaunchedEffect(locale) { vm.setLocale(locale) }
    LaunchedEffect(confirm) { if (confirm) affected = vm.affected() }
    val order = rememberNameOrder()
    val listState = rememberLazyListState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val share = app.example.pricetracker.ui.rememberShareTexts(s?.settings?.currency ?: "EUR")
    Scaffold(
        topBar = {
            BackTopBar(store?.name ?: "", onBack) {
                val st = state
                if (st != null && store != null) app.example.pricetracker.ui.ShareTextButton {
                    // What is on screen: the search and filters apply, as for a bulk action.
                    val rows = st.shown.map { app.example.pricetracker.domain.ShareText.StoreRow(it.product.name, share.row(st.snapshot, it.product, it.current)) }
                    context.shareText(
                        store.name,
                        app.example.pricetracker.domain.ShareText.store(store.name, listOfNotNull(store.category, store.notes), rows, share.labels, share.money, share.date),
                    )
                }
                IconButton(onClick = { onEdit(vm.storeId) }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit_store)) }
                IconButton(onClick = { confirm = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete_store)) }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { onAddPrice(vm.storeId) }, icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.add_price)) })
        },
    ) { pad ->
        if (s == null || store == null) return@Scaffold
        val money = rememberMoney(s.settings.currency)
        val colors = LocalPriceColors.current
        val st = state ?: return@Scaffold
        val f = st.filters
        val modes = listOf(GroupMode.NONE, GroupMode.CATEGORY, GroupMode.TAG)
        val mode = s.settings.groupOf(GroupKey.STORE_PRODUCTS)
        val groups = groupedBy(
            mode, st.shown, category = { it.product.category }, tags = { it.product.tags }, order = order, onlyTag = f.tag,
        )
        // Edge-to-edge: the list stops above the keyboard itself.
        LazyColumn(
            Modifier.padding(pad).consumeWindowInsets(pad).imePadding(), state = listState,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            store.notes?.let { item { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            item {
                val count = aliases.orEmpty().count { it.storeId == store.id && it.productId in s.productById }
                OutlinedButton(onClick = { onOpenAliases(store.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.receipt_names_count, count))
                }
            }
            if (st.total == 0) item { Text(stringResource(R.string.store_no_products), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else {
                item(key = SEARCH_ITEM_KEY) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListSearchField(f.query, vm::setQuery, stringResource(R.string.search_store_products), listState = listState)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = f.cheapestOnly, onClick = { vm.setCheapestOnly(!f.cheapestOnly) }, label = { Text(stringResource(R.string.cheapest_here)) })
                            FilterChip(
                                selected = f.favouritesOnly, onClick = { vm.setFavouritesOnly(!f.favouritesOnly) },
                                label = { Text(stringResource(R.string.filter_favourites)) },
                            )
                            PriceStatusMenu(f.price, listOf(PriceStatus.ANY, PriceStatus.STALE, PriceStatus.OFFER), vm::setPrice)
                            if (st.tags.isNotEmpty()) FilterMenu(
                                label = f.tag?.let { stringResource(R.string.filter_tag_value, it) } ?: stringResource(R.string.filter_tag_any),
                                selected = f.tag != null,
                                options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + st.tags.map { it to it },
                                current = f.tag, onPick = vm::setTag,
                            )
                            if (st.categories.isNotEmpty()) FilterMenu(
                                label = f.category ?: stringResource(R.string.filter_category_any),
                                selected = f.category != null,
                                options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + st.categories.map { it to it },
                                current = f.category, onPick = vm::setCategory,
                            )
                            FilterMenu(
                                label = stringResource(R.string.sort_prefix, stringResource(storeProductSortLabel(f.sort))), selected = false,
                                options = StoreProductSort.entries.map { it to stringResource(storeProductSortLabel(it)) }, current = f.sort, onPick = vm::setSort,
                            )
                            GroupMenu(mode, modes, vm::setGroup)
                            if (f.isActive) ClearFiltersChip(vm::clearFilters)
                        }
                    }
                }
                if (st.shown.isEmpty()) item { Text(stringResource(R.string.store_no_matches), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            groups.forEach { group ->
            if (mode != GroupMode.NONE && group.items.isNotEmpty()) item(key = "header-${group.key}") { GroupHeader(group) }
            // A product with several tags shows in each tag group, so the key includes the group.
            items(group.items, key = { "${group.key}/${it.product.id}" }) { row ->
                val product = row.product
                val cur = row.current
                val best = s.headline(product.id)
                val cheapestHere = row.cheapestHere
                Card(onClick = { onOpenProduct(product.id) }, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(product.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (cheapestHere) stringResource(R.string.cheapest_here)
                                else stringResource(R.string.beaten_by, s.storeName(best?.storeId), money(best?.cents ?: 0)),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (cheapestHere) colors.cheapest else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(money(cur.cents), style = MaterialTheme.typography.titleMedium)
                            if (f.sort == StoreProductSort.UNIT_PRICE) PriceResolver.unitPrice(cur, product)?.let { u ->
                                Text(stringResource(R.string.unit_price, money(u.cents), u.perUnit), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val notes = buildList {
                                if (f.sort == StoreProductSort.RECENT || f.price == PriceStatus.STALE) add(ageText(cur.recordedOn, s.today))
                                if (cur.stale) add(stringResource(R.string.stale))
                                if (cur.isOffer) add(stringResource(R.string.offer))
                            }
                            if (notes.isNotEmpty()) Text(
                                notes.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                                color = if (cur.stale) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.delete_store_title, store.name)) },
            text = { Text(pluralStringResource(R.plurals.delete_affects_records, affected, affected)) },
            confirmButton = { TextButton(onClick = { confirm = false; vm.delete(onBack) }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
