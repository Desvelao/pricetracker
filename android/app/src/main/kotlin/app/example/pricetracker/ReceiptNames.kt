package app.example.pricetracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.AliasRepository
import app.example.pricetracker.domain.receipt.AliasMatcher
import app.example.pricetracker.domain.receipt.ReceiptAlias
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.SEARCH_ITEM_KEY
import app.example.pricetracker.ui.rememberNameOrder
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The remembered receipt names, for the product screen and the store screens. */
@HiltViewModel
class AliasViewModel @Inject constructor(book: PriceBook, private val repository: AliasRepository) : ViewModel() {
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val aliases = repository.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun save(id: String?, storeId: String, productId: String, text: String) {
        viewModelScope.launch { repository.save(id, storeId, productId, text) }
    }

    fun delete(id: String) { viewModelScope.launch { repository.delete(id) } }
}

/** What the edit dialog starts from; a null [id] adds a new name. */
private data class AliasEdit(val id: String?, val text: String, val storeId: String?, val productId: String?)

private fun ReceiptAlias.toEdit() = AliasEdit(id, key, storeId, productId)

/** The "Receipt names" section of the product screen. */
@Composable
fun ProductReceiptNames(productId: String, snapshot: Snapshot, vm: AliasViewModel = hiltViewModel()) {
    val aliases by vm.aliases.collectAsStateWithLifecycle()
    val all = aliases ?: return
    var editing by remember { mutableStateOf<AliasEdit?>(null) }
    var deleting by remember { mutableStateOf<ReceiptAlias?>(null) }
    val order = rememberNameOrder()
    // Names of a deleted store are hidden.
    val mine = all.filter { it.productId == productId && it.storeId in snapshot.storeById }
        .sortedWith { a, b ->
            order.compare(snapshot.storeById[a.storeId]?.name ?: "", snapshot.storeById[b.storeId]?.name ?: "")
                .takeIf { it != 0 } ?: order.compare(a.key, b.key)
        }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.receipt_names), style = MaterialTheme.typography.titleMedium)
        if (mine.isEmpty()) Text(stringResource(R.string.receipt_names_empty_product), color = MaterialTheme.colorScheme.onSurfaceVariant)
        mine.forEach { alias ->
            AliasCard(alias.key, snapshot.storeById[alias.storeId]?.name ?: "", onEdit = { editing = alias.toEdit() }, onDelete = { deleting = alias })
        }
        OutlinedButton(onClick = { editing = AliasEdit(null, "", null, productId) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.add_receipt_name))
        }
    }
    AliasDialogs(editing, deleting, all, snapshot, vm, onEditDone = { editing = null }, onDeleteDone = { deleting = null })
}

/** Every receipt name remembered at one store. */
@Composable
fun StoreAliasesScreen(storeId: String, onBack: () -> Unit, vm: AliasViewModel = hiltViewModel()) {
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val aliases by vm.aliases.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<AliasEdit?>(null) }
    var deleting by remember { mutableStateOf<ReceiptAlias?>(null) }
    val order = rememberNameOrder()
    val s = snap
    val store = s?.storeById?.get(storeId)

    Scaffold(
        topBar = { BackTopBar(store?.let { "${stringResource(R.string.receipt_names)} · ${it.name}" } ?: "", onBack) },
        floatingActionButton = {
            if (store != null) ExtendedFloatingActionButton(
                onClick = { editing = AliasEdit(null, "", storeId, null) },
                icon = { Icon(Icons.Filled.Add, null) }, text = { Text(stringResource(R.string.add_receipt_name)) },
            )
        },
    ) { pad ->
        val all = aliases
        if (s == null || store == null || all == null) return@Scaffold
        val rows = storeAliasRows(all, s.productById, storeId, order)
        val shown = filterAliasRows(rows, query)
        val listState = rememberLazyListState()
        // The bottom space keeps the last row clear of the button.
        LazyColumn(Modifier.padding(pad).consumeWindowInsets(pad).imePadding(), state = listState, contentPadding = PaddingValues(16.dp, 16.dp, 16.dp, 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rows.isEmpty()) item { Text(stringResource(R.string.receipt_names_empty_store), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else {
                item(key = SEARCH_ITEM_KEY) { ListSearchField(query, { query = it }, stringResource(R.string.search_receipt_names), listState = listState) }
                if (shown.isEmpty()) item { Text(stringResource(R.string.receipt_names_no_matches), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(shown, key = { it.alias.id }) { row ->
                AliasCard(
                    row.alias.key, listOfNotNull(row.product.name, row.product.brand).joinToString(" · "),
                    onEdit = { editing = row.alias.toEdit() }, onDelete = { deleting = row.alias },
                )
            }
        }
        AliasDialogs(editing, deleting, all, s, vm, onEditDone = { editing = null }, onDeleteDone = { deleting = null })
    }
}

@Composable
private fun AliasCard(text: String, detail: String, onEdit: () -> Unit, onDelete: () -> Unit) {
    Card(onClick = onEdit, modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.titleSmall)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, stringResource(R.string.edit_receipt_name)) }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, stringResource(R.string.remove_receipt_name)) }
        }
    }
}

