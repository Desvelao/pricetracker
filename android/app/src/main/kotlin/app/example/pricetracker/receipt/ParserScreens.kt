package app.example.pricetracker.receipt

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.PriceBook
import app.example.pricetracker.R
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ParserRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.receipt.ConfigProblem
import app.example.pricetracker.domain.receipt.DateOrder
import app.example.pricetracker.domain.receipt.DecimalMark
import app.example.pricetracker.domain.receipt.ParserConfig
import app.example.pricetracker.domain.receipt.ParserEvaluation
import app.example.pricetracker.domain.receipt.ParserMatcher
import app.example.pricetracker.domain.receipt.ParserMode
import app.example.pricetracker.domain.receipt.ParserTemplate
import app.example.pricetracker.domain.receipt.PriceStyle
import app.example.pricetracker.domain.receipt.QuantityStyle
import app.example.pricetracker.domain.receipt.RegexField
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- list ---------------------------------------------------------------------------------------------------

data class ParserRow(val parser: ParserTemplate, val storeNames: List<String>)

@HiltViewModel
class ParserListViewModel @Inject constructor(private val parsers: ParserRepository, catalog: CatalogRepository) : ViewModel() {
    val rows: StateFlow<List<ParserRow>?> = combine(parsers.observeAll(), catalog.observeStores()) { all, stores ->
        all.map { p -> ParserRow(p, stores.filter { it.parserId == p.id }.map { it.name }) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** The built-in parser cannot be edited, so "duplicate" starts a new editable parser with the same rules. */
    fun duplicateGeneric(name: String, onCreated: (String) -> Unit) {
        viewModelScope.launch { onCreated(parsers.save(ParserTemplate("", name, ParserConfig.GENERIC))) }
    }
}

@Composable
fun ParserListScreen(onBack: () -> Unit, onOpen: (String?) -> Unit, vm: ParserListViewModel = hiltViewModel()) {
    val rows by vm.rows.collectAsStateWithLifecycle()
    val copyName = stringResource(R.string.parser_generic_copy)
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.parsers_title), onBack) },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { onOpen(null) }, icon = { Icon(Icons.Default.Add, contentDescription = null) }, text = { Text(stringResource(R.string.parser_new)) })
        },
    ) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Text(stringResource(R.string.parsers_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp)) }
            items(rows.orEmpty(), key = { it.parser.id }) { row ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                    Surface(onClick = { onOpen(row.parser.id) }, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(row.parser.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
                                Tag(
                                    stringResource(if (row.parser.config.mode == ParserMode.ADVANCED) R.string.parser_advanced else R.string.parser_friendly),
                                    MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                            if (row.storeNames.isEmpty()) {
                                Text(stringResource(R.string.parser_unassigned), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.tertiary)
                            } else {
                                Text(stringResource(R.string.parser_used_by, row.storeNames.joinToString(", ")), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(stringResource(R.string.parser_generic), style = MaterialTheme.typography.titleMedium)
                                Tag(stringResource(R.string.parser_builtin), MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(stringResource(R.string.parser_generic_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedButton(onClick = { vm.duplicateGeneric(copyName) { onOpen(it) } }) { Text(stringResource(R.string.parser_duplicate)) }
                    }
                }
            }
            item { Text(stringResource(R.string.parsers_sync_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)) }
        }
    }
}

// ---- editor -------------------------------------------------------------------------------------------------

@HiltViewModel
class ParserEditViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val parsers: ParserRepository,
    private val recognizer: ReceiptRecognizer,
    private val sample: ReceiptSample,
    private val time: TimeSource,
    catalog: CatalogRepository,
    book: PriceBook,
) : ViewModel() {
    val id: String? = handle.get<String>("id")?.takeIf { it.isNotBlank() }

    val name = MutableStateFlow("")
    val config = MutableStateFlow(ParserConfig.GENERIC)
    val loaded = MutableStateFlow(id == null)
    val saving = MutableStateFlow(false)
    val loading = MutableStateFlow(false)
    val error = MutableStateFlow<Boolean?>(null)
    private var saved: Pair<String, ParserConfig> = "" to ParserConfig.GENERIC

    val sampleLines: StateFlow<List<String>?> = sample.lines
    val sampleOrigin = sample.origin
    val currency = book.snapshot.map { it.settings.currency }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "EUR")
    val problems: StateFlow<List<ConfigProblem>> = config.map { it.problems() }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val usedBy: StateFlow<List<String>> = catalog.observeStores().map { stores -> stores.filter { it.parserId == id && id != null }.map { it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** The current rules applied to the loaded text. Recomputed on every edit, never re-reading the photo or PDF. */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    val evaluation: StateFlow<ParserEvaluation?> = combine(config, name, sample.lines) { c, n, l -> Triple(c, n, l) }
        .debounce(200)
        .mapLatest { (c, n, lines) ->
            if (lines == null) null else withContext(Dispatchers.Default) { ParserMatcher.evaluate(lines, time.today(), ParserTemplate("", n, c)) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val dirty: Boolean get() = name.value != saved.first || config.value != saved.second

    init {
        if (id != null) viewModelScope.launch {
            parsers.get(id)?.let { name.value = it.name; config.value = it.config; saved = it.name to it.config }
            loaded.value = true
        }
    }

    fun edit(block: (ParserConfig) -> ParserConfig) = config.update(block)

    val canSave: Boolean get() = name.value.isNotBlank() && problems.value.isEmpty()

    fun save(onDone: () -> Unit) {
        if (!canSave || saving.value) return
        saving.value = true
        viewModelScope.launch {
            try { parsers.save(ParserTemplate(id.orEmpty(), name.value, config.value)); saved = name.value to config.value; onDone() } finally { saving.value = false }
        }
    }

    fun delete(onDone: () -> Unit) { viewModelScope.launch { id?.let { parsers.delete(it) }; saved = name.value to config.value; onDone() } }

    /** Reads a photo, image or PDF once (like a scan) and keeps its text for testing. */
    fun loadReceipt(source: ReceiptSession.Source) {
        loading.value = true
        error.value = null
        viewModelScope.launch {
            try {
                val lines = recognizer.read(source)
                if (lines.isEmpty()) error.value = true else sample.set(lines, ReceiptSample.Origin.Loaded)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error.value = true
            } finally {
                loading.value = false
            }
        }
    }

    fun paste(text: String) {
        val lines = text.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
        if (lines.isNotEmpty()) { sample.set(lines, ReceiptSample.Origin.Pasted); error.value = null }
    }

    fun clearSample() { sample.clear(); error.value = null }
    fun dismissError() { error.value = null }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParserEditScreen(onClose: () -> Unit, vm: ParserEditViewModel = hiltViewModel()) {
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val name by vm.name.collectAsStateWithLifecycle()
    val config by vm.config.collectAsStateWithLifecycle()
    val problems by vm.problems.collectAsStateWithLifecycle()
    val usedBy by vm.usedBy.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    val leave = { if (vm.dirty) confirmLeave = true else onClose() }
    BackHandler { leave() }

    Scaffold(
        topBar = {
            BackTopBar(stringResource(if (vm.id == null) R.string.parser_new else R.string.parser_edit), leave) {
                TextButton(onClick = { vm.save(onClose) }, enabled = name.isNotBlank() && problems.isEmpty()) { Text(stringResource(R.string.save)) }
            }
        },
    ) { pad ->
        if (!loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val modes = listOf(ParserMode.FRIENDLY to R.string.parser_friendly, ParserMode.ADVANCED to R.string.parser_advanced_regex)
                modes.forEachIndexed { i, (mode, label) ->
                    SegmentedButton(
                        selected = config.mode == mode, onClick = { vm.edit { it.copy(mode = mode) } },
                        shape = SegmentedButtonDefaults.itemShape(i, modes.size), modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(label)) }
                }
            }
            OutlinedTextField(
                name, { vm.name.value = it.take(80) }, label = { Text(stringResource(R.string.name)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                isError = name.isBlank() && vm.dirty, supportingText = { if (name.isBlank() && vm.dirty) Text(stringResource(R.string.error_name)) },
            )

            if (config.mode == ParserMode.FRIENDLY) FriendlyFields(config, usedBy, vm::edit) else AdvancedFields(config, problems, vm::edit)

            ParserTestPanel(vm)

            if (vm.id != null) OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.delete)) }
        }
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.parser_delete_title)) },
        text = { Text(stringResource(R.string.parser_delete_body)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(onClose) }) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text(stringResource(R.string.parser_discard_title)) },
        text = { Text(stringResource(R.string.parser_discard_body)) },
        confirmButton = { TextButton(onClick = { confirmLeave = false; onClose() }) { Text(stringResource(R.string.discard)) } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.parser_keep_editing)) } },
    )
}

