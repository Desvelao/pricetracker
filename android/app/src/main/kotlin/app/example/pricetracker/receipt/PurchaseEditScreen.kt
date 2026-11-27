package app.example.pricetracker.receipt

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.SelectionState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.DateDialog
import app.example.pricetracker.NameDialog
import app.example.pricetracker.PickerField
import app.example.pricetracker.PriceBook
import app.example.pricetracker.ProductPickerDialog
import app.example.pricetracker.R
import app.example.pricetracker.Snapshot
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.domain.EditLine
import app.example.pricetracker.domain.LineAmounts
import app.example.pricetracker.domain.Money
import app.example.pricetracker.domain.PurchaseDraft
import app.example.pricetracker.domain.PurchaseLineSummary
import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.Store
import app.example.pricetracker.domain.receipt.ProductRef
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.LineQuantity
import app.example.pricetracker.ui.QuantityDialog
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.math.BigDecimal
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PurchaseEditState(val original: PurchaseDraft, val draft: PurchaseDraft, val source: String, val currency: String) {
    val changed: Boolean get() = draft != original
}

@HiltViewModel
class PurchaseEditViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val purchases: PurchaseRepository,
    private val catalog: CatalogRepository,
    book: PriceBook,
) : ViewModel() {
    private val id: String = checkNotNull(handle["id"])
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    /** Loaded once: later changes in the database do not move the fields under the user's fingers. */
    val state = MutableStateFlow<PurchaseEditState?>(null)
    val saving = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            val p = purchases.observe(id).filterNotNull().first()
            val draft = p.toDraft(purchases.observeLines(id).first())
            state.value = PurchaseEditState(draft, draft, p.source, p.currency)
        }
    }

    /** Lines selected for removal, by position: lines not yet saved have no id. */
    val selection = SelectionState<Int>()

    /** Any change ends the selection, since it may move the lines. */
    fun edit(block: (PurchaseDraft) -> PurchaseDraft) {
        selection.stop()
        state.update { it?.copy(draft = block(it.draft)) }
    }

    fun createStore(name: String) {
        viewModelScope.launch {
            val storeId = catalog.saveStore(Store("", name))
            edit { it.copy(storeId = storeId) }
        }
    }

    fun save(onSaved: () -> Unit) {
        val s = state.value ?: return
        if (!s.draft.canSave || saving.value) return
        saving.value = true
        viewModelScope.launch {
            try {
                purchases.update(id, s.original, s.draft)
                onSaved()
            } catch (e: Exception) {
                error.value = e.message ?: e.javaClass.simpleName
                saving.value = false
            }
        }
    }
}

/** A saved purchase and its lines as an unchanged draft. */
internal fun PurchaseSummary.toDraft(lines: List<PurchaseLineSummary>) = PurchaseDraft(
    storeId, date, totalCents,
    lines.map { EditLine(it.id, it.productId?.let(ProductRef::Existing), it.label, it.quantity, it.unitCents, it.lineCents) },
)

private fun plainCents(cents: Long) = BigDecimal(cents).movePointLeft(2).toPlainString()

/** Like [Money.parseCents], but zero is allowed: a line or a purchase can end up free. */
private fun parsePaid(text: String): Long? =
    Money.parseCents(text) ?: if (text.trim().replace(',', '.').toBigDecimalOrNull()?.signum() == 0) 0L else null

private fun parseQuantity(text: String): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it <= 1_000_000 }

private fun formatQuantity(q: Double, locale: Locale): String = DecimalFormat("0.###", DecimalFormatSymbols(locale)).format(q)

/** The line being edited in the dialog; [index] is null for a line not yet added. */
private data class LineTarget(val index: Int?, val line: EditLine)

