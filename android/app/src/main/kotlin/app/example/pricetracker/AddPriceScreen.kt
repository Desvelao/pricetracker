package app.example.pricetracker

import app.example.pricetracker.ui.rememberNameOrder
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import app.example.pricetracker.ui.shareText
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.domain.Money
import app.example.pricetracker.domain.Product
import app.example.pricetracker.ui.OfferFields
import app.example.pricetracker.domain.Store
import app.example.pricetracker.ui.unitLabel
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.currentLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AddPriceForm(
    val productId: String? = null,
    val storeId: String? = null,
    val priceText: String = "",
    val date: LocalDate = LocalDate.now(),
    val isOffer: Boolean = false,
    val offerEnd: LocalDate? = null,
    val packSizeText: String = "",
    val priceError: Boolean = false,
    val missingError: Boolean = false,
)

@HiltViewModel
class AddPriceViewModel @Inject constructor(
    handle: SavedStateHandle,
    book: PriceBook,
    private val catalog: CatalogRepository,
    private val prices: PriceRepository,
) : ViewModel() {
    val recordId: String? = handle["recordId"]
    val snapshot: StateFlow<Snapshot?> = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val form = MutableStateFlow(AddPriceForm(productId = handle["productId"], storeId = handle["storeId"]))
    private var prefilled = false
    /**
     * Set when a save starts and cleared only if it fails (success closes the screen): prices are append-only, so a
     * second tap must not insert a second identical row, even after the first save has finished.
     */
    private var saving = false

    /** Prefill once the data is loaded: a record being corrected, or a likely store for a new price. */
    fun prefill(snap: Snapshot) {
        if (prefilled) return
        prefilled = true
        val rec = recordId?.let { id -> snap.records.firstOrNull { it.id == id } }
        if (rec != null) {
            form.update {
                it.copy(
                    productId = rec.productId, storeId = rec.storeId, date = rec.recordedOn, isOffer = rec.isOffer, offerEnd = rec.offerEnd,
                    priceText = java.math.BigDecimal(rec.cents).movePointLeft(2).toPlainString(), packSizeText = rec.packSize?.toString() ?: "",
                )
            }
        } else {
            form.update { f ->
                val last = f.productId?.let { snap.recordsByProduct[it]?.firstOrNull() }
                // The store of this product's last price; else the only store there is; else the store used most recently.
                val guess = last?.storeId ?: snap.stores.singleOrNull()?.id ?: snap.records.firstOrNull()?.storeId
                f.copy(date = snap.today, storeId = f.storeId ?: guess)
            }
        }
    }

    fun update(block: (AddPriceForm) -> AddPriceForm) = form.update(block)

    fun createStore(name: String) = viewModelScope.launch {
        val id = catalog.saveStore(Store("", name)); form.update { it.copy(storeId = id) }
    }

    fun createProduct(name: String) = viewModelScope.launch {
        val id = catalog.saveProduct(Product("", name)); form.update { it.copy(productId = id) }
    }

    fun save(onDone: () -> Unit) {
        val f = form.value
        val snap = snapshot.value ?: return
        val cents = Money.parseCents(f.priceText)
        val pid = f.productId
        val sid = f.storeId
        if (cents == null || pid == null || sid == null) {
            form.update { it.copy(priceError = cents == null, missingError = pid == null || sid == null) }
            return
        }
        val pack = f.packSizeText.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }
        if (saving) return
        saving = true
        viewModelScope.launch {
            var saved = false
            try {
                if (recordId != null) prices.correct(recordId, cents, f.date, f.isOffer, f.offerEnd)
                else prices.add(pid, sid, cents, snap.settings.currency, f.date, f.isOffer, f.offerEnd, pack)
                saved = true
                onDone()
            } finally {
                if (!saved) saving = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPriceScreen(onClose: () -> Unit, vm: AddPriceViewModel = hiltViewModel()) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val form by vm.form.collectAsStateWithLifecycle()
    val s = snap
    LaunchedEffect(s != null) { s?.let(vm::prefill) }
    val editing = vm.recordId != null
    var newStore by remember { mutableStateOf(false) }
    var newProduct by remember { mutableStateOf(false) }
    var pickProduct by remember { mutableStateOf(false) }
    var pickDate by remember { mutableStateOf(false) }
    var pickEnd by remember { mutableStateOf(false) }
    val priceFocus = remember { FocusRequester() }
    // A new price is mostly typed right after choosing what and where: put the cursor in the price field.
    val keyboard = LocalSoftwareKeyboardController.current
    val readyToType = s != null && !editing && form.productId != null && form.storeId != null
    LaunchedEffect(readyToType) { if (readyToType) { runCatching { priceFocus.requestFocus() }; keyboard?.show() } }

    val context = androidx.compose.ui.platform.LocalContext.current
    val share = app.example.pricetracker.ui.rememberShareTexts(s?.settings?.currency ?: "EUR")

    Scaffold(topBar = { BackTopBar(stringResource(if (editing) R.string.edit_price else R.string.add_price), onClose) }) { pad ->
        if (s == null) return@Scaffold
        val locale = currentLocale()
        val fmt = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
        fun show(d: LocalDate) = fmt.format(d)
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Products are many: searched in a dialog instead of listed in a menu.
            SearchedPickerField(
                label = stringResource(R.string.product),
                value = form.productId?.let { s.productById[it]?.name } ?: "",
                enabled = !editing, onClick = { pickProduct = true },
                error = if (form.missingError && form.productId == null) stringResource(R.string.error_pick_product_store) else null,
            )
            PickerField(
                label = stringResource(R.string.store),
                value = form.storeId?.let { s.storeById[it]?.name } ?: "",
                options = s.stores.map { it.id to it.name },
                enabled = !editing,
                onPick = { id -> vm.update { it.copy(storeId = id, missingError = false) } },
                createLabel = stringResource(R.string.new_store), onCreate = { newStore = true },
                error = if (form.missingError && form.storeId == null) stringResource(R.string.error_pick_product_store) else null,
            )
            OutlinedTextField(
                value = form.priceText, onValueChange = { v -> vm.update { it.copy(priceText = v, priceError = false) } },
                label = {
                    val weighed = form.productId?.let { s.productById[it] }?.takeIf { it.pricedPerUnit }
                    Text(
                        if (weighed != null) stringResource(R.string.price_per_with_currency, s.settings.currency, unitLabel(weighed.packUnit))
                        else stringResource(R.string.price_with_currency, s.settings.currency),
                    )
                },
                isError = form.priceError, supportingText = { if (form.priceError) Text(stringResource(R.string.error_price)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done), singleLine = true,
                // The keyboard covers the Save button: its Done key saves.
                keyboardActions = KeyboardActions(onDone = { vm.save(onClose) }),
                textStyle = MaterialTheme.typography.headlineSmall, modifier = Modifier.fillMaxWidth().focusRequester(priceFocus),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).clickable { pickDate = true }) {
                    OutlinedTextField(value = show(form.date), onValueChange = {}, readOnly = true, enabled = false, label = { Text(stringResource(R.string.date)) }, modifier = Modifier.fillMaxWidth(),
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            disabledTextColor = MaterialTheme.colorScheme.onSurface, disabledBorderColor = MaterialTheme.colorScheme.outline,
                            disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant))
                }
                // A product sold by weight is priced per kg/litre: there is no pack size to override.
                if (form.productId?.let { s.productById[it]?.pricedPerUnit } != true) OutlinedTextField(
                    value = form.packSizeText, onValueChange = { v -> vm.update { it.copy(packSizeText = v) } },
                    label = { Text(stringResource(R.string.pack_size_override)) }, enabled = !editing,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f),
                )
            }
            // Most prices are entered the day they were seen: one tap for today or yesterday.
            if (!editing) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = form.date == s.today, onClick = { vm.update { it.copy(date = s.today) } }, label = { Text(stringResource(R.string.date_today)) })
                FilterChip(selected = form.date == s.today.minusDays(1), onClick = { vm.update { it.copy(date = s.today.minusDays(1)) } }, label = { Text(stringResource(R.string.date_yesterday)) })
            }
            OfferFields(
                form.isOffer, form.offerEnd?.let(::show),
                onOffer = { c -> vm.update { it.copy(isOffer = c) } }, onPickEnd = { pickEnd = true },
                onClearEnd = { vm.update { it.copy(offerEnd = null) } }, spacing = 16.dp,
            )
            Button(onClick = { vm.save(onClose) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.save_price)) }
            // The share sheet opens only once the price is saved; a form with errors shows them and shares nothing.
            if (!editing) androidx.compose.material3.OutlinedButton(
                onClick = {
                    val product = form.productId?.let { s.productById[it] }
                    val cents = app.example.pricetracker.domain.Money.parseCents(form.priceText)
                    val storeId = form.storeId
                    val text = if (product != null && cents != null && storeId != null) share.newPrice(
                        s, product, storeId, cents, form.date, form.isOffer, form.offerEnd,
                        form.packSizeText.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 },
                    ) else null
                    vm.save {
                        if (product != null && text != null) context.shareText(product.name, text)
                        onClose()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.save_and_share)) }
        }
        if (pickDate) DateDialog(form.date, onDismiss = { pickDate = false }, onPick = { d -> vm.update { it.copy(date = d) }; pickDate = false })
        if (pickEnd) DateDialog(form.offerEnd ?: form.date, onDismiss = { pickEnd = false }, onPick = { d -> vm.update { it.copy(offerEnd = d) }; pickEnd = false })
        if (newStore) NameDialog(stringResource(R.string.new_store), onDismiss = { newStore = false }, onSave = { vm.createStore(it); newStore = false })
        if (pickProduct) ProductPickerDialog(
            products = s.products, title = stringResource(R.string.choose_a_product), onDismiss = { pickProduct = false },
            onPick = { id -> pickProduct = false; vm.update { it.copy(productId = id, missingError = false) } },
            onCreate = { pickProduct = false; vm.createProduct(it) }, onNew = { pickProduct = false; newProduct = true },
        )
        if (newProduct) NameDialog(stringResource(R.string.new_product), onDismiss = { newProduct = false }, onSave = { vm.createProduct(it); newProduct = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateDialog(initial: LocalDate, onDismiss: () -> Unit, title: String? = null, onPick: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { state.selectedDateMillis?.let { onPick(java.time.Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) {
        if (title == null) DatePicker(state)
        else DatePicker(state, title = { Text(title, Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) })
    }
}

@Composable
fun NameDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { if (name.isNotBlank()) onSave(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A read-only field that looks like [PickerField] but calls [onClick], which opens a searchable picker. */
@Composable
private fun SearchedPickerField(label: String, value: String, enabled: Boolean, onClick: () -> Unit, error: String?) {
    Box(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)) { PickerTextField(label, value, enabled, error) }
}

@Composable
private fun PickerTextField(label: String, value: String, enabled: Boolean, error: String?) {
    OutlinedTextField(
        value = value, onValueChange = {}, readOnly = true, enabled = false, label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
        // The arrow says "pick one"; the error belongs to the field it is about.
        trailingIcon = if (enabled) ({ Icon(Icons.Filled.ArrowDropDown, contentDescription = null) }) else null,
        isError = error != null, supportingText = error?.let { e -> { Text(e) } },
        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
            disabledTextColor = MaterialTheme.colorScheme.onSurface, disabledBorderColor = MaterialTheme.colorScheme.outline,
            disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            disabledTrailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            disabledSupportingTextColor = MaterialTheme.colorScheme.error),
    )
}

/** A read-only field that opens a menu of choices, with an optional "create new" entry. */
@Composable
fun PickerField(
    label: String, value: String, options: List<Pair<String, String>>, enabled: Boolean = true,
    onPick: (String) -> Unit, createLabel: String? = null, onCreate: () -> Unit = {}, error: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val order = rememberNameOrder()
    Box {
        Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }.clickable(enabled = enabled) { open = true }) {
            PickerTextField(label, value, enabled, error)
        }
        // As wide as the field, so the menu reads as belonging to it.
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.width(with(density) { width.toDp() })) {
            options.sortedWith { a, b -> order.compare(a.second, b.second) }.forEach { (id, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { open = false; onPick(id) }) }
            if (createLabel != null) DropdownMenuItem(text = { Text(stringResource(R.string.plus_label, createLabel), color = MaterialTheme.colorScheme.primary) }, onClick = { open = false; onCreate() })
        }
    }
}