@Composable
private fun SectionTitle(@androidx.annotation.StringRes text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun FriendlyFields(config: ParserConfig, usedBy: List<String>, edit: ((ParserConfig) -> ParserConfig) -> Unit) {
    SectionTitle(R.string.parser_section_which)
    OutlinedTextField(
        config.storeMatch, { v -> edit { it.copy(storeMatch = v.take(ParserConfig.MAX_TEXT)) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.parser_store_match)) }, supportingText = { Text(stringResource(R.string.parser_store_match_hint)) },
    )
    Text(
        if (usedBy.isEmpty()) stringResource(R.string.parser_assign_from_store) else stringResource(R.string.parser_used_by, usedBy.joinToString(", ")),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    SectionTitle(R.string.parser_section_lines)
    ChoiceGroup(R.string.parser_quantity, config.quantity, listOf(
        QuantityStyle.AUTO to R.string.parser_auto, QuantityStyle.BEFORE to R.string.parser_qty_before, QuantityStyle.AFTER to R.string.parser_qty_after,
        QuantityStyle.COLUMN to R.string.parser_qty_column, QuantityStyle.NONE to R.string.parser_qty_none,
    )) { v -> edit { it.copy(quantity = v) } }
    ChoiceGroup(R.string.parser_price, config.price, listOf(
        PriceStyle.AUTO to R.string.parser_auto, PriceStyle.LINE_TOTAL to R.string.parser_price_total, PriceStyle.UNIT_THEN_TOTAL to R.string.parser_price_unit_total,
    )) { v -> edit { it.copy(price = v) } }
    NumberFormatFields(config, edit)

    SectionTitle(R.string.parser_section_window)
    OutlinedTextField(
        config.startMarker, { v -> edit { it.copy(startMarker = v.take(ParserConfig.MAX_TEXT)) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.parser_start_marker)) }, supportingText = { Text(stringResource(R.string.parser_marker_hint)) },
    )
    OutlinedTextField(
        config.endMarker, { v -> edit { it.copy(endMarker = v.take(ParserConfig.MAX_TEXT)) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.parser_end_marker)) },
    )

    SectionTitle(R.string.parser_section_words)
    WordsEditor(R.string.parser_ignore_words, config.ignoreWords) { v -> edit { it.copy(ignoreWords = v) } }
    WordsEditor(R.string.parser_discount_words, config.discountWords) { v -> edit { it.copy(discountWords = v) } }
    WordsEditor(R.string.parser_total_words, config.totalWords) { v -> edit { it.copy(totalWords = v) } }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = config.keepBuiltIn, onCheckedChange = { v -> edit { it.copy(keepBuiltIn = v) } })
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.parser_keep_builtin))
            Text(stringResource(R.string.parser_keep_builtin_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NumberFormatFields(config: ParserConfig, edit: ((ParserConfig) -> ParserConfig) -> Unit) {
    ChoiceGroup(R.string.parser_decimal, config.decimal, listOf(
        DecimalMark.AUTO to R.string.parser_auto, DecimalMark.COMMA to R.string.parser_decimal_comma, DecimalMark.DOT to R.string.parser_decimal_dot,
    )) { v -> edit { it.copy(decimal = v) } }
    ChoiceGroup(R.string.parser_date_order, config.dateOrder, listOf(
        DateOrder.AUTO to R.string.parser_auto, DateOrder.DAY_FIRST to R.string.parser_day_first, DateOrder.MONTH_FIRST to R.string.parser_month_first,
    )) { v -> edit { it.copy(dateOrder = v) } }
}

@Composable
private fun AdvancedFields(config: ParserConfig, problems: List<ConfigProblem>, edit: ((ParserConfig) -> ParserConfig) -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
        Text(stringResource(R.string.parser_regex_note), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
    }
    @Composable
    fun field(kind: RegexField, label: Int, hint: Int?, value: String, set: (ParserConfig, String) -> ParserConfig) {
        val problem = problems.firstOrNull { it.field == kind }
        OutlinedTextField(
            value, { v -> edit { set(it, v.take(ParserConfig.MAX_REGEX_LENGTH * 2)) } }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(label)) },
            textStyle = TextStyle(fontFamily = FontFamily.Monospace), isError = problem != null, minLines = 1, maxLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
            supportingText = {
                when {
                    problem != null -> Text(stringResource(when (problem.reason) {
                        ConfigProblem.Reason.TooLong -> R.string.parser_regex_too_long
                        ConfigProblem.Reason.Invalid -> R.string.parser_regex_invalid
                        ConfigProblem.Reason.MissingGroup -> R.string.parser_regex_missing_group
                    }, problem.detail ?: ""))
                    hint != null -> Text(stringResource(hint))
                }
            },
        )
    }
    field(RegexField.Item, R.string.parser_rx_item, R.string.parser_rx_item_hint, config.itemRegex) { c, v -> c.copy(itemRegex = v) }
    field(RegexField.Total, R.string.parser_rx_total, R.string.parser_rx_total_hint, config.totalRegex) { c, v -> c.copy(totalRegex = v) }
    field(RegexField.Date, R.string.parser_rx_date, R.string.parser_rx_date_hint, config.dateRegex) { c, v -> c.copy(dateRegex = v) }
    field(RegexField.Store, R.string.parser_rx_store, R.string.parser_rx_store_hint, config.storeRegex) { c, v -> c.copy(storeRegex = v) }
    field(RegexField.Ignore, R.string.parser_rx_ignore, null, config.ignoreRegex) { c, v -> c.copy(ignoreRegex = v) }
    field(RegexField.Discount, R.string.parser_rx_discount, null, config.discountRegex) { c, v -> c.copy(discountRegex = v) }
    NumberFormatFields(config, edit)
    OutlinedTextField(
        config.startMarker, { v -> edit { it.copy(startMarker = v.take(ParserConfig.MAX_TEXT)) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.parser_start_marker)) },
    )
    OutlinedTextField(
        config.endMarker, { v -> edit { it.copy(endMarker = v.take(ParserConfig.MAX_TEXT)) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.parser_end_marker)) },
    )
    OutlinedTextField(
        config.storeMatch, { v -> edit { it.copy(storeMatch = v.take(ParserConfig.MAX_TEXT)) } }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.parser_store_match)) }, supportingText = { Text(stringResource(R.string.parser_store_match_hint)) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceGroup(@androidx.annotation.StringRes title: Int, selected: T, options: List<Pair<T, Int>>, onSelect: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, label) in options) FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(stringResource(label)) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordsEditor(@androidx.annotation.StringRes title: Int, words: List<String>, onChange: (List<String>) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (word in words) InputChip(
                selected = false, onClick = { onChange(words - word) }, label = { Text(word) },
                trailingIcon = { Icon(Icons.Default.Close, contentDescription = stringResource(R.string.parser_remove_word, word)) },
            )
            if (words.size < ParserConfig.MAX_WORDS) OutlinedButton(onClick = { adding = true }) {
                Icon(Icons.Default.Add, contentDescription = null)
                Text(stringResource(R.string.parser_add_word))
            }
        }
    }
    if (adding) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(title)) },
            text = { OutlinedTextField(text, { text = it.take(ParserConfig.MAX_TEXT) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = { TextButton(onClick = { adding = false; if (text.isNotBlank()) onChange((words + text.trim()).distinct()) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.add)) } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---- test against a loaded receipt --------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ParserTestPanel(vm: ParserEditViewModel) {
    val lines by vm.sampleLines.collectAsStateWithLifecycle()
    val origin by vm.sampleOrigin.collectAsStateWithLifecycle()
    val evaluation by vm.evaluation.collectAsStateWithLifecycle()
    val loading by vm.loading.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val currency by vm.currency.collectAsStateWithLifecycle()
    val money = rememberMoney(currency)
    var picking by remember { mutableStateOf(false) }
    var pasting by remember { mutableStateOf(false) }

    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.parser_test_title), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(
                    when (origin) {
                        ReceiptSample.Origin.Scan -> R.string.parser_test_from_scan
                        ReceiptSample.Origin.Loaded -> R.string.parser_test_from_loaded
                        ReceiptSample.Origin.Pasted -> R.string.parser_test_from_pasted
                        ReceiptSample.Origin.None -> R.string.parser_test_hint
                    },
                ),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picking = true }, enabled = !loading) { Text(stringResource(R.string.parser_load_receipt)) }
                OutlinedButton(onClick = { pasting = true }, enabled = !loading) { Text(stringResource(R.string.parser_paste_text)) }
                if (lines != null) TextButton(onClick = vm::clearSample) { Text(stringResource(R.string.parser_clear_sample)) }
            }
            if (loading) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.padding(4.dp))
                Text(stringResource(R.string.reading_receipt))
            }
            if (error == true) Text(stringResource(R.string.parser_test_failed), color = MaterialTheme.colorScheme.error)

            val e = evaluation
            if (lines != null && e != null) {
                val r = e.receipt
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val good = MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                    val warn = MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                    val neutral = MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
                    val n = r.items.size
                    Tag(pluralStringResource(R.plurals.parser_lines_read, n, n), if (n > 0) good.first else warn.first, if (n > 0) good.second else warn.second)
                    val short = e.shortCents
                    when {
                        r.totalCents == null -> Tag(stringResource(R.string.parser_no_total), warn.first, warn.second)
                        e.addsUp -> Tag(stringResource(R.string.parser_total_found_adds, money(r.totalCents!!)), good.first, good.second)
                        short != null && short > 0 -> Tag(stringResource(R.string.parser_short, money(short)), warn.first, warn.second)
                        short != null -> Tag(stringResource(R.string.parser_over, money(abs(short))), warn.first, warn.second)
                    }
                    Tag(if (r.storeName != null) stringResource(R.string.parser_store_is, r.storeName!!) else stringResource(R.string.parser_no_store), if (r.storeName != null) good.first else neutral.first, if (r.storeName != null) good.second else neutral.second)
                    Tag(if (r.date != null) r.date.toString() else stringResource(R.string.parser_no_date), if (r.date != null) good.first else neutral.first, if (r.date != null) good.second else neutral.second)
                    if (e.textMatches) Tag(stringResource(R.string.parser_text_matches), good.first, good.second)
                    if (r.timedOut) Tag(stringResource(R.string.parser_timed_out), warn.first, warn.second)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (item in r.items) {
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(item.rawText, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                val detail = buildString {
                                    append(if (item.weighed) "${item.quantity} ${item.unit ?: "kg"}" else "${item.quantity.toInt()}")
                                    item.unitCents?.let { append(" × ").append(money(it)) }
                                    if (item.discountCents > 0) append("  −").append(money(item.discountCents))
                                }
                                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text(money(item.netCents), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                ScannedTextButton(lines.orEmpty())
            }
        }
    }

    if (picking) ReceiptSourcePicker(onDismiss = { picking = false }, onPicked = { uri, isPdf -> picking = false; vm.loadReceipt(ReceiptSession.Source(uri, isPdf)) })
    if (pasting) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasting = false },
            title = { Text(stringResource(R.string.parser_paste_text)) },
            text = {
                OutlinedTextField(
                    text, { text = it.take(20_000) }, modifier = Modifier.fillMaxWidth(), minLines = 6, maxLines = 12,
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace), supportingText = { Text(stringResource(R.string.parser_paste_hint)) },
                )
            },
            confirmButton = { TextButton(onClick = { pasting = false; vm.paste(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.parser_use_text)) } },
            dismissButton = { TextButton(onClick = { pasting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