private fun productName(line: EditLine, snap: Snapshot): String = when (val ref = line.product) {
    is ProductRef.Existing -> snap.productById[ref.productId]?.name ?: line.label
    is ProductRef.New -> ref.name
    null -> line.label
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PurchaseEditScreen(onClose: () -> Unit, vm: PurchaseEditViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }
    var newStore by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<LineTarget?>(null) }
    var typing by rememberSaveable { mutableStateOf<Int?>(null) }
    val locale = currentLocale()
    val dayFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val st = state
    val s = snap

    val leave = { if (state?.changed == true) confirmDiscard = true else onClose() }
    BackHandler(enabled = st?.changed == true) { confirmDiscard = true }
    val picking by vm.selection.keys.collectAsStateWithLifecycle()
    val selecting = picking != null && st != null
    val selected = picking.orEmpty()
    // Composed after the discard handler, so back leaves the selection first.
    BackHandler(enabled = selecting) { vm.selection.stop() }

    Scaffold(
        topBar = {
            if (selecting) SelectionBar(
                count = selected.size, onClose = vm.selection::stop,
                onSelectAll = { vm.selection.selectAll(st.draft.lines.indices.toList()) },
            ) {
                OutlinedButton(
                    onClick = { vm.edit { it.remove(selected) } }, enabled = selected.isNotEmpty(), modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(stringResource(R.string.bulk_remove)) }
            } else BackTopBar(stringResource(R.string.edit_purchase), leave) {
                TextButton(onClick = { vm.save(onClose) }, enabled = st != null && st.changed && st.draft.canSave && !saving) {
                    Text(stringResource(R.string.save))
                }
            }
        },
    ) { pad ->
        if (st == null || s == null) return@Scaffold
        val draft = st.draft
        val money = rememberMoney(st.currency)
        var totalText by remember { mutableStateOf(draft.totalCents?.let(::plainCents) ?: "") }
        // Follow the total when line changes move it, without rewriting what is being typed.
        LaunchedEffect(draft.totalCents) {
            if (parsePaid(totalText) != draft.totalCents) totalText = draft.totalCents?.let(::plainCents) ?: ""
        }

        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (st.source == "shopping") item {
                Text(stringResource(R.string.purchase_shopping_edit_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                PickerField(
                    label = stringResource(R.string.store), value = s.storeById[draft.storeId]?.name ?: stringResource(R.string.deleted_store),
                    options = s.stores.map { it.id to it.name }, onPick = { id -> vm.edit { it.copy(storeId = id) } },
                    createLabel = stringResource(R.string.new_store), onCreate = { newStore = true },
                )
            }
            item {
                Box(Modifier.fillMaxWidth().clickable { pickDate = true }) {
                    OutlinedTextField(
                        value = draft.date.format(dayFormat), onValueChange = {}, readOnly = true, enabled = false,
                        label = { Text(stringResource(R.string.date)) }, modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            disabledTextColor = MaterialTheme.colorScheme.onSurface, disabledBorderColor = MaterialTheme.colorScheme.outline,
                            disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
            item {
                Column {
                    OutlinedTextField(
                        value = totalText, onValueChange = { text -> totalText = text; vm.edit { it.copy(totalCents = parsePaid(text)) } },
                        singleLine = true, isError = draft.totalCents == null,
                        label = { Text(stringResource(R.string.receipt_total_with_currency, st.currency)) },
                        supportingText = if (draft.totalCents == null) ({ Text(stringResource(R.string.edit_needs_total)) }) else null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
                    )
                    if (draft.totalCents != draft.linesCents) TextButton(onClick = { vm.edit { it.useSum() } }) {
                        Text(stringResource(R.string.use_lines_sum, money(draft.linesCents)))
                    }
                }
            }
            item { Text(stringResource(R.string.receipt_lines), style = MaterialTheme.typography.titleMedium) }
            itemsIndexed(draft.lines) { index, line ->
                val picked = index in selected
                Card(
                    modifier = Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (selecting) vm.selection.toggle(index) else target = LineTarget(index, line) },
                        onLongClick = { if (selecting) vm.selection.toggle(index) else vm.selection.start(index) },
                        onLongClickLabel = stringResource(R.string.select_item),
                    ),
                    colors = CardDefaults.cardColors(containerColor = if (picked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer),
                    border = if (picked) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                ) {
                    val product = (line.product as? ProductRef.Existing)?.let { s.productById[it.productId] }
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selecting) Checkbox(checked = picked, onCheckedChange = { vm.selection.toggle(index) }, modifier = Modifier.padding(end = 8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(productName(line, s), style = MaterialTheme.typography.titleSmall)
                            Text(
                                formatQuantity(line.quantity, locale) + " × " + money(line.unitCents),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (!selecting) LineQuantity(
                                productName(line, s), line.quantity, product?.pricedPerUnit == true, product?.packUnit,
                                canSet = { draft.withQuantity(index, it) != null },
                                onStep = { by -> vm.edit { d -> d.withQuantity(index, d.lines[index].quantity + by) ?: d } },
                                onType = { typing = index },
                            )
                        }
                        Text(money(line.lineCents), style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
            if (!selecting) item {
                OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_item)) }
            }
            if (!selecting) item {
                Button(onClick = { vm.save(onClose) }, enabled = st.changed && draft.canSave && !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text(stringResource(R.string.save))
                }
            }
            item {
                Text(
                    stringResource(if (draft.lines.isEmpty()) R.string.edit_needs_line else R.string.edit_prices_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (draft.lines.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        typing?.let { index ->
            draft.lines.getOrNull(index)?.let { line ->
                QuantityDialog(
                    productName(line, s), line.quantity,
                    whole = false,
                    onDismiss = { typing = null },
                    onConfirm = { q -> vm.edit { it.withQuantity(index, q) ?: it }; typing = null },
                    isAllowed = { draft.withQuantity(index, it) != null }, refused = stringResource(R.string.quantity_below_discount),
                )
            }
        }
        if (pickDate) DateDialog(draft.date, onDismiss = { pickDate = false }, onPick = { date -> vm.edit { it.copy(date = date) }; pickDate = false })
        if (newStore) NameDialog(stringResource(R.string.new_store), onDismiss = { newStore = false }, onSave = { vm.createStore(it); newStore = false })
        if (adding) {
            fun start(ref: ProductRef, name: String) {
                target = LineTarget(null, EditLine(null, ref, name, 1.0, 0, 0))
                adding = false
            }
            ProductPickerDialog(
                products = s.products, onDismiss = { adding = false },
                onPick = { start(ProductRef.Existing(it), s.productById[it]?.name.orEmpty()) },
                onCreate = { start(ProductRef.New(it, perKg = false), it) },
            )
        }
        target?.let { t ->
            LineDialog(
                target = t, snap = s, currency = st.currency, locale = locale,
                onDone = { line ->
                    vm.edit { d -> if (t.index == null) d.add(line) else d.replace(t.index, line) }
                    target = null
                },
                onRemove = { t.index?.let { i -> vm.edit { it.remove(i) } }; target = null },
                onDismiss = { target = null },
            )
        }
    }

    if (confirmDiscard) AlertDialog(
        onDismissRequest = { confirmDiscard = false },
        title = { Text(stringResource(R.string.discard_edits_title)) },
        confirmButton = { TextButton(onClick = { confirmDiscard = false; onClose() }) { Text(stringResource(R.string.discard)) } },
        dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.cancel)) } },
    )
    error?.let {
        AlertDialog(
            onDismissRequest = { vm.error.value = null }, text = { Text(it) },
            confirmButton = { TextButton(onClick = { vm.error.value = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun LineDialog(
    target: LineTarget, snap: Snapshot, currency: String, locale: Locale,
    onDone: (EditLine) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    val line = target.line
    var product by remember { mutableStateOf(line.product) }
    var amounts by remember { mutableStateOf(LineAmounts.of(line.quantity, line.unitCents, line.lineCents)) }
    var quantity by remember { mutableStateOf(formatQuantity(line.quantity, Locale.ROOT)) }
    // A new line has no price yet: its fields start empty.
    var unit by remember { mutableStateOf(if (target.index == null) "" else plainCents(line.unitCents)) }
    var total by remember { mutableStateOf(if (target.index == null) "" else plainCents(line.lineCents)) }
    var invalid by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val money = rememberMoney(currency)
    val packUnit = (product as? ProductRef.Existing)?.let { snap.productById[it.productId] }?.takeIf { it.pricedPerUnit }?.packUnit
    val decimal = KeyboardOptions(keyboardType = KeyboardType.Decimal)

    if (picking) {
        // Shown instead of the line dialog, so the two do not stack.
        ProductPickerDialog(
            products = snap.products, title = stringResource(R.string.change_product), onDismiss = { picking = false },
            onPick = { product = ProductRef.Existing(it); picking = false },
            onCreate = { product = ProductRef.New(it, perKg = false); picking = false },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_line)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    productName(line.copy(product = product), snap), style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.fillMaxWidth().clickable { picking = true },
                )
                TextButton(onClick = { picking = true }) { Text(stringResource(R.string.change_product)) }
                OutlinedTextField(
                    quantity,
                    { text ->
                        quantity = text
                        parseQuantity(text)?.let { amounts = amounts.withQuantity(it); if (unit.isNotEmpty()) total = plainCents(amounts.lineCents) }
                    },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = decimal,
                    label = { Text(if (packUnit != null) stringResource(R.string.weight_with_unit, packUnit) else stringResource(R.string.quantity)) },
                )
                OutlinedTextField(
                    unit,
                    { text ->
                        unit = text
                        Money.parseCents(text)?.let { amounts = amounts.withUnit(it); total = plainCents(amounts.lineCents) }
                    },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = decimal,
                    label = { Text(stringResource(R.string.unit_price_with_currency, currency)) },
                )
                OutlinedTextField(
                    total,
                    { text ->
                        total = text
                        parsePaid(text)?.let { amounts = amounts.withLine(it); unit = plainCents(amounts.unitCents) }
                    },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), keyboardOptions = decimal,
                    label = { Text(stringResource(R.string.line_total_with_currency, currency)) },
                )
                if (amounts.discountCents > 0) Text(stringResource(R.string.line_discount, money(amounts.discountCents)), style = MaterialTheme.typography.bodySmall)
                if (invalid) Text(stringResource(R.string.line_invalid), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // The field shows three decimals: an untouched quantity keeps all of its own.
                val q = if (quantity == formatQuantity(line.quantity, Locale.ROOT)) line.quantity else parseQuantity(quantity)
                val u = Money.parseCents(unit)
                val paid = parsePaid(total)
                if (q == null || u == null || paid == null) invalid = true
                else {
                    // A weighed quantity makes a product created here one sold by weight.
                    val ref = (product as? ProductRef.New)?.copy(perKg = q % 1.0 != 0.0) ?: product
                    onDone(line.copy(product = ref, quantity = q, unitCents = u, lineCents = paid))
                }
            }) { Text(stringResource(R.string.done)) }
        },
        dismissButton = {
            Row {
                if (target.index != null) TextButton(onClick = onRemove) { Text(stringResource(R.string.remove_line)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}
