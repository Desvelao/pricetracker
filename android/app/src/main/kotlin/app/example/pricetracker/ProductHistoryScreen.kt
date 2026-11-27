package app.example.pricetracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.pluralStringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.HistoryStore
import app.example.pricetracker.ui.PriceHistoryChart
import app.example.pricetracker.ui.PriceStatsCard
import app.example.pricetracker.ui.StoreFilterChips
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn

@HiltViewModel
class ProductHistoryViewModel @Inject constructor(handle: SavedStateHandle, book: PriceBook) : ViewModel() {
    val productId: String = checkNotNull(handle["id"])
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

/** The product's price history in full: chart, store and range filters, and the statistics. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductHistoryScreen(onBack: () -> Unit, vm: ProductHistoryViewModel = hiltViewModel()) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val s = snap
    val product = s?.productById?.get(vm.productId)
    var storeFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var period by rememberSaveable { mutableStateOf(HistoryPeriod.ALL) }
    var customFrom by rememberSaveable { mutableStateOf<Long?>(null) }   // epoch day
    var customTo by rememberSaveable { mutableStateOf<Long?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    Scaffold(topBar = { BackTopBar(product?.name ?: stringResource(R.string.price_history), onBack) }) { pad ->
        if (s == null || product == null) return@Scaffold
        val money = rememberMoney(s.settings.currency)
        val locale = currentLocale()
        val all = s.recordsByProduct[product.id].orEmpty()
        val stores = remember(all, s) {
            all.map { it.storeId }.distinct().mapNotNull { id -> s.storeById[id]?.let { HistoryStore(id, it.name) } }.sortedBy { it.name }
        }
        val (from, to) = periodBounds(period, s.today, customFrom?.let(LocalDate::ofEpochDay), customTo?.let(LocalDate::ofEpochDay))
        val records = remember(all, from, to) { filterByPeriod(all, from, to) }
        val dateFmt = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
        Column(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (stores.size > 1) StoreFilterChips(stores, storeFilter) { storeFilter = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HistoryPeriod.entries.forEach { p ->
                    FilterChip(period == p, {
                        // Custom opens the picker first; the period only switches once dates are chosen.
                        if (p == HistoryPeriod.CUSTOM && customFrom == null) picking = true else period = p
                    }, { Text(stringResource(p.label)) })
                }
            }
            if (period == HistoryPeriod.CUSTOM && from != null && to != null) {
                OutlinedCard(onClick = { picking = true }, Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.history_period), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("${from.format(dateFmt)} – ${to.format(dateFmt)}", style = MaterialTheme.typography.titleMedium)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(pluralStringResource(R.plurals.history_period_prices, records.size, records.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.history_period_change), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            if (records.none { storeFilter == null || it.storeId == storeFilter }) {
                if (all.isNotEmpty() && period != HistoryPeriod.ALL) {
                    Text(stringResource(R.string.history_period_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton({ period = HistoryPeriod.ALL }) { Text(stringResource(R.string.history_show_all)) }
                } else {
                    Text(stringResource(R.string.history_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                PriceHistoryChart(records, stores, storeFilter, money, locale, height = 240.dp)
                PriceStatsCard(records, storeFilter, money, locale)
                if (period == HistoryPeriod.CUSTOM) {
                    Text(stringResource(R.string.history_period_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (picking) {
            PeriodDialog(
                from = customFrom?.let(LocalDate::ofEpochDay) ?: s.today.minusMonths(3),
                to = customTo?.let(LocalDate::ofEpochDay) ?: s.today,
                today = s.today,
                onDismiss = { picking = false },
                onPick = { f, t -> customFrom = f.toEpochDay(); customTo = t.toEpochDay(); period = HistoryPeriod.CUSTOM; picking = false },
            )
        }
    }
}

/** A date-range picker for the history period; nothing after today can be chosen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PeriodDialog(from: LocalDate, to: LocalDate, today: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate, LocalDate) -> Unit) {
    fun LocalDate.millis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun Long.day() = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = from.millis(),
        initialSelectedEndDateMillis = to.millis(),
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = !utcTimeMillis.day().isAfter(today)
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val start = state.selectedStartDateMillis?.day() ?: return@TextButton
                    onPick(start, state.selectedEndDateMillis?.day() ?: start)
                },
                enabled = state.selectedStartDateMillis != null,
            ) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    ) { DateRangePicker(state, Modifier.height(500.dp)) }
}
