package app.example.pricetracker

import app.example.pricetracker.ui.rememberNameOrder
import app.example.pricetracker.ui.GroupHeader
import app.example.pricetracker.ui.GroupMenu
import app.example.pricetracker.ui.FinishTripDialog
import app.example.pricetracker.ui.FinishMenu
import app.example.pricetracker.data.repo.AfterTrip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.SEARCH_ITEM_KEY
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import app.example.pricetracker.data.repo.ShoppingRowStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.material3.TextButton
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.data.repo.ListEntry
import app.example.pricetracker.data.repo.active
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.Money
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.ui.AmountDialog
import app.example.pricetracker.ui.QuantityDialog
import app.example.pricetracker.ui.QuantityStepper
import app.example.pricetracker.ui.OfferFields
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.formatAmount
import app.example.pricetracker.ui.parseAmount
import app.example.pricetracker.ui.unitLabel
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.LocalPriceColors
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ShoppingState(
    val snapshot: Snapshot, val entries: List<ListEntry>, val afterTrip: AfterTrip,
    /** List item id to what was paid for it, for ticked items. */
    val paid: Map<String, Long>,
)

@HiltViewModel
class ShoppingViewModel @Inject constructor(
    handle: SavedStateHandle, book: PriceBook, private val lists: ListRepository, private val prices: PriceRepository,
    private val purchases: PurchaseRepository, private val catalog: CatalogRepository, private val settings: SettingsRepository,
) : ViewModel() {
    val listId: String = checkNotNull(handle["listId"])
    val storeId: String = checkNotNull(handle["storeId"])
    val state = combine(
        book.snapshot, lists.observeEntries(listId), lists.observeList(listId), purchases.observeShoppingPaid(listId),
    ) { snap, entries, info, paid ->
        val fallback = snap.settings.defaultAfterTrip
        ShoppingState(snap, entries.active(), info?.afterTrip(fallback) ?: fallback, paid)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    init {
        // Leaving the screen only pauses the trip: the banner in the main screen brings it back until it is finished.
        viewModelScope.launch { settings.setActiveShopping(listId, storeId) }
    }

    /** Ends the trip. [mode] says what happens to the bought items. */
    fun finish(mode: AfterTrip, onDone: () -> Unit) {
        if (finishing) return
        finishing = true
        viewModelScope.launch {
            lists.completeTrip(listId, mode)
            settings.clearActiveShopping()
            // Only now: leaving the screen cancels this scope.
            onDone()
        }
    }

    private var finishing = false

    fun setQuantity(entry: ListEntry, q: Int) {
        if (q < 1) return
        viewModelScope.launch {
            lists.setQuantity(entry.id, q)
            if (entry.ticked) purchases.updateShoppingQuantity(entry.id, q.toDouble())
        }
    }

    /** Corrects the measured amount of a ticked item; the price per unit stays. */
    fun setAmount(entry: ListEntry, amount: Double) {
        viewModelScope.launch {
            lists.setAmount(entry.id, amount)
            purchases.updateShoppingQuantity(entry.id, amount)
        }
    }

    fun setListGroupMode(mode: GroupMode) { viewModelScope.launch { settings.setListGroupMode(mode) } }
    fun setRowStyle(style: ShoppingRowStyle) { viewModelScope.launch { settings.setShoppingRowStyle(style) } }
    fun addProducts(productIds: Set<String>) { viewModelScope.launch { lists.addItems(listId, productIds) } }
    fun createAndAdd(name: String) { viewModelScope.launch { lists.addItem(listId, catalog.saveProduct(Product("", name))) } }

    fun untick(entry: ListEntry) {
        viewModelScope.launch {
            lists.setTicked(entry.id, false)
            purchases.removeShoppingLine(entry.id)
        }
    }

    /**
     * Ticks the item. A new price record is saved (source "shopping") when the real price differs from the
     * expected one or the expected one is not from today, so ordinary shopping keeps prices fresh. The offer flag
     * defaults to the expected price's, so ticking an offer keeps it one.
     */
    fun confirm(
        entry: ListEntry, cents: Long, expected: CurrentPrice?, snap: Snapshot,
        isOffer: Boolean = expected?.isOffer == true, offerEnd: LocalDate? = expected?.offerEnd,
    ) {
        // A double tap must not add the price record twice: ignore a confirm while the same line is still being saved.
        if (!confirming.add(entry.id)) return
        viewModelScope.launch {
            try {
                lists.setTicked(entry.id, true)
                // What was paid also counts as spending (one "shopping" purchase per list, store and day).
                purchases.recordShoppingLine(listId, storeId, entry.id, entry.item.productId, entry.item.quantity, cents, snap.today, snap.settings.currency)
                savePrice(entry, cents, expected, snap, isOffer, offerEnd)
            } finally {
                confirming.remove(entry.id)
            }
        }
    }

    /**
     * Ticks a weighed item. [weight] is what the scale said; [paidCents] the till total when entered, else the expected
     * price per kg/l times the weight. A price record (per kg/l, source "shopping") is saved when the price differs.
     */
    fun confirmWeighed(
        entry: ListEntry, weight: Double, paidCents: Long?, expected: CurrentPrice?, snap: Snapshot,
        isOffer: Boolean = expected?.isOffer == true, offerEnd: LocalDate? = expected?.offerEnd,
    ) {
        if (!confirming.add(entry.id)) return
        viewModelScope.launch {
            try {
                val perUnit = when {
                    paidCents != null -> Math.round(paidCents / weight)
                    expected != null -> expected.cents
                    else -> return@launch
                }
                val paid = paidCents ?: Math.round(perUnit * weight)
                lists.setAmount(entry.id, weight)
                lists.setTicked(entry.id, true)
                purchases.recordShoppingLine(listId, storeId, entry.id, entry.item.productId, entry.item.quantity, perUnit, snap.today, snap.settings.currency, amount = weight, paidCents = paid)
                savePrice(entry, perUnit, expected, snap, isOffer, offerEnd)
            } finally {
                confirming.remove(entry.id)
            }
        }
    }

    private suspend fun savePrice(entry: ListEntry, cents: Long, expected: CurrentPrice?, snap: Snapshot, isOffer: Boolean, offerEnd: LocalDate?) {
        // An offer seen today cannot have ended before today.
        val end = offerEnd?.takeIf { isOffer }?.let { maxOf(it, snap.today) }
        when (PriceResolver.onConfirm(expected, cents, isOffer, end, snap.today)) {
            PriceResolver.Confirmed.ADD ->
                prices.add(entry.item.productId, storeId, cents, snap.settings.currency, snap.today, isOffer, end, source = "shopping")
            PriceResolver.Confirmed.CORRECT -> expected?.let { prices.correct(it.recordId, cents, it.recordedOn, isOffer, end) }
            PriceResolver.Confirmed.KEEP -> Unit
        }
    }

    private val confirming = mutableSetOf<String>()
}

@Composable
fun ShoppingScreen(onBack: () -> Unit, vm: ShoppingViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val st = state
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val store = st?.snapshot?.storeById?.get(vm.storeId)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.undo)
    val tickedFmt = stringResource(R.string.shopping_ticked, "%s")
    var adding by remember { mutableStateOf(false) }
    var finishing by rememberSaveable { mutableStateOf(false) }
    // The item whose quantity or amount is being typed.
    var typingId by rememberSaveable { mutableStateOf<String?>(null) }
    // Display only: the counters, totals and Finish always use the whole list.
    var query by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    Scaffold(
        topBar = {
            BackTopBar(stringResource(R.string.at_store, store?.name ?: ""), onBack, titleMaxLines = 1) {
                IconButton(onClick = { adding = true }) { Icon(Icons.Filled.Add, stringResource(R.string.add_item)) }
                // Two-line rows or one-line rows; the same choice as in Settings.
                st?.snapshot?.settings?.shoppingRowStyle?.let { style ->
                    IconButton(onClick = { vm.setRowStyle(if (style == ShoppingRowStyle.TWO_LINE) ShoppingRowStyle.ONE_LINE else ShoppingRowStyle.TWO_LINE) }) {
                        Icon(if (style == ShoppingRowStyle.TWO_LINE) Icons.Filled.Menu else Icons.AutoMirrored.Filled.List, stringResource(R.string.shopping_rows_toggle))
                    }
                }
                TextButton(onClick = { st?.let { vm.finish(it.afterTrip, onBack) } }, enabled = st != null) {
                    Text(stringResource(R.string.finish_shopping))
                }
                if (st?.entries?.any { it.ticked } == true) FinishMenu { finishing = true }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        if (st == null) return@Scaffold
        val s = st.snapshot
        val money = rememberMoney(s.settings.currency)
        val colors = LocalPriceColors.current
        if (adding) MultiProductPickerDialog(
            products = s.products, onList = st.entries.mapTo(HashSet()) { it.item.productId },
            onDismiss = { adding = false },
            onConfirm = { vm.addProducts(it); adding = false }, onCreate = { vm.createAndAdd(it) },
        )
        st.entries.firstOrNull { it.id == typingId }?.let { e ->
            val product = s.productById[e.item.productId]
            val amount = e.item.amount
            val close = { typingId = null }
            if (amount != null) AmountDialog(
                product?.name ?: "", unitLabel(product?.packUnit), amount, onDismiss = close,
                onConfirm = { vm.setAmount(e, it); close() }, hint = stringResource(R.string.amount_bought_hint),
                label = stringResource(R.string.weight_with_unit_label, unitLabel(product?.packUnit)),
            ) else QuantityDialog(
                product?.name ?: "", e.item.quantity.toDouble(), whole = true, onDismiss = close,
                onConfirm = { vm.setQuantity(e, it.toInt()); close() },
            )
        }
        val ticked = st.entries.count { it.ticked }
        if (finishing) FinishTripDialog(
            bought = ticked, listMode = st.afterTrip, onDismiss = { finishing = false },
            onConfirm = { finishing = false; vm.finish(it, onBack) },
        )
        fun expectedCost(e: ListEntry) =
            e.item.costOf(s.currentByProduct[e.item.productId].orEmpty().firstOrNull { it.storeId == vm.storeId }?.cents ?: 0L)
        // An item ticked without a purchase line (for example its purchase was deleted) counts at the expected price.
        val tickedTotal = st.entries.filter { it.ticked }.sumOf { st.paid[it.id] ?: expectedCost(it) }
        // What the whole trip should cost: what was paid so far plus the rest at its expected price. A till total can
        // differ by a rounding cent from price x amount, so ticked items are never recalculated.
        val expectedTotal = tickedTotal + st.entries.filterNot { it.ticked }.sumOf(::expectedCost)
        val locale = currentLocale()
        val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
        // A weighed item is an estimate until it is paid.
        val anyEstimated = st.entries.any { it.item.amount != null && !(it.ticked && it.id in st.paid) }
        val order = rememberNameOrder()
        Column(Modifier.padding(pad)) {
            Text(
                stringResource(R.string.shopping_ticked_total, money(tickedTotal)),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(R.string.shopping_progress, ticked, st.entries.size, (if (anyEstimated) "≈ " else "") + money(expectedTotal)),
                Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val rowStyle = s.settings.shoppingRowStyle
            LazyColumn(
                Modifier.consumeWindowInsets(pad).imePadding(), state = listState,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
            ) {
                // You are in one store, so a list grouped by store is not grouped here.
                val modes = listOf(GroupMode.NONE, GroupMode.CATEGORY, GroupMode.TAG)
                item(key = "group-mode") { Box(Modifier.padding(horizontal = 8.dp)) { GroupMenu(s.settings.listGroupMode, modes, vm::setListGroupMode) } }
                item(key = SEARCH_ITEM_KEY) {
                    ListSearchField(query, { query = it }, stringResource(R.string.list_search_hint), Modifier.padding(horizontal = 8.dp), listState = listState)
                }
                val sorted = filterShoppingEntries(st.entries.sortedBy { it.ticked }, query, s.productById)
                if (sorted.isEmpty() && query.isNotBlank()) item(key = "no-matches") {
                    Text(stringResource(R.string.shopping_no_matches), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val mode = s.settings.listGroupMode.takeIf { it in modes } ?: GroupMode.NONE
                val groups = groupedBy(
                    mode, sorted, category = { s.productById[it.item.productId]?.category },
                    tags = { s.productById[it.item.productId]?.tags.orEmpty() },
                    // Shopping: every product once (under its first tag), so the rows match the "n of m" counter.
                    eachTag = false, order = order,
                )
                groups.forEach { group ->
                if (mode != GroupMode.NONE) item(key = "header-${group.key}") { GroupHeader(group) }
                // A product with several tags shows in each tag group, so the key includes the group.
                items(group.items, key = { "${group.key}/${it.id}" }) { e ->
                    val product = s.productById[e.item.productId]
                    val current = s.currentByProduct[e.item.productId].orEmpty()
                    val expected = current.firstOrNull { it.storeId == vm.storeId }
                    val best = current.firstOrNull()
                    val expanded = expandedId == e.id && !e.ticked
                    // The open panel's offer choice, prefilled from the expected price (the end date as an epoch day).
                    var offer by rememberSaveable(e.id, expanded) { mutableStateOf(expected?.isOffer == true) }
                    var offerEndDay by rememberSaveable(e.id, expanded) { mutableStateOf(expected?.offerEnd?.toEpochDay()) }
                    var pickOfferEnd by rememberSaveable(e.id) { mutableStateOf(false) }
                    val offerEnd = offerEndDay?.let(LocalDate::ofEpochDay)
                    val offerFields: @Composable () -> Unit = {
                        OfferFields(
                            offer, offerEnd?.let(dateFormat::format),
                            onOffer = { offer = it }, onPickEnd = { pickOfferEnd = true }, onClearEnd = { offerEndDay = null },
                        )
                        if (pickOfferEnd) DateDialog(
                            offerEnd ?: s.today, onDismiss = { pickOfferEnd = false },
                            onPick = { offerEndDay = maxOf(it, s.today).toEpochDay(); pickOfferEnd = false },
                        )
                    }
                    val name = product?.name ?: ""
                    val weighed = e.item.amount != null
                    val amountText = e.item.amount?.let { a -> formatAmount(a, locale) + " " + unitLabel(product?.packUnit) }
                    // Ticking: a weighed item or one with no price here opens its panel; a known price ticks at once.
                    val tick: () -> Unit = {
                        when {
                            e.ticked -> vm.untick(e)
                            // Sold by weight: the weight is only known at the till, so always ask for it.
                            weighed -> expandedId = if (expanded) null else e.id
                            // A known price: tick at once (a stale one is refreshed as a record); the pencil edits it.
                            expected != null -> {
                                vm.confirm(e, expected.cents, expected, s)
                                expandedId = null
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    val r = snackbar.showSnackbar(tickedFmt.format(name), actionLabel = undoLabel, duration = SnackbarDuration.Short)
                                    if (r == SnackbarResult.ActionPerformed) vm.untick(e)
                                }
                            }
                            // No price here yet: one is needed to tick it.
                            else -> expandedId = if (expanded) null else e.id
                        }
                    }
                    val warn = expected == null || expected.stale
                    val cheaperText = if (expected != null && best != null && best.storeId != vm.storeId && best.cents < expected.cents) {
                        stringResource(R.string.cheaper_at, s.storeName(best.storeId), money(best.cents))
                    } else null
                    val editPriceLabel = stringResource(R.string.shopping_edit_price_of, name)
                    val editPrice: @Composable () -> Unit = {
                        IconButton(onClick = { expandedId = if (expanded) null else e.id }, modifier = Modifier.size(40.dp)) {
                            Icon(
                                Icons.Filled.Edit, editPriceLabel, Modifier.size(20.dp),
                                tint = if (expanded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    val stepper: @Composable () -> Unit = {
                        QuantityStepper(
                            name, e.item.quantity.toString(), canDecrease = e.item.quantity > 1,
                            onDecrease = { vm.setQuantity(e, e.item.quantity - 1) }, onIncrease = { vm.setQuantity(e, e.item.quantity + 1) },
                            onType = { typingId = e.id }, buttonSize = 36.dp,
                        )
                    }
                    // An item still to buy that is weighed shows its estimated amount after the name.
                    val title = if (weighed) "$name ≈ $amountText" else name
                    Column(Modifier.fillMaxWidth().animateItem()) {
                        if (e.ticked) {
                            // Bought: one dimmed line, what was paid on the right. A weighed amount stays tappable to correct it.
                            val editLabel = stringResource(R.string.edit_quantity_of, name)
                            Row(Modifier.alpha(0.6f), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = true, onCheckedChange = { tick() })
                                Text(
                                    stringResource(R.string.name_times_amount, name, amountText ?: e.item.quantity.toString()),
                                    style = MaterialTheme.typography.bodyLarge, textDecoration = TextDecoration.LineThrough,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (weighed) MaterialTheme.colorScheme.primary else Color.Unspecified,
                                    modifier = Modifier.weight(1f).then(
                                        if (weighed) Modifier.clickable(onClickLabel = editLabel) { typingId = e.id }.padding(vertical = 8.dp) else Modifier,
                                    ),
                                )
                                Text(money(st.paid[e.id] ?: expectedCost(e)), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        } else if (rowStyle == ShoppingRowStyle.ONE_LINE) {
                            val price = when {
                                // Not a dash: beside the stepper it would read as a second minus button.
                                expected == null -> "?"
                                weighed -> money(expected.cents) + "/" + unitLabel(product?.packUnit)
                                else -> money(expected.cents)
                            } + if (expected?.isOffer == true) " %" else ""
                            val priceDescription = when {
                                expected != null && weighed -> stringResource(R.string.expected_per, money(expected.cents), unitLabel(product?.packUnit))
                                expected != null -> stringResource(R.string.expected_each, money(expected.cents))
                                else -> stringResource(R.string.no_price_here)
                            } + if (expected?.isOffer == true) " · " + stringResource(R.string.offer) else ""
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = false, onCheckedChange = { tick() })
                                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (cheaperText != null) Icon(Icons.Filled.KeyboardArrowDown, cheaperText, Modifier.size(18.dp), tint = colors.cheapest)
                                Text(
                                    price, Modifier.padding(start = 2.dp, end = 4.dp).semantics { contentDescription = priceDescription },
                                    style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                                    color = if (warn) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!weighed) stepper()
                                editPrice()
                            }
                        } else {
                            val expectedText = when {
                                expected != null && weighed -> stringResource(R.string.unit_price, money(expected.cents), unitLabel(product?.packUnit))
                                expected != null -> stringResource(R.string.each_price, money(expected.cents))
                                else -> stringResource(R.string.no_price_here)
                            }
                            val cheaperShort = if (cheaperText != null && best != null) stringResource(R.string.cheaper_at_short, s.storeName(best.storeId), money(best.cents)) else null
                            val offerText = stringResource(R.string.offer)
                            val infoColor = if (warn) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant
                            val info = buildAnnotatedString {
                                withStyle(SpanStyle(color = infoColor)) {
                                    append(expectedText)
                                    if (expected?.isOffer == true) append(" · $offerText")
                                }
                                if (cheaperShort != null) {
                                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)) { append(" · ") }
                                    withStyle(SpanStyle(color = colors.cheapest)) { append(cheaperShort) }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = false, onCheckedChange = { tick() })
                                Column(Modifier.weight(1f)) {
                                    Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        info, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        // Read out in full: the arrow form is for the eye.
                                        modifier = if (cheaperText != null) Modifier.semantics {
                                            contentDescription = expectedText + (if (expected?.isOffer == true) " · $offerText" else "") + " · $cheaperText"
                                        } else Modifier,
                                    )
                                }
                                if (!weighed) stepper()
                                editPrice()
                            }
                        }
                        if (expanded) Column(Modifier.padding(start = 48.dp, end = 8.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (expanded && e.item.amount != null) {
                                val unitLabel = unitLabel(product?.packUnit)
                                var weightText by rememberSaveable(e.id) { mutableStateOf(formatAmount(e.item.amount!!, locale)) }
                                var paidText by rememberSaveable(e.id) { mutableStateOf("") }
                                val weight = parseAmount(weightText)
                                val paid = Money.parseCents(paidText)
                                val paidBad = paidText.isNotBlank() && paid == null
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        weightText, { weightText = it }, singleLine = true, label = { Text(stringResource(R.string.weight_with_unit_label, unitLabel)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f), isError = weightText.isNotBlank() && weight == null,
                                    )
                                    OutlinedTextField(
                                        paidText, { paidText = it }, singleLine = true, label = { Text(stringResource(R.string.total_paid_with_currency, s.settings.currency)) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f), isError = paidBad,
                                    )
                                }
                                offerFields()
                                Button(
                                    onClick = { weight?.let { vm.confirmWeighed(e, it, paid, expected, s, offer, offerEnd); expandedId = null } },
                                    enabled = weight != null && !paidBad && (paid != null || expected != null),
                                ) { Text(stringResource(R.string.confirm)) }
                                Text(stringResource(R.string.weighed_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else if (expanded) {
                                var text by rememberSaveable(e.id) {
                                    mutableStateOf(expected?.let { java.math.BigDecimal(it.cents).movePointLeft(2).toPlainString() } ?: "")
                                }
                                val cents = Money.parseCents(text)
                                OutlinedTextField(
                                    text, { text = it }, singleLine = true, label = { Text(stringResource(R.string.price_with_currency, s.settings.currency)) },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(), isError = text.isNotBlank() && cents == null,
                                )
                                offerFields()
                                Button(onClick = { cents?.let { vm.confirm(e, it, expected, s, offer, offerEnd); expandedId = null } }, enabled = cents != null) {
                                    Text(stringResource(R.string.confirm))
                                }
                                Text(stringResource(R.string.shopping_price_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        HorizontalDivider()
                    }
                }
                }
            }
        }
    }
}
