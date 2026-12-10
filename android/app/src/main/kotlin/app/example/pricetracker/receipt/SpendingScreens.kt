package app.example.pricetracker.receipt

import app.example.pricetracker.domain.ShareText
import app.example.pricetracker.ui.ShareTextButton
import app.example.pricetracker.ui.rememberShareTexts
import app.example.pricetracker.ui.shareText
import app.example.pricetracker.ui.formatAmount
import app.example.pricetracker.ui.unitLabel
import app.example.pricetracker.ui.SEARCH_ITEM_KEY
import androidx.compose.ui.semantics.onClick
import app.example.pricetracker.ui.FilterMenu
import app.example.pricetracker.ui.ClearFiltersChip
import app.example.pricetracker.data.repo.sortOf
import app.example.pricetracker.data.repo.SortKey
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.filterPurchases
import app.example.pricetracker.PurchaseSort
import app.example.pricetracker.PurchaseLineFilters
import app.example.pricetracker.PurchaseLineRow
import app.example.pricetracker.PurchaseLineSort
import app.example.pricetracker.filterPurchaseLines
import app.example.pricetracker.data.repo.GroupKey
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.ui.GroupHeader
import app.example.pricetracker.ui.GroupMenu
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.ui.rememberNameOrder
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.flow.first
import app.example.pricetracker.ui.QuantityDialog
import app.example.pricetracker.ui.LineQuantity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.semantics.Role
import app.example.pricetracker.DateDialog
import app.example.pricetracker.ui.BulkStoreDialog
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.SelectionState
import java.time.LocalDate
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.PriceBook
import app.example.pricetracker.R
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.MonthTotal
import app.example.pricetracker.domain.PurchaseLineSummary
import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.SpendingCalculator
import app.example.pricetracker.domain.StoreSpend
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SpendingState(
    val month: YearMonth,
    val isCurrentMonth: Boolean,
    val hasAny: Boolean,
    val series: List<MonthTotal>,
    val byStore: List<StoreSpend>,
    val inMonth: List<PurchaseSummary>,
    val monthTotalCents: Long,
    val storeNames: Map<String, String>,
    val lineCounts: Map<String, Int>,
    val currency: String,
    val stores: List<Pair<String, String>>,
    val today: LocalDate,
    val selecting: Boolean,
    /** Selected purchases of the shown month. */
    val selected: Set<String>,
    /** The purchases listed: [inMonth] after the store filter and in the chosen order. */
    val shown: List<PurchaseSummary>,
    /** The store whose purchases are listed; null lists all. Totals and the chart always cover every store. */
    val storeFilter: String?,
    val sort: PurchaseSort,
)

