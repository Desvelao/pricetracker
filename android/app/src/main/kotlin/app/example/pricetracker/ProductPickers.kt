package app.example.pricetracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.TextSearch
import app.example.pricetracker.ui.ListSearchField
import app.example.pricetracker.ui.rememberNameOrder

/** The products a picker shows for [query]: matched like everywhere else, in alphabetical order. */
@Composable
internal fun rememberPickerResults(products: List<Product>, query: String): List<Product> {
    val order = rememberNameOrder()
    val sorted = remember(products, order) { products.sortedWith { a, b -> order.compare(a.name, b.name) } }
    return remember(sorted, query) { sorted.filter { TextSearch.matches(query, it) } }
}

/** True when the query names no existing product, so the picker offers to create it. */
internal fun canCreate(products: List<Product>, query: String): Boolean =
    query.isNotBlank() && products.none { it.name.equals(query.trim(), ignoreCase = true) }

/** Name, with the brand and pack size underneath so that products with the same name can be told apart. */
@Composable
internal fun ProductChoiceText(product: Product, modifier: Modifier = Modifier, note: String? = null) {
    Column(modifier) {
        Text(product.name, style = MaterialTheme.typography.bodyLarge)
        val size = product.packSize?.takeIf { !product.pricedPerUnit }?.let { "${java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()} ${product.packUnit.orEmpty()}".trim() }
        val details = listOfNotNull(product.brand, size, note).joinToString(" · ")
        if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun NoProductMatches() {
    Text(stringResource(R.string.no_matches), Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A "create" or "new product" row of a picker. */
@Composable
internal fun PickerAction(label: String, onClick: () -> Unit) {
    Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
}

/**
 * Picks one product. [onCreate] offers to create the typed name; [onNew] offers a new product while nothing is typed.
 */
@Composable
fun ProductPickerDialog(
    products: List<Product>, onDismiss: () -> Unit, onPick: (String) -> Unit, onCreate: ((String) -> Unit)? = null,
    title: String = stringResource(R.string.add_item), onNew: (() -> Unit)? = null,
) {
    var q by remember { mutableStateOf("") }
    val shown = rememberPickerResults(products, q)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                ListSearchField(q, { q = it }, stringResource(R.string.search_products))
                LazyColumn(Modifier.height(260.dp)) {
                    if (onNew != null && q.isBlank()) item { PickerAction(stringResource(R.string.new_product), onNew) }
                    items(shown, key = { it.id }) { p ->
                        ProductChoiceText(p, Modifier.fillMaxWidth().clickable { onPick(p.id) }.padding(vertical = 10.dp))
                    }
                    if (shown.isEmpty() && q.isNotBlank()) item { NoProductMatches() }
                    if (onCreate != null && canCreate(products, q)) item { PickerAction(stringResource(R.string.create_named, q.trim())) { onCreate(q.trim()) } }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Picks several products at once. Products already on the list are marked and still selectable (quantity + 1).
 * Creating a product from the search text adds it to the list straight away and keeps the dialog open.
 */
@Composable
fun MultiProductPickerDialog(
    products: List<Product>, onList: Set<String>, onDismiss: () -> Unit, onConfirm: (Set<String>) -> Unit, onCreate: ((String) -> Unit)? = null,
    title: String = stringResource(R.string.add_item), listedNote: String = stringResource(R.string.already_on_list),
    confirmLabel: @Composable (Int) -> String = { pluralStringResource(R.plurals.add_n_items, it, it) },
) {
    var q by remember { mutableStateOf("") }
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    val shown = rememberPickerResults(products, q)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                ListSearchField(q, { q = it }, stringResource(R.string.search_products))
                LazyColumn(Modifier.height(300.dp)) {
                    items(shown, key = { it.id }) { p ->
                        val checked = p.id in chosen
                        Row(
                            Modifier.fillMaxWidth().clickable { chosen = if (checked) chosen - p.id else chosen + p.id }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            ProductChoiceText(p, Modifier.padding(start = 12.dp), note = if (p.id in onList) listedNote else null)
                        }
                    }
                    if (shown.isEmpty() && q.isNotBlank()) item { NoProductMatches() }
                    if (onCreate != null && canCreate(products, q)) item { PickerAction(stringResource(R.string.create_named, q.trim())) { onCreate(q.trim()); q = "" } }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(chosen) }, enabled = chosen.isNotEmpty()) {
                Text(confirmLabel(chosen.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
