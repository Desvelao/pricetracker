package app.example.pricetracker

import app.example.pricetracker.ui.rememberNameOrder
import app.example.pricetracker.data.repo.sortOf
import app.example.pricetracker.data.repo.SortKey
import app.example.pricetracker.data.repo.SettingsRepository
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.res.pluralStringResource
import app.example.pricetracker.data.repo.PriceBulkEditor
import app.example.pricetracker.ui.BulkStoreDialog
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.SelectionState
import java.time.LocalDate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import app.example.pricetracker.ui.shareText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.MergeResult
import app.example.pricetracker.data.repo.ProductMerger
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.domain.RemoteMatcher
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.ui.HistoryStore
import app.example.pricetracker.ui.PriceHistoryChart
import app.example.pricetracker.ui.PriceStatsCard
import app.example.pricetracker.ui.ProductPhoto
import app.example.pricetracker.ui.ageText
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The order of a product's prices by store. */
enum class ProductStoreSort { PRICE, UNIT_PRICE }

@HiltViewModel
class ProductDetailViewModel @Inject constructor(
    handle: SavedStateHandle,
    book: PriceBook,
    private val catalog: CatalogRepository,
    private val prices: PriceRepository,
    private val merger: ProductMerger,
    private val bulk: PriceBulkEditor,
    private val settings: SettingsRepository,
    private val links: app.example.pricetracker.data.repo.ProductLinkRepository,
    private val gate: SyncGate,
) : ViewModel() {
    val productId: String = checkNotNull(handle["id"])

    /** This account's feeds and rules (sync build; empty offline): which feeds share this product. */
    val feedSetup = gate.feedSetup.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), app.example.pricetracker.domain.FeedSetup.EMPTY)
    fun setInFeed(feedId: String, on: Boolean) { viewModelScope.launch { gate.setProductsInFeed(feedId, listOf(productId), on) } }

    /** Whether a followed feed's product counts for this one (creates or updates the link). */
    fun setFeedIncluded(remoteProductId: String, author: String, included: Boolean) {
        viewModelScope.launch { links.set(productId, remoteProductId, author, included) }
    }
    fun unlinkFeed(linkId: String) { viewModelScope.launch { links.unlink(linkId) } }
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun setStoreSort(sort: ProductStoreSort) { viewModelScope.launch { settings.setSort(SortKey.PRODUCT_STORES, sort) } }

    fun deleteRecord(id: String) { viewModelScope.launch { prices.delete(id) } }

    /** Price records selected for a bulk action. */
    val selection = SelectionState<String>()
    fun deleteRecords(ids: Set<String>) = onSelected { bulk.delete(ids) }
    fun setOffer(ids: Set<String>, isOffer: Boolean) = onSelected { bulk.setOffer(ids, isOffer) }
    fun moveRecords(ids: Set<String>, storeId: String) = onSelected { bulk.moveToStore(ids, storeId) }
    fun setRecordDate(ids: Set<String>, date: LocalDate) = onSelected { bulk.setDate(ids, date) }
    private fun onSelected(action: suspend () -> Unit) {
        selection.stop()
        viewModelScope.launch { action() }
    }
    fun setFavourite(on: Boolean) { viewModelScope.launch { catalog.setFavourite(productId, on) } }
    suspend fun affectedRecords() = catalog.recordsAffectedByProduct(productId)
    /** Merges [dropId] into this product. Null when it could not be merged. */
    suspend fun mergeDuplicate(dropId: String) = merger.merge(productId, dropId)
    fun deleteProduct(onDone: () -> Unit) { viewModelScope.launch { catalog.deleteProduct(productId); onDone() } }
}