@HiltViewModel
class SpendingViewModel @Inject constructor(
    private val purchases: PurchaseRepository,
    book: PriceBook,
    private val images: ReceiptImageStore,
    private val time: TimeSource,
    private val settings: SettingsRepository,
) : ViewModel() {
    private val month = MutableStateFlow(YearMonth.from(time.today()))
    private val storeFilter = MutableStateFlow<String?>(null)
    private val view = combine(month, storeFilter, ::Pair)

    /** Choosing the chosen store again lists every store. */
    fun toggleStore(id: String) { selection.stop(); storeFilter.value = if (storeFilter.value == id) null else id }
    fun clearStore() { storeFilter.value = null }
    fun setSort(sort: PurchaseSort) { viewModelScope.launch { settings.setSort(SortKey.PURCHASES, sort) } }
    val selection = SelectionState<String>()

    // A selection never reaches outside the month on screen.
    fun previous() { selection.stop(); month.value = month.value.minusMonths(1) }
    fun next() { if (month.value < YearMonth.from(time.today())) { selection.stop(); month.value = month.value.plusMonths(1) } }

    fun delete(ids: Set<String>, deletePrices: Boolean) = onSelected { purchases.deleteAll(ids, deletePrices).forEach { images.delete(it) } }
    fun setStore(ids: Set<String>, storeId: String) = onSelected { purchases.setStore(ids, storeId) }
    fun setDate(ids: Set<String>, date: LocalDate) = onSelected { purchases.setDate(ids, date) }
    private fun onSelected(action: suspend () -> Unit) {
        selection.stop()
        viewModelScope.launch { action() }
    }

    val state = combine(purchases.observeAll(), purchases.observeLineCounts(), book.snapshot, view, selection.keys) { all, counts, snap, (shown, chosenStore), picking ->
        val current = YearMonth.from(time.today())
        val inMonth = SpendingCalculator.inMonth(all, shown)
        // A store with no purchase this month does not filter it.
        val store = chosenStore?.takeIf { id -> inMonth.any { it.storeId == id } }
        val sort = snap.settings.sortOf(SortKey.PURCHASES, PurchaseSort.DATE)
        val listed = filterPurchases(inMonth, store, sort)
        SpendingState(
            month = shown, isCurrentMonth = shown >= current, hasAny = all.isNotEmpty(),
            // The chart always ends at the month being looked at, so going back shows earlier history.
            series = SpendingCalculator.monthly(all, shown), byStore = SpendingCalculator.byStore(all, shown),
            inMonth = inMonth, monthTotalCents = inMonth.sumOf { it.totalCents },
            storeNames = snap.stores.associate { it.id to it.name }, lineCounts = counts, currency = snap.settings.currency,
            stores = snap.stores.map { it.id to it.name }, today = snap.today, selecting = picking != null,
            selected = picking.orEmpty().intersect(listed.map { it.id }.toSet()),
            shown = listed, storeFilter = store, sort = sort,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun SpendingScreen(onOpenPurchase: (String) -> Unit, onScanReceipt: () -> Unit, vm: SpendingViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val s = state ?: return
    val money = rememberMoney(s.currency)
    val locale = currentLocale()
    val monthFormat = remember(locale) { DateTimeFormatter.ofPattern("LLLL yyyy", locale) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val share = rememberShareTexts(s.currency)
    val dayFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }

    if (!s.hasAny) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text(stringResource(R.string.tab_spending), style = MaterialTheme.typography.headlineMedium)
            Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Text(runCatching { java.util.Currency.getInstance(s.currency).getSymbol(locale) }.getOrDefault(s.currency), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Text(stringResource(R.string.spending_empty_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                Text(stringResource(R.string.spending_empty_body), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                Button(onClick = onScanReceipt) { Text(stringResource(R.string.scan_receipt)) }
            }
        }
        return
    }

    var bulkDialog by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = s.selecting) { vm.selection.stop() }

    Column(Modifier.fillMaxSize()) {
    if (s.selecting) SelectionBar(
        count = s.selected.size, onClose = vm.selection::stop, onSelectAll = { vm.selection.selectAll(s.shown.map { it.id }) },
        windowInsets = WindowInsets(0),
    ) {
        val some = s.selected.isNotEmpty()
        OutlinedButton(onClick = { bulkDialog = "store" }, enabled = some, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.store)) }
        OutlinedButton(onClick = { bulkDialog = "date" }, enabled = some, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.date)) }
        OutlinedButton(
            onClick = { bulkDialog = "delete" }, enabled = some, modifier = Modifier.weight(1f),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text(stringResource(R.string.delete)) }
    }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (!s.selecting) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.tab_spending), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                app.example.pricetracker.SyncStatusAction()
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = vm::previous) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous_month)) }
                Text(
                    s.month.format(monthFormat).replaceFirstChar { it.titlecase(locale) }, style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                )
                IconButton(onClick = vm::next, enabled = !s.isCurrentMonth) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.next_month)) }
                if (!s.selecting) ShareTextButton {
                    val month = s.month.format(monthFormat).replaceFirstChar { it.titlecase(locale) }
                    val stores = s.byStore.map { ShareText.StoreSpendRow(s.storeNames[it.storeId].orEmpty(), it.cents, it.purchases) }
                    context.shareText(month, ShareText.spendingMonth(month, s.monthTotalCents, s.inMonth.size, stores, share.labels, share.money))
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                    Text(stringResource(R.string.spent_in_month, s.month.month.getDisplayName(TextStyle.FULL, locale)), style = MaterialTheme.typography.labelLarge)
                    Text(money(s.monthTotalCents), style = MaterialTheme.typography.displaySmall)
                    Text(
                        if (s.inMonth.isEmpty()) stringResource(R.string.no_purchases_this_month)
                        else stringResource(R.string.purchases_average, pluralStringResource(R.plurals.purchases_count, s.inMonth.size, s.inMonth.size), money(s.monthTotalCents / s.inMonth.size)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        item { MonthChart(s.series, money, locale) }
        if (s.byStore.isNotEmpty()) {
            item { Text(stringResource(R.string.by_store), style = MaterialTheme.typography.titleMedium) }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        val biggest = s.byStore.maxOf { it.cents }.coerceAtLeast(1)
                        s.byStore.forEachIndexed { i, store ->
                            if (i > 0) HorizontalDivider()
                            val chosen = s.storeFilter == store.storeId
                            val filterLabel = stringResource(R.string.show_store_purchases)
                            Column(
                                Modifier.fillMaxWidth()
                                    .selectable(selected = chosen, onClick = { vm.toggleStore(store.storeId) })
                                    .semantics { onClick(label = filterLabel, action = null) }
                                    .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, RoundedCornerShape(8.dp))
                                    .padding(horizontal = if (chosen) 8.dp else 0.dp, vertical = 10.dp),
                            ) {
                                Row {
                                    Text(s.storeNames[store.storeId] ?: stringResource(R.string.deleted_store), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    Text(money(store.cents), style = MaterialTheme.typography.titleSmall)
                                }
                                Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(3.dp))) {
                                    Box(Modifier.fillMaxHeight().fillMaxWidth(store.cents.toFloat() / biggest).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp)))
                                }
                                Text(pluralStringResource(R.plurals.purchases_count, store.purchases, store.purchases), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
        }
        if (s.inMonth.isNotEmpty()) {
            item { Text(stringResource(R.string.purchases), style = MaterialTheme.typography.titleMedium) }
            item(key = "purchase-filters") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterMenu(
                        label = s.storeFilter?.let { s.storeNames[it] ?: stringResource(R.string.deleted_store) } ?: stringResource(R.string.filter_store_any),
                        selected = s.storeFilter != null,
                        options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) +
                            s.byStore.map { it.storeId to (s.storeNames[it.storeId] ?: stringResource(R.string.deleted_store)) },
                        current = s.storeFilter, onPick = { id -> if (id == null) vm.clearStore() else if (id != s.storeFilter) vm.toggleStore(id) },
                    )
                    FilterMenu(
                        label = stringResource(R.string.sort_prefix, stringResource(purchaseSortLabel(s.sort))), selected = false,
                        options = PurchaseSort.entries.map { it to stringResource(purchaseSortLabel(it)) }, current = s.sort, onPick = vm::setSort,
                    )
                    if (s.storeFilter != null) ClearFiltersChip(vm::clearStore)
                }
            }
            items(s.shown, key = { it.id }) { purchase ->
                val picked = purchase.id in s.selected
                val toggle = { vm.selection.toggle(purchase.id) }
                Card(
                    modifier = Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (s.selecting) toggle() else onOpenPurchase(purchase.id) },
                        onLongClick = { if (s.selecting) toggle() else vm.selection.start(purchase.id) },
                        onLongClickLabel = stringResource(R.string.select_item),
                    ),
                    colors = CardDefaults.cardColors(containerColor = if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer),
                    border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (s.selecting) Checkbox(checked = picked, onCheckedChange = { toggle() })
                        Column(Modifier.weight(1f)) {
                            Text(s.storeNames[purchase.storeId] ?: stringResource(R.string.deleted_store), style = MaterialTheme.typography.titleMedium)
                            val lines = s.lineCounts[purchase.id] ?: 0
                            Text(
                                purchase.date.format(dayFormat) + " · " +
                                    if (purchase.source == "shopping") pluralStringResource(R.plurals.items_ticked, lines, lines) else pluralStringResource(R.plurals.lines_count, lines, lines),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SourceBadge(purchase.source)
                        Text(money(purchase.totalCents), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
    }

    val n = s.selected.size
    val closeBulk = { bulkDialog = null }
    if (n > 0) when (bulkDialog) {
        "store" -> BulkStoreDialog(
            pluralStringResource(R.plurals.bulk_purchase_store_title, n, n), s.stores, hint = stringResource(R.string.bulk_prices_follow),
            onDismiss = closeBulk, onApply = { closeBulk(); vm.setStore(s.selected, it) },
        )
        "date" -> DateDialog(s.today, onDismiss = closeBulk, title = pluralStringResource(R.plurals.bulk_purchase_date_title, n, n)) { closeBulk(); vm.setDate(s.selected, it) }
        "delete" -> {
            var deletePrices by remember { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = closeBulk, title = { Text(pluralStringResource(R.plurals.bulk_delete_purchases_title, n, n)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.bulk_delete_purchases_body))
                        Row(
                            Modifier.fillMaxWidth().toggleable(value = deletePrices, role = Role.Checkbox, onValueChange = { deletePrices = it }).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = deletePrices, onCheckedChange = null)
                            Text(stringResource(R.string.bulk_delete_purchase_prices), Modifier.padding(start = 12.dp))
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { closeBulk(); vm.delete(s.selected, deletePrices) }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = closeBulk) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

private fun purchaseSortLabel(s: PurchaseSort) = when (s) {
    PurchaseSort.DATE -> R.string.sort_date
    PurchaseSort.AMOUNT -> R.string.sort_amount
}

@Composable
private fun SourceBadge(source: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = if (source == "receipt") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.tertiaryContainer) {
        Text(
            stringResource(if (source == "receipt") R.string.source_receipt else R.string.source_shopping),
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = if (source == "receipt") MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

/** Bars for the last 12 months, the last one (the month shown) in the strong colour. Drawn on a Canvas, no chart library. */
@Composable
private fun MonthChart(series: List<MonthTotal>, money: (Long) -> String, locale: Locale) {
    val strong = MaterialTheme.colorScheme.primary
    val soft = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val grid = MaterialTheme.colorScheme.surfaceVariant
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val summary = stringResource(R.string.chart_summary, series.size, money(series.maxOfOrNull { it.cents } ?: 0))
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            val peak = series.maxByOrNull { it.cents }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.last_12_months), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                // The top of the chart has a value: the biggest month, named.
                if (peak != null && peak.cents > 0) Text(
                    stringResource(R.string.chart_peak, money(peak.cents), peak.month.month.getDisplayName(TextStyle.SHORT, locale)),
                    style = MaterialTheme.typography.labelMedium, color = label,
                )
            }
            Canvas(Modifier.fillMaxWidth().height(130.dp).padding(top = 8.dp).semantics { contentDescription = summary }) {
                val highest = series.maxOfOrNull { it.cents }?.coerceAtLeast(1) ?: 1L
                val slot = size.width / series.size
                val barWidth = slot * 0.6f
                val base = size.height
                drawLine(grid, Offset(0f, base), Offset(size.width, base), strokeWidth = 1.dp.toPx())
                // A faint line at the height of the biggest month, so the bars have a scale.
                drawLine(grid.copy(alpha = 0.6f), Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
                series.forEachIndexed { i, m ->
                    val h = if (m.cents == 0L) 1.dp.toPx() else (base * (m.cents.toFloat() / highest)).coerceAtLeast(3.dp.toPx())
                    drawRoundRect(
                        if (i == series.lastIndex) strong else soft,
                        topLeft = Offset(slot * i + (slot - barWidth) / 2, base - h), size = Size(barWidth, h), cornerRadius = CornerRadius(4.dp.toPx()),
                    )
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                series.forEachIndexed { i, m ->
                    Text(
                        m.month.month.getDisplayName(TextStyle.NARROW, locale), modifier = Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelSmall, color = if (i == series.lastIndex) strong else label,
                    )
                }
            }
        }
    }
}

// ---- purchase detail ----------------------------------------------------------------------------------------

/** The lines the search and filters leave, in the chosen order; [tags] and [categories] are those of the whole purchase. */
data class PurchaseLinesView(
    val shown: List<PurchaseLineRow>, val filters: PurchaseLineFilters, val sort: PurchaseLineSort, val group: GroupMode,
    val tags: List<String>, val categories: List<String>,
)

private fun lineSortLabel(s: PurchaseLineSort) = when (s) {
    PurchaseLineSort.NAME -> R.string.sort_name
    PurchaseLineSort.AMOUNT -> R.string.sort_amount
    PurchaseLineSort.RECEIPT -> R.string.sort_receipt_order
}

@HiltViewModel
class PurchaseDetailViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val purchases: PurchaseRepository,
    private val images: ReceiptImageStore,
    book: PriceBook,
    private val settings: SettingsRepository,
) : ViewModel() {
    val id: String = checkNotNull(handle["id"])
    val purchase = purchases.observe(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val lines = purchases.observeLines(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList<PurchaseLineSummary>())
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Search and filters are not saved; the sort and grouping are.
    private val filters = MutableStateFlow(PurchaseLineFilters())
    fun setQuery(q: String) { filters.value = filters.value.copy(query = q) }
    fun setCategory(c: String?) { filters.value = filters.value.copy(category = c) }
    fun setTag(t: String?) { filters.value = filters.value.copy(tag = t) }
    fun clearFilters() { filters.value = PurchaseLineFilters() }
    fun setSort(sort: PurchaseLineSort) { viewModelScope.launch { settings.setSort(SortKey.PURCHASE_LINES, sort) } }
    fun setGroup(mode: GroupMode) { viewModelScope.launch { settings.setGroup(GroupKey.PURCHASE_LINES, mode) } }
    private val locale = MutableStateFlow(Locale.ROOT)
    fun setLocale(l: Locale) { locale.value = l }

    val view = combine(lines, book.snapshot, filters, locale) { all, snap, f, loc ->
        val names = nameOrder(loc)
        val rows = all.mapIndexed { i, line -> PurchaseLineRow(i, line, line.productId?.let(snap.productById::get)) }
        val sort = snap.settings.sortOf(SortKey.PURCHASE_LINES, PurchaseLineSort.NAME)
        PurchaseLinesView(
            shown = filterPurchaseLines(rows, f, sort, names), filters = f, sort = sort,
            group = snap.settings.groupOf(GroupKey.PURCHASE_LINES),
            tags = rows.flatMap { it.product?.tags.orEmpty() }.distinct().sortedWith(names),
            categories = rows.mapNotNull { it.product?.category }.distinct().sortedWith(names),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    suspend fun photo() = images.load(id)

    private val saving = Mutex()

    /**
     * Saves a new quantity for one line at once. [change] gets the quantity as saved now, so quick repeated taps all count.
     */
    fun setQuantity(lineId: String, change: (Double) -> Double) {
        viewModelScope.launch {
            saving.withLock {
                val saved = purchases.observe(id).first() ?: return@withLock
                val draft = saved.toDraft(purchases.observeLines(id).first())
                val index = draft.lines.indexOfFirst { it.id == lineId }.takeIf { it >= 0 } ?: return@withLock
                val edited = draft.withQuantity(index, change(draft.lines[index].quantity)) ?: return@withLock
                purchases.update(id, draft, edited)
            }
        }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            purchases.delete(id)
            images.delete(id)
            onDone()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PurchaseDetailScreen(onBack: () -> Unit, onEdit: (String) -> Unit, vm: PurchaseDetailViewModel = hiltViewModel()) {
    val purchase by vm.purchase.collectAsStateWithLifecycle()
    val shown by vm.view.collectAsStateWithLifecycle()
    val viewLocale = currentLocale()
    LaunchedEffect(viewLocale) { vm.setLocale(viewLocale) }
    val listState = rememberLazyListState()
    val order = rememberNameOrder()
    val lines by vm.lines.collectAsStateWithLifecycle()
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    var showPhoto by remember { mutableStateOf(false) }
    var typingId by rememberSaveable { mutableStateOf<String?>(null) }
    val p = purchase
    val s = snap
    val locale = currentLocale()
    val dayFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val share = rememberShareTexts(p?.currency ?: "EUR")
    val photo by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, p?.photoVersion) {
        value = if (p?.photoVersion != null) vm.photo()?.asImageBitmap() else null
    }

    Scaffold(
        topBar = {
            BackTopBar(s?.storeById?.get(p?.storeId)?.name ?: "", onBack) {
                if (p != null) {
                    if (s != null) ShareTextButton {
                        val store = s.storeName(p.storeId)
                        val rows = lines.map { l ->
                            val q = when {
                                l.quantity == 1.0 -> null
                                l.quantity % 1.0 == 0.0 -> l.quantity.toLong().toString()
                                else -> formatAmount(l.quantity, locale)
                            }
                            val product = l.productId?.let(s.productById::get)
                            val unit = product?.takeIf { it.pricedPerUnit && q != null }?.let { unitLabel(it.packUnit) }
                            ShareText.PurchaseRow(l.label, q, l.lineCents, unit)
                        }
                        val shareMoney = { c: Long -> app.example.pricetracker.domain.Money.format(c, p.currency, locale) }
                        context.shareText(store, ShareText.purchase(store, dayFormat.format(p.date), rows, p.totalCents, share.labels, shareMoney))
                    }
                    IconButton(onClick = { onEdit(p.id) }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit_purchase)) }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete_purchase)) }
                }
            }
        },
    ) { pad ->
        if (p == null || s == null) return@Scaffold
        val money = rememberMoney(p.currency)
        val linesSum = lines.sumOf { it.lineCents }
        val draft = p.toDraft(lines)
        LazyColumn(Modifier.padding(pad).consumeWindowInsets(pad).imePadding(), state = listState, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                        Text(
                            p.date.format(dayFormat) + " · " + stringResource(if (p.source == "receipt") R.string.source_receipt_cap else R.string.source_shopping_cap),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(money(p.totalCents), style = MaterialTheme.typography.displaySmall)
                        Text(
                            pluralStringResource(R.plurals.lines_count, lines.size, lines.size) + " · " +
                                if (linesSum == p.totalCents) stringResource(R.string.lines_add_up) else stringResource(R.string.lines_sum_is, money(linesSum)),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            photo?.let { image ->
                item {
                    Card(onClick = { showPhoto = true }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            androidx.compose.foundation.Image(
                                image, contentDescription = stringResource(R.string.receipt_photo), contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier.size(width = 64.dp, height = 84.dp).clip(RoundedCornerShape(8.dp)),
                            )
                            Column {
                                Text(stringResource(R.string.receipt_photo_kept), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.receipt_photo_kept_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            item { Text(stringResource(R.string.receipt_lines), style = MaterialTheme.typography.titleMedium) }
            val v = shown
            if (v != null && lines.isNotEmpty()) {
                val f = v.filters
                item(key = SEARCH_ITEM_KEY) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Focused: scroll the field to the top so the matching items fill the space above the keyboard.
                        ListSearchField(f.query, vm::setQuery, stringResource(R.string.search_purchase_lines), listState = listState)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (v.categories.isNotEmpty()) FilterMenu(
                                label = f.category ?: stringResource(R.string.filter_category_any),
                                selected = f.category != null,
                                options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + v.categories.map { it to it },
                                current = f.category, onPick = vm::setCategory,
                            )
                            if (v.tags.isNotEmpty()) FilterMenu(
                                label = f.tag?.let { stringResource(R.string.filter_tag_value, it) } ?: stringResource(R.string.filter_tag_any),
                                selected = f.tag != null,
                                options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + v.tags.map { it to it },
                                current = f.tag, onPick = vm::setTag,
                            )
                            FilterMenu(
                                label = stringResource(R.string.sort_prefix, stringResource(lineSortLabel(v.sort))), selected = false,
                                options = PurchaseLineSort.entries.map { it to stringResource(lineSortLabel(it)) }, current = v.sort, onPick = vm::setSort,
                            )
                            GroupMenu(v.group, listOf(GroupMode.NONE, GroupMode.CATEGORY, GroupMode.TAG), vm::setGroup)
                            if (f.isActive) ClearFiltersChip(vm::clearFilters)
                        }
                    }
                }
                if (v.shown.isEmpty()) item(key = "no-matches") {
                    Text(stringResource(R.string.list_no_matches), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val groups = groupedBy(
                    v.group, v.shown, category = { it.product?.category }, tags = { it.product?.tags.orEmpty() },
                    order = order, onlyTag = f.tag,
                )
                groups.filter { it.items.isNotEmpty() }.forEach { group ->
                    if (v.group != GroupMode.NONE) item(key = "header-${group.key}") { GroupHeader(group) }
                    item(key = "lines-${group.key}") {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                group.items.forEachIndexed { pos, row ->
                                    val line = row.line
                                    val product = row.product
                                    if (pos > 0) HorizontalDivider()
                                    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(row.name, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                line.label + " · " + DecimalFormat("0.###", DecimalFormatSymbols(locale)).format(line.quantity) +
                                                    // A fractional quantity is a weight or volume: show the product's unit with it.
                                                    (if (line.quantity % 1.0 != 0.0) product?.packUnit?.let { " $it" }.orEmpty() else "") +
                                                    " × " + money(line.unitCents),
                                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            // Quantity edits go by the line's place in the purchase, not in this sorted view.
                                            LineQuantity(
                                                row.name, line.quantity, product?.pricedPerUnit == true, product?.packUnit,
                                                canSet = { draft.withQuantity(row.index, it) != null },
                                                onStep = { by -> vm.setQuantity(line.id) { it + by } },
                                                onType = { typingId = line.id },
                                            )
                                        }
                                        Text(money(line.lineCents), style = MaterialTheme.typography.titleSmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item { Text(stringResource(R.string.purchase_prices_kept_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        val typingIndex = lines.indexOfFirst { it.id == typingId }
        if (typingIndex >= 0) {
            val line = lines[typingIndex]
            QuantityDialog(
                s.productById[line.productId]?.name ?: line.label, line.quantity, whole = false, onDismiss = { typingId = null },
                onConfirm = { q -> vm.setQuantity(line.id) { q }; typingId = null },
                isAllowed = { draft.withQuantity(typingIndex, it) != null }, refused = stringResource(R.string.quantity_below_discount),
            )
        }
        if (confirmDelete) AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_purchase_title)) },
            text = { Text(stringResource(R.string.delete_purchase_body)) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(onBack) }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
        if (showPhoto) photo?.let { image ->
            AlertDialog(
                onDismissRequest = { showPhoto = false },
                text = { androidx.compose.foundation.Image(image, contentDescription = stringResource(R.string.receipt_photo), modifier = Modifier.fillMaxWidth()) },
                confirmButton = { TextButton(onClick = { showPhoto = false }) { Text(stringResource(R.string.ok)) } },
            )
        }
    }
}
