package app.example.pricetracker.receipt

import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.rememberPickerResults
import app.example.pricetracker.canCreate
import app.example.pricetracker.ProductChoiceText
import app.example.pricetracker.NoProductMatches
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import app.example.pricetracker.domain.receipt.AliasMatcher
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.DateDialog
import app.example.pricetracker.NameDialog
import app.example.pricetracker.PickerField
import app.example.pricetracker.PriceBook
import app.example.pricetracker.R
import app.example.pricetracker.Snapshot
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.AliasRepository
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ParserRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.domain.Money
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.Store
import app.example.pricetracker.domain.receipt.DraftLine
import app.example.pricetracker.domain.receipt.LineDecision
import app.example.pricetracker.domain.receipt.ParsedLine
import app.example.pricetracker.domain.receipt.ReceiptDraft
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.ui.OfferEndRow
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class ReceiptReviewViewModel @Inject constructor(
    private val session: ReceiptSession,
    private val book: PriceBook,
    private val catalog: CatalogRepository,
    private val aliases: AliasRepository,
    private val purchases: PurchaseRepository,
    private val images: ReceiptImageStore,
    private val parsers: ParserRepository,
) : ViewModel() {
    val draft = session.draft
    val skippedPages: Int get() = session.skippedPages
    val scannedLines: List<String> get() = session.lines
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** A ticked-list purchase at the same store and day: the receipt can replace it so spending is not doubled. */
    val shoppingTrip = MutableStateFlow<PurchaseSummary?>(null)
    val replaceShopping = MutableStateFlow(true)
    /** Set when a receipt with the same store, day and total was already saved. */
    val duplicate = MutableStateFlow<PurchaseSummary?>(null)
    val saving = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    /** True once saved or discarded, so the screen does not treat the emptied session as "nothing to review". */
    val finished = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            draft.filterNotNull().map { it.storeId to it.date }.distinctUntilChanged().collect { (store, date) ->
                shoppingTrip.value = store?.let { purchases.shoppingTripAt(it, date) }
            }
        }
    }

    private fun edit(block: (ReceiptDraft) -> ReceiptDraft) = draft.update { it?.let(block) }

    fun setStore(id: String?) {
        viewModelScope.launch {
            val remembered = id?.let { aliases.mapFor(it) }.orEmpty()
            val products = book.snapshot.first().products
            val known = aliases.knownTexts()
            edit { it.withStore(id, remembered, products, known) }
        }
    }

    fun createStore(name: String) { viewModelScope.launch { setStore(catalog.saveStore(Store("", name))) } }
    fun setDate(date: LocalDate) = edit { it.withDate(date) }
    fun setTotal(text: String) = edit { it.withTotal(Money.parseCents(text)) }
    fun decide(index: Int, decision: LineDecision) = edit { it.withDecision(index, decision) }

    fun setOffer(index: Int, isOffer: Boolean, offerEnd: LocalDate? = null) = edit { it.withOffer(index, isOffer, offerEnd) }

    fun setAliasTexts(index: Int, texts: List<String>) = edit { it.withAliasTexts(index, texts) }

    /** Corrects a misread quantity or amount; the unit price follows. */
    fun editAmounts(index: Int, quantity: Double, lineCents: Long) = edit { d ->
        val line = d.lines[index].parsed
        val q = if (quantity > 0) quantity else line.quantity
        d.withLine(index, line.copy(quantity = q, lineCents = lineCents, unitCents = (lineCents / q).roundToLong()))
    }

    fun save(confirmDuplicate: Boolean, onSaved: (String) -> Unit) {
        viewModelScope.launch {
            val d = draft.value ?: return@launch
            val store = d.storeId ?: return@launch
            val snap = book.snapshot.first()
            val total = d.totalCents ?: d.check.linesCents
            if (!confirmDuplicate) {
                purchases.duplicateOf(store, d.date, total)?.let { duplicate.value = it; return@launch }
            }
            saving.value = true
            try {
                val sold = { id: String -> snap.productById[id]?.pricedPerUnit == true }
                val plan = d.toSavePlan(snap.settings.currency, sold)
                val id = purchases.saveReceipt(plan, replaceShopping = shoppingTrip.value != null && replaceShopping.value)
                if (snap.settings.keepReceiptPhotos) session.imageUri?.let { runCatching { images.save(id, it) } }
                // "Use this parser for the store from now on", ticked on the choose-a-parser screen.
                session.assignParserId?.let { parser -> runCatching { parsers.assign(store, parser) } }
                finished.value = true
                session.clear()
                onSaved(id)
            } catch (e: Exception) {
                error.value = e.message ?: e.javaClass.simpleName
            } finally {
                saving.value = false
            }
        }
    }

    fun discard() { finished.value = true; session.clear() }
}

