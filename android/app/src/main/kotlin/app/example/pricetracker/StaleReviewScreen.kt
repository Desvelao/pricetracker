package app.example.pricetracker

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.ui.StoreRef
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.ui.GroupMenu
import app.example.pricetracker.ui.GroupHeader
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.data.repo.GroupKey
import kotlinx.coroutines.flow.MutableStateFlow
import app.example.pricetracker.ui.rememberNameOrder
import app.example.pricetracker.ui.FilterMenu
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.example.pricetracker.data.repo.PriceBulkEditor
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.SelectionState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.ui.ageText
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class StaleReviewViewModel @Inject constructor(
    book: PriceBook, private val prices: PriceRepository, private val bulk: PriceBulkEditor, private val settings: SettingsRepository,
) : ViewModel() {
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setGroup(mode: GroupMode) { viewModelScope.launch { settings.setGroup(GroupKey.STALE_REVIEW, mode) } }

    /** Only the prices of this store are shown (you re-check one shop at a time); null shows all. */
    val storeFilter = MutableStateFlow<String?>(null)

    /** Stale prices (by record id) selected to be confirmed together. */
    val selection = SelectionState<String>()

    fun confirmAll(recordIds: Set<String>, snap: Snapshot) {
        selection.stop()
        viewModelScope.launch { bulk.confirmStillCorrect(recordIds, snap.today) }
    }

    /**
     * "Still correct": appends a fresh record with the same price (records are append-only), so the age
     * restarts today. The record keeps its offer flag and its own pack size, and is marked source "review".
     */
    fun confirm(entry: PriceResolver.StaleEntry, snap: Snapshot) {
        viewModelScope.launch {
            val p = entry.price
            prices.add(entry.productId, p.storeId, p.cents, snap.settings.currency, snap.today, isOffer = p.isOffer, packSize = p.packSize, source = "review")
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun StaleReviewScreen(onBack: () -> Unit, onNewPrice: (productId: String, storeId: String) -> Unit, vm: StaleReviewViewModel = hiltViewModel()) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val s = snap
    val picking by vm.selection.keys.collectAsStateWithLifecycle()
    val chosenStore by vm.storeFilter.collectAsStateWithLifecycle()
    val all = s?.staleEntries.orEmpty()
    // A store with nothing left to check no longer filters.
    val storeFilter = chosenStore?.takeIf { id -> all.any { it.price.storeId == id } }
    val entries = all.filter { storeFilter == null || it.price.storeId == storeFilter }
    val staleIds = entries.map { it.price.recordId }
    val order = rememberNameOrder()
    val selecting = picking != null && staleIds.isNotEmpty()
    val selected = picking.orEmpty().intersect(staleIds.toSet())
    var confirmSelected by remember { mutableStateOf(false) }
    BackHandler(enabled = selecting) { vm.selection.stop() }
    Scaffold(topBar = {
        if (selecting) SelectionBar(count = selected.size, onClose = vm.selection::stop, onSelectAll = { vm.selection.selectAll(staleIds) }) {
            OutlinedButton(onClick = { confirmSelected = true }, enabled = selected.isNotEmpty(), modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.bulk_still_correct))
            }
        } else BackTopBar(stringResource(R.string.recheck_prices), onBack)
    }) { pad ->
        if (s == null) return@Scaffold
        val money = rememberMoney(s.settings.currency)
        val colors = LocalPriceColors.current
        if (all.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad).padding(32.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("✓", Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.all_fresh), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.all_fresh_hint, s.settings.staleDays), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            return@Scaffold
        }
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text(
                    pluralStringResource(R.plurals.stale_intro, entries.size, entries.size, s.settings.staleDays),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val stores = all.map { it.price.storeId }.distinct().mapNotNull { s.storeById[it] }.sortedWith { a, b -> order.compare(a.name, b.name) }
            val modes = listOf(GroupMode.NONE, GroupMode.STORE)
            val mode = s.settings.groupOf(GroupKey.STALE_REVIEW)
            item(key = "view") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (stores.size > 1) FilterMenu(
                        label = storeFilter?.let { s.storeById[it]?.name } ?: stringResource(R.string.filter_store_any),
                        selected = storeFilter != null,
                        options = listOf<Pair<String?, String>>(null to stringResource(R.string.filter_any)) + stores.map { it.id to it.name },
                        current = storeFilter, onPick = { vm.storeFilter.value = it },
                    )
                    GroupMenu(mode, modes, vm::setGroup)
                }
            }
            // Oldest first inside each store, as in the ungrouped list.
            val groups = groupedBy(
                mode, entries, category = { null }, tags = { emptyList() }, order = order,
                store = { e -> StoreRef(e.price.storeId, s.storeById[e.price.storeId]?.name ?: "") },
            )
            groups.forEach { group ->
            if (mode != GroupMode.NONE) item(key = "header-${group.key}") { GroupHeader(group) }
            items(group.items, key = { it.price.recordId }) { entry ->
                val product = s.productById[entry.productId] ?: return@items
                val storeName = s.storeById[entry.price.storeId]?.name ?: ""
                val id = entry.price.recordId
                val picked = id in selected
                Card(
                    modifier = Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (selecting) vm.selection.toggle(id) },
                        onLongClick = { if (selecting) vm.selection.toggle(id) else vm.selection.start(id) },
                        onLongClickLabel = stringResource(R.string.select_item),
                    ),
                    colors = CardDefaults.cardColors(containerColor = if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer),
                    border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (selecting) Checkbox(checked = picked, onCheckedChange = { vm.selection.toggle(id) }, modifier = Modifier.padding(end = 8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(product.name, style = MaterialTheme.typography.titleMedium)
                                Text("$storeName · ${ageText(entry.price.recordedOn, s.today)}", style = MaterialTheme.typography.bodySmall, color = colors.warning)
                            }
                            Text(money(entry.price.cents), style = MaterialTheme.typography.titleMedium)
                        }
                        if (!selecting) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { vm.confirm(entry, s) }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.still_price, money(entry.price.cents)))
                            }
                            OutlinedButton(onClick = { onNewPrice(entry.productId, entry.price.storeId) }, modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.new_price))
                            }
                        }
                    }
                }
            }
            }
        }
        val n = selected.size
        if (confirmSelected && n > 0) AlertDialog(
            onDismissRequest = { confirmSelected = false }, title = { Text(pluralStringResource(R.plurals.bulk_still_title, n, n)) },
            text = { Text(stringResource(R.string.bulk_still_body)) },
            confirmButton = { TextButton(onClick = { confirmSelected = false; vm.confirmAll(selected, s) }) { Text(stringResource(R.string.confirm)) } },
            dismissButton = { TextButton(onClick = { confirmSelected = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
