package app.example.pricetracker.textimport

import app.example.pricetracker.ProductPickerDialog
import app.example.pricetracker.data.repo.SettingsRepository
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.R
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ImportTarget
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.TextImportRepository
import app.example.pricetracker.domain.textimport.ImportDecision
import app.example.pricetracker.domain.textimport.ImportDraft
import app.example.pricetracker.domain.textimport.TextImportParser
import app.example.pricetracker.ui.BackTopBar
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the imported items go: nowhere, an existing list, or a new one. */
sealed interface Destination {
    data object None : Destination
    data class Existing(val id: String) : Destination
    data object New : Destination
}

@HiltViewModel
class TextImportViewModel @Inject constructor(
    private val session: TextImportSession,
    private val catalog: CatalogRepository,
    lists: ListRepository,
    private val importer: TextImportRepository,
    private val settings: SettingsRepository,
) : ViewModel() {
    val text = session.text
    val draft = session.draft
    val products = catalog.observeProducts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val listChoices = lists.observeLists().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val destination = MutableStateFlow<Destination>(Destination.New)
    val newListName = MutableStateFlow(session.suggestedListName)
    val saving = MutableStateFlow(false)

    fun setText(value: String) { text.value = value.take(50_000) }

    fun review(onReady: () -> Unit) {
        viewModelScope.launch {
            val current = catalog.observeProducts().first()
            val parsed = TextImportParser.parse(text.value)
            draft.value = ImportDraft.build(parsed, current)
            onReady()
        }
    }

    fun edit(block: (ImportDraft) -> ImportDraft) = draft.update { it?.let(block) }

    fun save(onDone: (String?) -> Unit) {
        val d = draft.value ?: return
        if (!d.canSave || saving.value) return
        saving.value = true
        viewModelScope.launch {
            val target = when (val dest = destination.value) {
                Destination.None -> ImportTarget.None
                is Destination.Existing -> ImportTarget.ExistingList(dest.id)
                Destination.New -> ImportTarget.NewList(newListName.value)
            }
            val result = importer.import(d.toPlan(), target)
            session.clear()
            saving.value = false
            onDone(result.listId)
        }
    }
}