private sealed interface MergeStep {
    data object Pick : MergeStep
    data class Confirm(val id: String, val name: String) : MergeStep
    data class Done(val result: MergeResult?) : MergeStep
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProductDetailScreen(
    onBack: () -> Unit,
    onAddPrice: (productId: String) -> Unit,
    onEditRecord: (productId: String, recordId: String) -> Unit,
    onEditProduct: (String) -> Unit,
    onOpenHistory: (String) -> Unit,
    vm: ProductDetailViewModel = hiltViewModel(),
) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val s = snap
    val product = s?.productById?.get(vm.productId)
    var confirmDelete by remember { mutableStateOf(false) }
    var affected by remember { mutableIntStateOf(0) }
    var recordToDelete by remember { mutableStateOf<String?>(null) }
    val sortByUnit = s?.settings?.sortOf(SortKey.PRODUCT_STORES, ProductStoreSort.PRICE) == ProductStoreSort.UNIT_PRICE
    val order = rememberNameOrder()
    var mergeStep by remember { mutableStateOf<MergeStep?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(confirmDelete) { if (confirmDelete) affected = vm.affectedRecords() }
    val picking by vm.selection.keys.collectAsStateWithLifecycle()
    val selecting = picking != null && product != null
    // Only this user's own records can be selected: feed prices are read-only.
    val recordIds = s?.recordsByProduct?.get(vm.productId).orEmpty().map { it.id }.filterNot(RemoteMatcher::isRemoteRecord)
    // A record deleted meanwhile (by sync) is no longer selected.
    val selected = picking.orEmpty().intersect(recordIds.toSet())
    var bulkDialog by remember { mutableStateOf<String?>(null) }
    var feedDialog by remember { mutableStateOf(false) }
    var feedsDialog by remember { mutableStateOf(false) }
    val feedSetup by vm.feedSetup.collectAsStateWithLifecycle()
    BackHandler(enabled = selecting) { vm.selection.stop() }
    val favouriteLabel = stringResource(R.string.add_to_favourites)
    val unfavouriteLabel = stringResource(R.string.remove_from_favourites)
    val context = androidx.compose.ui.platform.LocalContext.current
    val share = app.example.pricetracker.ui.rememberShareTexts(s?.settings?.currency ?: "EUR")

    Scaffold(topBar = {
        if (selecting) SelectionBar(count = selected.size, onClose = vm.selection::stop, onSelectAll = { vm.selection.selectAll(recordIds) }) {
            val some = selected.isNotEmpty()
            if (s != null && product != null) app.example.pricetracker.ui.ShareTextButton {
                val picked = s.recordsByProduct[product.id].orEmpty().filter { it.id in selected }
                if (picked.isNotEmpty()) context.shareText(product.name, share.records(s, product, picked))
            }
            OutlinedButton(onClick = { bulkDialog = "offer" }, enabled = some, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.bulk_offer_button), maxLines = 1) }
            OutlinedButton(onClick = { bulkDialog = "store" }, enabled = some, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.store), maxLines = 1) }
            OutlinedButton(onClick = { bulkDialog = "date" }, enabled = some, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.date), maxLines = 1) }
            OutlinedButton(
                onClick = { bulkDialog = "delete" }, enabled = some, modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.delete), maxLines = 1) }
        } else BackTopBar(product?.name ?: "", onBack) {
            if (product != null) IconButton(onClick = { vm.setFavourite(!product.favourite) }) {
                Text(
                    if (product.favourite) "★" else "☆", style = MaterialTheme.typography.titleLarge,
                    color = if (product.favourite) LocalPriceColors.current.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics {
                        contentDescription = if (product.favourite) unfavouriteLabel else favouriteLabel
                    },
                )
            }
            IconButton(onClick = { onEditProduct(vm.productId) }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit_product)) }
            // Delete is not next to Edit: it sits in the overflow menu (and still asks first).
            var menu by remember { mutableStateOf(false) }
            androidx.compose.foundation.layout.Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.more_actions)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    // Followed feeds (sync flavour): which of their products count for this one.
                    if (s != null && (s.remote.products.isNotEmpty() || s.remoteMatches.containsKey(vm.productId))) DropdownMenuItem(
                        text = { Text(stringResource(R.string.feed_prices)) },
                        onClick = { menu = false; feedDialog = true },
                    )
                    // Own feeds (sync flavour): share this product in them.
                    if (feedSetup.feeds.isNotEmpty()) DropdownMenuItem(
                        text = { Text(stringResource(R.string.product_feeds_title)) },
                        onClick = { menu = false; feedsDialog = true },
                    )
                    if (s != null && product != null) DropdownMenuItem(
                        text = { Text(stringResource(R.string.share_as_text)) },
                        leadingIcon = { Icon(Icons.Filled.Share, null) },
                        onClick = { menu = false; context.shareText(product.name, share.product(s, product)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete_product), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Filled.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; confirmDelete = true },
                    )
                }
            }
        }
    }) { pad ->
        if (s == null || product == null) return@Scaffold
        val money = rememberMoney(s.settings.currency)
        val colors = LocalPriceColors.current
        val current = s.currentByProduct[product.id].orEmpty()
        val head = PriceResolver.headline(current)
        val records = s.recordsByProduct[product.id].orEmpty()
        val locale = currentLocale()
        val dateFmt = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }

        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (product.hasPhoto) ProductPhoto(product, Modifier.fillMaxWidth().height(200.dp), corner = 20.dp, description = stringResource(R.string.photo_of, product.name))
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text(stringResource(R.string.lowest_current_price), style = MaterialTheme.typography.labelLarge)
                    if (head == null) {
                        Text(stringResource(R.string.no_price_yet), style = MaterialTheme.typography.headlineSmall)
                    } else {
                        Text(money(head.cents), style = MaterialTheme.typography.displaySmall)
                        val unit = PriceResolver.unitPriceCents(head.cents, product.packSize, product.packUnit)
                        Text(
                            listOfNotNull(
                                s.storeName(head.storeId), ageText(head.recordedOn, s.today),
                                unit?.let { stringResource(R.string.unit_price, money(it.cents), it.perUnit) },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
            val meta = listOfNotNull(
                product.brand, product.packSize?.let { "${trim(it)} ${product.packUnit ?: ""}".trim() }, product.category,
                product.tags.takeIf { it.isNotEmpty() }?.joinToString(" "),
            ).joinToString(" · ")
            if (meta.isNotBlank()) Text(meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
            product.notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

            val rowsInfo = current.map { c -> c to PriceResolver.unitPrice(c, product) }
            val ordered = if (sortByUnit) rowsInfo.sortedWith(compareBy<Pair<CurrentPrice, PriceResolver.UnitPrice?>> { it.second == null }.thenBy { it.second?.cents ?: 0L }.thenBy { it.first.cents }) else rowsInfo
            val bestUnit = rowsInfo.mapNotNull { it.second?.cents }.takeIf { it.size >= 2 }?.min()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.prices_by_store), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (rowsInfo.any { it.second != null }) {
                    FilterChip(selected = !sortByUnit, onClick = { vm.setStoreSort(ProductStoreSort.PRICE) }, label = { Text(stringResource(R.string.sort_by_price)) })
                    FilterChip(selected = sortByUnit, onClick = { vm.setStoreSort(ProductStoreSort.UNIT_PRICE) }, label = { Text(stringResource(R.string.sort_by_unit_price)) })
                }
            }
            if (current.isEmpty()) Text(stringResource(R.string.no_price_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ordered.forEach { (c, unit) ->
                    val isHeadline = c.storeId == head?.storeId
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.storeName(c.storeId), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    listOfNotNull(
                                        ageText(c.recordedOn, s.today),
                                        if (c.stale) stringResource(R.string.stale) else null,
                                        if (c.isOffer) stringResource(R.string.offer) else null,
                                        c.packSize?.let { stringResource(R.string.pack_override, "${trim(it)} ${product.packUnit ?: ""}".trim()) },
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = if (c.stale) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(money(c.cents), style = MaterialTheme.typography.titleMedium, color = if (isHeadline) colors.cheapest else MaterialTheme.colorScheme.onSurface)
                                if (unit != null) {
                                    val best = bestUnit != null && unit.cents == bestUnit
                                    Text(
                                        stringResource(R.string.unit_price, money(unit.cents), unit.perUnit) + if (best) " · " + stringResource(R.string.best_per_unit, unit.perUnit) else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (best) colors.cheapest else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (bestUnit != null && head != null && rowsInfo.firstOrNull { it.second?.cents == bestUnit }?.first?.storeId != head.storeId) {
                Text(stringResource(R.string.unit_vs_pack_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // A line needs two dates for the same store; with fewer the chart would only show loose dots.
            if (records.groupBy { it.storeId }.any { (_, l) -> l.map { it.recordedOn }.distinct().size >= 2 }) {
                val stores = records.map { it.storeId }.distinct().map { id -> HistoryStore(id, s.storeName(id)) }.sortedWith { a, b -> order.compare(a.name, b.name) }
                Text(stringResource(R.string.history), style = MaterialTheme.typography.titleMedium)
                PriceHistoryChart(records, stores, null, money, locale)
                PriceStatsCard(records, null, money, locale, compact = true)
                TextButton(onClick = { onOpenHistory(product.id) }) { Text(stringResource(R.string.full_history)) }
            }

            Text(stringResource(R.string.records), style = MaterialTheme.typography.titleMedium)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                Column {
                    records.forEachIndexed { i, r ->
                        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        val picked = r.id in selected
                        val remote = RemoteMatcher.isRemoteRecord(r.id)
                        val selectLabel = stringResource(R.string.select_item)
                        Row(
                            Modifier.fillMaxWidth()
                                .background(if (picked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .then(if (remote) Modifier else Modifier.combinedClickable(
                                    onClick = { if (selecting) vm.selection.toggle(r.id) },
                                    onLongClick = { if (selecting) vm.selection.toggle(r.id) else vm.selection.start(r.id) },
                                    onLongClickLabel = selectLabel,
                                ))
                                .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selecting && !remote) Checkbox(checked = picked, onCheckedChange = { vm.selection.toggle(r.id) }, modifier = Modifier.padding(end = 8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${dateFmt.format(r.recordedOn)} · ${s.storeName(r.storeId)}")
                                if (r.isOffer) Text(stringResource(R.string.offer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                r.recordedBy?.let { who ->
                                    val text = r.deviceName?.takeIf { it.isNotBlank() }?.let { d -> stringResource(R.string.record_by_device, who, d) } ?: stringResource(R.string.record_by, who)
                                    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Text(money(r.cents), style = MaterialTheme.typography.titleSmall)
                            if (!selecting && !remote) {
                                IconButton(onClick = { onEditRecord(product.id, r.id) }) { Icon(Icons.Filled.Edit, stringResource(R.string.edit_price)) }
                                IconButton(onClick = { recordToDelete = r.id }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete_price)) }
                            }
                        }
                    }
                }
            }
            Button(onClick = { onAddPrice(product.id) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_price)) }
            ProductReceiptNames(product.id, s)
            TextButton(onClick = { mergeStep = MergeStep.Pick }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.merge_product)) }
            Column(Modifier.height(16.dp)) {}
        }

        if (feedsDialog) ProductFeedsDialog(product.id, feedSetup, s.ownStoresByProduct, vm::setInFeed) { feedsDialog = false }

        if (feedDialog) FeedPricesDialog(
            snapshot = s, productId = product.id, onDismiss = { feedDialog = false },
            onInclude = vm::setFeedIncluded, onUnlink = vm::unlinkFeed,
        )

        when (val step = mergeStep) {
            null -> Unit
            MergeStep.Pick -> ProductPickerDialog(
                products = s.products.filter { it.id != product.id }, title = stringResource(R.string.merge_pick_title),
                onDismiss = { mergeStep = null },
                onPick = { id -> mergeStep = MergeStep.Confirm(id, s.productById[id]?.name ?: "") },
            )
            is MergeStep.Confirm -> AlertDialog(
                onDismissRequest = { mergeStep = null },
                title = { Text(stringResource(R.string.merge_confirm_title, step.name, product.name)) },
                text = { Text(stringResource(R.string.merge_confirm_text, product.name, step.name)) },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch {
                            mergeStep = MergeStep.Done(vm.mergeDuplicate(step.id))
                        }
                    }) { Text(stringResource(R.string.merge_action)) }
                },
                dismissButton = { TextButton(onClick = { mergeStep = null }) { Text(stringResource(R.string.cancel)) } },
            )
            is MergeStep.Done -> AlertDialog(
                onDismissRequest = { mergeStep = null },
                text = { Text(step.result?.let { m -> stringResource(R.string.merge_done, m.prices, m.barcodes, m.tags, m.listItems) } ?: stringResource(R.string.merge_failed)) },
                confirmButton = { TextButton(onClick = { mergeStep = null }) { Text(stringResource(R.string.ok)) } },
            )
        }

        val n = selected.size
        val closeBulk = { bulkDialog = null }
        if (n > 0) when (bulkDialog) {
            "offer" -> AlertDialog(
                onDismissRequest = closeBulk, title = { Text(pluralStringResource(R.plurals.bulk_offer_title, n, n)) },
                text = {
                    Column {
                        TextButton(onClick = { closeBulk(); vm.setOffer(selected, true) }) { Text(stringResource(R.string.bulk_mark_offer)) }
                        TextButton(onClick = { closeBulk(); vm.setOffer(selected, false) }) { Text(stringResource(R.string.bulk_mark_regular)) }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = closeBulk) { Text(stringResource(R.string.cancel)) } },
            )
            "store" -> BulkStoreDialog(
                pluralStringResource(R.plurals.bulk_price_store_title, n, n), s.stores.map { it.id to it.name }, hint = null,
                onDismiss = closeBulk, onApply = { closeBulk(); vm.moveRecords(selected, it) },
            )
            "date" -> DateDialog(s.today, onDismiss = closeBulk, title = pluralStringResource(R.plurals.bulk_price_date_title, n, n)) { closeBulk(); vm.setRecordDate(selected, it) }
            "delete" -> AlertDialog(
                onDismissRequest = closeBulk, title = { Text(pluralStringResource(R.plurals.bulk_delete_prices_title, n, n)) },
                text = { Text(stringResource(R.string.bulk_delete_prices_body)) },
                confirmButton = { TextButton(onClick = { closeBulk(); vm.deleteRecords(selected) }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = closeBulk) { Text(stringResource(R.string.cancel)) } },
            )
        }

        if (confirmDelete) AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.delete_product_title, product.name)) },
            text = { Text(pluralStringResource(R.plurals.delete_affects_records, affected, affected)) },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteProduct(onBack) }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        )
        recordToDelete?.let { id ->
            AlertDialog(
                onDismissRequest = { recordToDelete = null },
                title = { Text(stringResource(R.string.delete_price)) },
                confirmButton = { TextButton(onClick = { vm.deleteRecord(id); recordToDelete = null }) { Text(stringResource(R.string.delete)) } },
                dismissButton = { TextButton(onClick = { recordToDelete = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

private fun trim(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()