private fun plain(cents: Long) = BigDecimal(cents).movePointLeft(2).toPlainString()

private fun quantityText(q: Double, locale: Locale): String = DecimalFormat("0.###", DecimalFormatSymbols(locale)).format(q)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReceiptReviewScreen(
    onClose: () -> Unit,
    onSaved: (String) -> Unit,
    onViewPurchase: (String) -> Unit,
    vm: ReceiptReviewViewModel = hiltViewModel(),
) {
    val draft by vm.draft.collectAsStateWithLifecycle()
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val trip by vm.shoppingTrip.collectAsStateWithLifecycle()
    val replace by vm.replaceShopping.collectAsStateWithLifecycle()
    val duplicate by vm.duplicate.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val finished by vm.finished.collectAsStateWithLifecycle()

    var totalText by remember { mutableStateOf(draft?.totalCents?.let(::plain) ?: "") }
    var confirmDiscard by remember { mutableStateOf(false) }
    var editIndex by remember { mutableStateOf<Int?>(null) }
    var pickIndex by remember { mutableStateOf<Int?>(null) }
    var newIndex by remember { mutableStateOf<Int?>(null) }
    var newStore by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }
    var offerEndIndex by remember { mutableStateOf<Int?>(null) }
    var namesIndex by remember { mutableStateOf<Int?>(null) }

    BackHandler { confirmDiscard = true }
    val d = draft
    val s = snap
    if (d == null && !finished) LaunchedEffect(Unit) { onClose() }
    if (d == null || s == null) return

    val money = rememberMoney(s.settings.currency)
    val locale = currentLocale()
    val colors = LocalPriceColors.current
    val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }

    Scaffold(
        topBar = {
            app.example.pricetracker.ui.BackTopBar(stringResource(R.string.review_receipt), onBack = { confirmDiscard = true })
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (vm.skippedPages > 0) item {
                Text(stringResource(R.string.receipt_pages_skipped, vm.skippedPages), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                        // With nothing remembered yet (the first receipts), "remembered" would be a lie: say what to do instead.
                        Text(stringResource(if (d.autoMatchedCount > 0) R.string.remembered_from_earlier else R.string.match_first_receipts), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.lines_matched, d.autoMatchedCount, d.lines.size), style = MaterialTheme.typography.headlineSmall)
                        LinearProgressIndicator(
                            progress = { if (d.lines.isEmpty()) 0f else d.autoMatchedCount.toFloat() / d.lines.size },
                            color = MaterialTheme.colorScheme.onPrimary, trackColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.3f),
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        )
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PickerField(
                        label = stringResource(R.string.store), value = s.stores.firstOrNull { it.id == d.storeId }?.name ?: "",
                        options = s.stores.map { it.id to it.name }, onPick = vm::setStore,
                        createLabel = stringResource(R.string.new_store), onCreate = { newStore = true },
                    )
                    if (d.storeId == null && d.detectedStoreName != null) {
                        Text(stringResource(R.string.receipt_says_store, d.detectedStoreName!!), style = MaterialTheme.typography.bodySmall, color = colors.warning)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.weight(1f).clickable { pickDate = true }) {
                            OutlinedTextField(
                                value = dateFormat.format(d.date), onValueChange = {}, readOnly = true, enabled = false,
                                label = { Text(stringResource(R.string.date)) }, modifier = Modifier.fillMaxWidth(),
                                colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                                    disabledTextColor = MaterialTheme.colorScheme.onSurface, disabledBorderColor = MaterialTheme.colorScheme.outline,
                                    disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                        }
                        OutlinedTextField(
                            value = totalText, onValueChange = { totalText = it; vm.setTotal(it) }, singleLine = true,
                            label = { Text(stringResource(R.string.receipt_total_with_currency, s.settings.currency)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            item {
                val check = d.check
                val diff = check.differenceCents
                val (container, content) = when {
                    diff == 0L -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                    else -> colors.warningContainer to colors.onWarningContainer
                }
                Card(colors = CardDefaults.cardColors(containerColor = container, contentColor = content), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            diff == null -> stringResource(R.string.check_no_total, money(check.linesCents))
                            diff == 0L -> stringResource(R.string.check_adds_up)
                            diff > 0 -> stringResource(R.string.check_less, money(check.linesCents), money(diff))
                            else -> stringResource(R.string.check_more, money(check.linesCents), money(-diff))
                        },
                        modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            item { ScannedTextButton(vm.scannedLines) }
            item { Text(stringResource(R.string.receipt_lines), style = MaterialTheme.typography.titleMedium) }
            itemsIndexed(d.lines) { index, line ->
                LineCard(
                    line = line, products = s.productById, money = money, locale = locale,
                    canBeOffer = line.savesPrice { id -> s.productById[id]?.pricedPerUnit == true },
                    offerEndText = line.offerEnd?.let { dateFormat.format(maxOf(it, d.date)) },
                    onOffer = { vm.setOffer(index, it) },
                    onPickOfferEnd = { offerEndIndex = index },
                    onClearOfferEnd = { vm.setOffer(index, true) },
                    onChange = { editIndex = index },
                    onSkip = { vm.decide(index, LineDecision.Skip) },
                    onUndo = { vm.decide(index, LineDecision.Unresolved) },
                    onPickProduct = { pickIndex = index },
                    onNewProduct = { newIndex = index },
                    onSuggestion = { id -> vm.decide(index, LineDecision.Matched(id)) },
                    onNames = { namesIndex = index },
                )
            }
            trip?.let { t ->
                item {
                    Row(Modifier.fillMaxWidth().clickable { vm.replaceShopping.value = !replace }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = replace, onCheckedChange = { vm.replaceShopping.value = it })
                        Column(Modifier.padding(start = 4.dp)) {
                            Text(stringResource(R.string.replace_ticked_trip), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.replace_ticked_trip_hint, s.storeById[t.storeId]?.name ?: "", money(t.totalCents)),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item {
                Button(onClick = { vm.save(false, onSaved) }, enabled = d.canSave && !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text(
                        when {
                            d.storeId == null -> stringResource(R.string.save_needs_store)
                            d.unresolvedCount > 0 -> pluralStringResource(R.plurals.save_needs_product, d.unresolvedCount, d.unresolvedCount)
                            d.lines.none { it.decision !is LineDecision.Skip } -> stringResource(R.string.save_nothing_to_save)
                            else -> stringResource(R.string.save)
                        },
                    )
                }
            }
            item {
                Text(
                    stringResource(R.string.save_receipt_hint, money(d.totalCents ?: d.check.linesCents)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 16.dp),
                )
            }
        }
    }

    // ---- dialogs ------------------------------------------------------------------------------------------

    if (pickDate) DateDialog(d.date, onDismiss = { pickDate = false }, onPick = { vm.setDate(it); pickDate = false })
    offerEndIndex?.let { i ->
        d.lines.getOrNull(i)?.let { line ->
            DateDialog(
                maxOf(line.offerEnd ?: d.date, d.date), onDismiss = { offerEndIndex = null },
                onPick = { vm.setOffer(i, true, maxOf(it, d.date)); offerEndIndex = null },
            )
        }
    }
    if (newStore) NameDialog(stringResource(R.string.new_store), onDismiss = { newStore = false }, onSave = { vm.createStore(it); newStore = false })

    editIndex?.let { i ->
        d.lines.getOrNull(i)?.let { line ->
            LineEditDialog(
                line = line, products = s.products, currency = s.settings.currency, locale = locale,
                onDecide = { vm.decide(i, it) }, onAmounts = { q, cents -> vm.editAmounts(i, q, cents) },
                onDismiss = { editIndex = null },
            )
        }
    }
    namesIndex?.let { i ->
        d.lines.getOrNull(i)?.let { line ->
            LineNamesDialog(line.rememberedTexts, onDismiss = { namesIndex = null }, onSave = { vm.setAliasTexts(i, it); namesIndex = null })
        }
    }
    pickIndex?.let { i ->
        app.example.pricetracker.ProductPickerDialog(
            products = s.products, onDismiss = { pickIndex = null },
            onPick = { vm.decide(i, LineDecision.Matched(it)); pickIndex = null },
            onCreate = { vm.decide(i, LineDecision.NewProduct(it)); pickIndex = null },
        )
    }
    newIndex?.let { i ->
        d.lines.getOrNull(i)?.let { line ->
            NewProductDialog(initial = line.parsed.rawText, onDismiss = { newIndex = null }, onSave = { vm.decide(i, LineDecision.NewProduct(it)); newIndex = null })
        }
    }
    duplicate?.let { existing ->
        AlertDialog(
            onDismissRequest = { vm.duplicate.value = null },
            title = { Text(stringResource(R.string.receipt_duplicate_title)) },
            text = {
                Text(stringResource(
                    R.string.receipt_duplicate_body, s.storeById[existing.storeId]?.name ?: "", dateFormat.format(existing.date), money(existing.totalCents),
                ))
            },
            confirmButton = { TextButton(onClick = { vm.duplicate.value = null; vm.save(true, onSaved) }) { Text(stringResource(R.string.save_anyway)) } },
            dismissButton = {
                Row {
                    TextButton(onClick = { vm.duplicate.value = null }) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = { vm.duplicate.value = null; onViewPurchase(existing.id) }) { Text(stringResource(R.string.view_it)) }
                }
            },
        )
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.discard_receipt_title)) },
            text = { Text(stringResource(R.string.discard_receipt_body)) },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; vm.discard(); onClose() }) { Text(stringResource(R.string.discard)) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.keep_reviewing)) } },
        )
    }
    error?.let { message ->
        AlertDialog(
            onDismissRequest = { vm.error.value = null },
            text = { Text(stringResource(R.string.receipt_save_failed, message)) },
            confirmButton = { TextButton(onClick = { vm.error.value = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineCard(
    line: DraftLine, products: Map<String, Product>, money: (Long) -> String, locale: Locale,
    canBeOffer: Boolean, offerEndText: String?, onOffer: (Boolean) -> Unit, onPickOfferEnd: () -> Unit, onClearOfferEnd: () -> Unit,
    onChange: () -> Unit, onSkip: () -> Unit, onUndo: () -> Unit, onPickProduct: () -> Unit, onNewProduct: () -> Unit, onSuggestion: (String) -> Unit,
    onNames: () -> Unit,
) {
    val colors = LocalPriceColors.current
    val p = line.parsed
    val decision = line.decision
    val skipped = decision is LineDecision.Skip
    val unresolved = decision is LineDecision.Unresolved
    Card(
        colors = CardDefaults.cardColors(containerColor = if (skipped) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceContainer),
        border = if (unresolved) BorderStroke(2.dp, colors.warning) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        p.rawText.uppercase(locale), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textDecoration = if (skipped) TextDecoration.LineThrough else null,
                    )
                    when (decision) {
                        is LineDecision.Matched -> FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(products[decision.productId]?.name ?: "", style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.CenterVertically))
                            if (line.autoMatched) Badge(stringResource(R.string.badge_remembered), Modifier.align(Alignment.CenterVertically))
                        }
                        is LineDecision.NewProduct -> FlowRow(verticalArrangement = Arrangement.Center, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.new_product_named, decision.name), style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.CenterVertically))
                            Badge(stringResource(if (p.weighed) R.string.badge_by_weight else R.string.badge_new_product), Modifier.align(Alignment.CenterVertically))
                        }
                        LineDecision.Unresolved -> Text(stringResource(R.string.needs_a_product), style = MaterialTheme.typography.titleSmall, color = colors.warning)
                        LineDecision.Skip -> Text(stringResource(R.string.skipped_not_saved), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (p.discountCents > 0 && !skipped) {
                        Text(
                            if (canBeOffer && line.isOffer) stringResource(R.string.line_discount_offer, money(p.discountCents), money(line.recordCents))
                            else stringResource(R.string.line_discount, money(p.discountCents)),
                            style = MaterialTheme.typography.bodySmall, color = colors.cheapest,
                        )
                    }
                    line.aliasTexts?.takeIf { !skipped && !unresolved }?.let { names ->
                        Text(
                            if (names.isEmpty()) stringResource(R.string.line_not_remembered) else stringResource(R.string.line_remember_as, names.joinToString(", ")),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        money(p.netCents), style = MaterialTheme.typography.titleMedium,
                        textDecoration = if (skipped) TextDecoration.LineThrough else null,
                    )
                    Text(
                        if (p.weighed) stringResource(R.string.line_weighed, quantityText(p.quantity, locale), p.unit ?: "kg", money(p.unitCents ?: 0), p.unit ?: "kg")
                        else stringResource(R.string.line_qty_price, quantityText(p.quantity, locale), money(p.unitCents ?: p.lineCents)),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (unresolved && line.suggestions.isNotEmpty()) {
                Text(stringResource(R.string.looks_like), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    line.suggestions.forEach { sug ->
                        products[sug.productId]?.let { SuggestionChip(onClick = { onSuggestion(sug.productId) }, label = { Text(it.name) }) }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    skipped -> OutlinedButton(onClick = onUndo) { Text(stringResource(R.string.undo)) }
                    unresolved -> {
                        OutlinedButton(onClick = onPickProduct) { Text(stringResource(R.string.choose_a_product)) }
                        OutlinedButton(onClick = onNewProduct) { Text(stringResource(R.string.new_product)) }
                        TextButton(onClick = onSkip) { Text(stringResource(R.string.skip)) }
                    }
                    else -> {
                        OutlinedButton(onClick = onChange) { Text(stringResource(R.string.change)) }
                        TextButton(onClick = onSkip) { Text(stringResource(R.string.skip)) }
                        TextButton(onClick = onNames) { Text(stringResource(R.string.receipt_names)) }
                        if (canBeOffer) FilterChip(
                            selected = line.isOffer, onClick = { onOffer(!line.isOffer) },
                            label = { Text(stringResource(R.string.offer_price)) },
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                }
            }
            if (canBeOffer && line.isOffer) OfferEndRow(offerEndText, onPickOfferEnd, onClearOfferEnd)
        }
    }
}

@Composable
private fun Badge(text: String, modifier: Modifier = Modifier) {
    androidx.compose.material3.Surface(modifier = modifier, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
private fun NewProductDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial.lowercase().replaceFirstChar { it.uppercase() }) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.new_product)) },
        text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The names this line's product will be remembered by at this store: the printed text unless changed here. */
@Composable
private fun LineNamesDialog(initial: List<String>, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    var texts by remember { mutableStateOf(initial) }
    val valid = texts.all { it.isBlank() || AliasMatcher.keyOf(it) != null }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.receipt_names)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.line_names_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                texts.forEachIndexed { i, text ->
                    val bad = text.isNotBlank() && AliasMatcher.keyOf(text) == null
                    OutlinedTextField(
                        text, { new -> texts = texts.mapIndexed { j, old -> if (j == i) new else old } }, singleLine = true,
                        label = { Text(stringResource(R.string.receipt_text)) }, modifier = Modifier.fillMaxWidth(),
                        isError = bad, supportingText = if (bad) ({ Text(stringResource(R.string.receipt_text_invalid)) }) else null,
                        trailingIcon = {
                            IconButton(onClick = { texts = texts.filterIndexed { j, _ -> j != i } }) {
                                Icon(Icons.Filled.Close, stringResource(R.string.remove_receipt_name))
                            }
                        },
                    )
                }
                TextButton(onClick = { texts = texts + "" }) { Text(stringResource(R.string.add_another_name)) }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(texts) }, enabled = valid) { Text(stringResource(R.string.done)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Change what a line means or what it says: pick or create the product, correct the quantity and amount, or skip it. */
@Composable
private fun LineEditDialog(
    line: DraftLine, products: List<Product>, currency: String, locale: Locale,
    onDecide: (LineDecision) -> Unit, onAmounts: (Double, Long) -> Unit, onDismiss: () -> Unit,
) {
    val p = line.parsed
    var query by remember { mutableStateOf("") }
    var quantity by remember { mutableStateOf(quantityText(p.quantity, Locale.ROOT)) }
    var total by remember { mutableStateOf(plain(p.lineCents)) }
    val shown = rememberPickerResults(products, query)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_line)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.on_the_receipt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(p.rawText, style = MaterialTheme.typography.titleSmall)
                ListSearchField(query, { query = it }, stringResource(R.string.search_products))
                Column(Modifier.heightIn(max = 170.dp)) {
                    androidx.compose.foundation.lazy.LazyColumn {
                        items(shown, key = { it.id }) { product ->
                            ProductChoiceText(
                                product, Modifier.fillMaxWidth().clickable { onDecide(LineDecision.Matched(product.id)); onDismiss() }.padding(vertical = 8.dp),
                            )
                        }
                        if (shown.isEmpty() && query.isNotBlank()) item { NoProductMatches() }
                        if (canCreate(products, query)) item {
                            Text(
                                stringResource(R.string.create_named, query.trim()), color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.fillMaxWidth().clickable { onDecide(LineDecision.NewProduct(query.trim())); onDismiss() }.padding(vertical = 12.dp),
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        quantity, { quantity = it }, singleLine = true, modifier = Modifier.weight(1f),
                        label = { Text(stringResource(if (p.weighed) R.string.weight_with_unit else R.string.quantity, p.unit ?: "kg")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    OutlinedTextField(
                        total, { total = it }, singleLine = true, modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.line_total_with_currency, currency)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val q = quantity.replace(',', '.').toDoubleOrNull()
                val cents = Money.parseCents(total)
                if (q != null && cents != null) onAmounts(q, cents)
                onDismiss()
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onDecide(LineDecision.Skip); onDismiss() }) { Text(stringResource(R.string.skip_this_line)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
