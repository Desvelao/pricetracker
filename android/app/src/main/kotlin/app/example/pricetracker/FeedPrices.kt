package app.example.pricetracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.example.pricetracker.domain.TextSearch
import app.example.pricetracker.ui.rememberNameOrder

/**
 * Which followed feeds' products count for one of this user's products: products sharing a barcode show up by
 * themselves; others can be linked by hand. A product whose prices are "included" adds them to this product's prices
 * and to list totals; a linked product that is gone shows "source unavailable".
 */
@Composable
fun FeedPricesDialog(
    snapshot: Snapshot,
    productId: String,
    onDismiss: () -> Unit,
    onInclude: (remoteProductId: String, author: String, included: Boolean) -> Unit,
    onUnlink: (linkId: String) -> Unit,
) {
    val matches = snapshot.remoteMatches[productId].orEmpty()
    var linking by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val order = rememberNameOrder()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (linking) R.string.feed_link_title else R.string.feed_prices)) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!linking) {
                    if (matches.isEmpty()) Text(stringResource(R.string.feed_none_matched), style = MaterialTheme.typography.bodyMedium)
                    matches.forEachIndexed { i, m ->
                        if (i > 0) HorizontalDivider()
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(m.name ?: stringResource(R.string.feed_source_unavailable))
                                val how = stringResource(if (m.link != null) R.string.feed_linked else R.string.feed_by_barcode)
                                Text(
                                    if (m.available) "${m.author} · $how" else stringResource(R.string.feed_source_unavailable_by, m.author),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (m.link != null) TextButton(onClick = { onUnlink(m.link!!.id) }) { Text(stringResource(R.string.feed_unlink)) }
                            }
                            Switch(checked = m.included, enabled = m.available, onCheckedChange = { onInclude(m.remoteProductId, m.author, it) })
                        }
                    }
                    Text(stringResource(R.string.feed_included_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(stringResource(R.string.feed_search)) }, modifier = Modifier.fillMaxWidth())
                    val shown = matches.map { it.remoteProductId }.toSet()
                    snapshot.remote.products
                        .filter { it.id !in shown && TextSearch.matches(query, listOf(it.name, it.author) + it.barcodes) }
                        .sortedWith { a, b -> order.compare(a.name, b.name) }
                        .take(100)
                        .forEach { r ->
                            Column(Modifier.fillMaxWidth().clickable { onInclude(r.id, r.author, true); linking = false; query = "" }.padding(vertical = 8.dp)) {
                                Text(r.name)
                                Text(r.author, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
        dismissButton = {
            if (!linking && snapshot.remote.products.isNotEmpty()) TextButton(onClick = { linking = true }) { Text(stringResource(R.string.feed_link_product)) }
            else if (linking) TextButton(onClick = { linking = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