@Composable
private fun AliasDialogs(
    editing: AliasEdit?, deleting: ReceiptAlias?, aliases: List<ReceiptAlias>, snapshot: Snapshot, vm: AliasViewModel,
    onEditDone: () -> Unit, onDeleteDone: () -> Unit,
) {
    editing?.let { start ->
        AliasEditDialog(start, aliases, snapshot, onDismiss = onEditDone) { storeId, productId, text ->
            vm.save(start.id, storeId, productId, text)
            onEditDone()
        }
    }
    deleting?.let { alias ->
        AlertDialog(
            onDismissRequest = onDeleteDone,
            title = { Text(stringResource(R.string.remove_receipt_name_title)) },
            text = { Text(stringResource(R.string.remove_receipt_name_body, alias.key, snapshot.storeById[alias.storeId]?.name ?: "")) },
            confirmButton = { TextButton(onClick = { vm.delete(alias.id); onDeleteDone() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = onDeleteDone) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun AliasEditDialog(
    start: AliasEdit, aliases: List<ReceiptAlias>, snapshot: Snapshot, onDismiss: () -> Unit,
    onSave: (storeId: String, productId: String, text: String) -> Unit,
) {
    var text by remember { mutableStateOf(start.text) }
    var storeId by remember { mutableStateOf(start.storeId) }
    var productId by remember { mutableStateOf(start.productId) }
    var picking by remember { mutableStateOf(false) }
    val key = AliasMatcher.keyOf(text)
    val product = productId?.let { snapshot.productById[it] }
    // Another name with the same text at the same store, pointing somewhere else.
    val taken = aliases.firstOrNull { it.id != start.id && it.storeId == storeId && it.key == key && it.productId != productId }
        ?.let { snapshot.productById[it.productId] }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (start.id == null) R.string.add_receipt_name else R.string.edit_receipt_name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val bad = text.isNotBlank() && key == null
                OutlinedTextField(
                    text, { text = it }, singleLine = true, label = { Text(stringResource(R.string.receipt_text)) },
                    modifier = Modifier.fillMaxWidth(), isError = bad,
                    supportingText = when {
                        bad -> ({ Text(stringResource(R.string.receipt_text_invalid)) })
                        key != null && key != text -> ({ Text(stringResource(R.string.receipt_matches_as, key)) })
                        else -> null
                    },
                )
                PickerField(
                    label = stringResource(R.string.store), value = storeId?.let { snapshot.storeById[it]?.name } ?: "",
                    options = snapshot.stores.map { it.id to it.name }, onPick = { storeId = it },
                )
                Text(stringResource(R.string.receipt_name_product), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(product?.name ?: stringResource(R.string.choose_a_product_label))
                }
                taken?.let { Text(stringResource(R.string.receipt_name_taken, it.name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val s = storeId
            val p = product
            TextButton(onClick = { if (s != null && p != null) onSave(s, p.id, text) }, enabled = key != null && s != null && p != null) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) ProductPickerDialog(
        products = snapshot.products, title = stringResource(R.string.choose_a_product_label),
        onDismiss = { picking = false }, onPick = { productId = it; picking = false },
    )
}