@Composable
fun ImportTextScreen(onClose: () -> Unit, onReview: () -> Unit, vm: TextImportViewModel = hiltViewModel()) {
    val text by vm.text.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val count = remember(text) { TextImportParser.parse(text).size }
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.import_text_title), onBack = onClose) },
        bottomBar = {
            Button(
                onClick = { vm.review(onReview) }, enabled = count > 0,
                modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.import_review_lines, count)) }
        },
    ) { pad ->
        Column(
            Modifier.padding(pad).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.import_text_intro), color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = text, onValueChange = vm::setText,
                label = { Text(stringResource(R.string.import_text_label)) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pasteFrom(ctx)?.let(vm::setText) }) { Text(stringResource(R.string.import_paste)) }
                TextButton(onClick = { vm.setText("") }, enabled = text.isNotEmpty()) { Text(stringResource(R.string.import_clear)) }
            }
            Text(stringResource(R.string.import_keep_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun pasteFrom(ctx: Context): String? =
    ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(ctx)?.toString()

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImportReviewScreen(onClose: () -> Unit, onDone: (String?) -> Unit, vm: TextImportViewModel = hiltViewModel()) {
    val draft by vm.draft.collectAsStateWithLifecycle()
    val products by vm.products.collectAsStateWithLifecycle()
    val listChoices by vm.listChoices.collectAsStateWithLifecycle()
    val destination by vm.destination.collectAsStateWithLifecycle()
    val newListName by vm.newListName.collectAsStateWithLifecycle()
    val saving by vm.saving.collectAsStateWithLifecycle()
    val d = draft
    if (d == null) { androidx.compose.runtime.LaunchedEffect(Unit) { onClose() }; return }
    val productName = remember(products) { products.associate { it.id to it.name } }
    // The line for which any existing product is being searched.
    var choosing by remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
    choosing?.let { index ->
        ProductPickerDialog(
            products = products, title = stringResource(R.string.choose_a_product), onDismiss = { choosing = null },
            onPick = { id -> choosing = null; vm.edit { it.withDecision(index, ImportDecision.Match(id)) } },
        )
    }

    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.import_review_title), onBack = onClose) },
        bottomBar = {
            Button(
                onClick = { vm.save(onDone) }, enabled = d.canSave && !saving,
                modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 52.dp),
            ) { Text(stringResource(R.string.import_save, d.newCount + d.matchedCount)) }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.textimport_summary, d.newCount, d.matchedCount, d.skippedCount),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.import_include_checked), Modifier.weight(1f))
                        Switch(checked = d.includeChecked, onCheckedChange = { v -> vm.edit { it.withIncludeChecked(v) } })
                    }
                }
            }
            itemsIndexed(d.lines) { index, line ->
                val skippedByCheck = line.checked && !d.includeChecked
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = line.name, onValueChange = { v -> vm.edit { it.withName(index, v.take(TextImportParser.MAX_NAME)) } },
                                singleLine = true, enabled = !skippedByCheck, modifier = Modifier.weight(1f),
                            )
                            val lessLabel = stringResource(R.string.decrease_quantity_of, line.name)
                            val moreLabel = stringResource(R.string.increase_quantity_of, line.name)
                            TextButton(onClick = { vm.edit { it.withQuantity(index, line.quantity - 1) } }, enabled = !skippedByCheck && line.quantity > 1, modifier = Modifier.semantics { contentDescription = lessLabel }) { Text("−") }
                            Text("× ${line.quantity}")
                            TextButton(onClick = { vm.edit { it.withQuantity(index, line.quantity + 1) } }, enabled = !skippedByCheck, modifier = Modifier.semantics { contentDescription = moreLabel }) { Text("+") }
                        }
                        if (skippedByCheck) {
                            Text(stringResource(R.string.import_checked_skipped), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val matchedId = (line.decision as? ImportDecision.Match)?.productId
                                line.exactId?.let { exactId ->
                                    FilterChip(
                                        selected = matchedId == exactId, onClick = { vm.edit { it.withDecision(index, ImportDecision.Match(exactId)) } },
                                        label = { Text(stringResource(R.string.import_matches, productName[exactId] ?: line.name)) },
                                    )
                                }
                                line.suggestions.forEach { s ->
                                    FilterChip(
                                        selected = matchedId == s.productId, onClick = { vm.edit { it.withDecision(index, ImportDecision.Match(s.productId)) } },
                                        label = { Text(stringResource(R.string.import_use, productName[s.productId] ?: "")) },
                                    )
                                }
                                // A product picked by search, when it is neither the exact match nor a suggestion.
                                matchedId?.takeIf { id -> id != line.exactId && line.suggestions.none { it.productId == id } }?.let { id ->
                                    FilterChip(selected = true, onClick = { choosing = index }, label = { Text(stringResource(R.string.import_use, productName[id] ?: "")) })
                                }
                                if (products.isNotEmpty()) FilterChip(
                                    selected = false, onClick = { choosing = index }, label = { Text(stringResource(R.string.import_choose_other)) },
                                )
                                FilterChip(
                                    selected = line.decision is ImportDecision.New, onClick = { vm.edit { it.withDecision(index, ImportDecision.New) } },
                                    label = { Text(stringResource(R.string.import_new_product)) },
                                )
                                FilterChip(
                                    selected = line.decision is ImportDecision.Skip, onClick = { vm.edit { it.withDecision(index, ImportDecision.Skip) } },
                                    label = { Text(stringResource(R.string.import_skip)) },
                                )
                            }
                        }
                    }
                }
            }
            item {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.import_add_to_list), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = destination == Destination.None, onClick = { vm.destination.value = Destination.None }, label = { Text(stringResource(R.string.import_no_list)) })
                        FilterChip(selected = destination == Destination.New, onClick = { vm.destination.value = Destination.New }, label = { Text(stringResource(R.string.import_new_list)) })
                        listChoices.forEach { l ->
                            FilterChip(selected = destination == Destination.Existing(l.id), onClick = { vm.destination.value = Destination.Existing(l.id) }, label = { Text(l.name) })
                        }
                    }
                    if (destination == Destination.New) {
                        OutlinedTextField(
                            value = newListName, onValueChange = { vm.newListName.value = it.take(60) }, singleLine = true,
                            label = { Text(stringResource(R.string.import_new_list_name)) }, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                        value = d.tag, onValueChange = { v -> vm.edit { it.withTag(v.take(30)) } }, singleLine = true,
                        label = { Text(stringResource(R.string.import_tag)) }, modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
