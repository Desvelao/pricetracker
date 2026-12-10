package app.example.pricetracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.example.pricetracker.domain.RemoteMatcher
import app.example.pricetracker.domain.RemoteProduct
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.formatAmount

/** "Mine | Feeds (n)": the Products tab's switch between this user's products and those of followed feeds. */
@Composable
fun FeedsModeRow(feeds: Boolean, count: Int, onPick: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        SegmentedButton(selected = !feeds, onClick = { onPick(false) }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
            Text(stringResource(R.string.products_mine))
        }
        SegmentedButton(selected = feeds, onClick = { onPick(true) }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
            Text(stringResource(R.string.products_feeds, count))
        }
    }
}

/** Pull to refresh (sync) where [enabled]; otherwise just the content. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshBox(enabled: Boolean, refreshing: Boolean, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    if (enabled) PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = modifier.fillMaxWidth(), content = content)
    else Box(modifier.fillMaxWidth(), content = content)
}

/**
 * Products in the feeds this user follows ([rows]: already searched, filtered and sorted; [total] before that), read-only
 * and other people's, each with its cheapest current price (or the filtered store's). One that
 * is already shown with a product of this user's (linked, or the same barcode) opens it; any other can be added (a copy
 * of it, linked, so its prices count) or linked to an existing product.
 */
@Composable
fun FeedProductsList(
    snapshot: Snapshot,
    rows: List<FeedRow>,
    total: Int,
    money: (Long) -> String,
    onOpenProduct: (String) -> Unit,
    onOpenFeeds: () -> Unit,
    onAdd: (RemoteProduct) -> Unit,
    onLink: (localProductId: String, remote: RemoteProduct) -> Unit,
) {
    val locale = currentLocale()
    val mine = remember(snapshot) { RemoteMatcher.localByRemote(snapshot.remoteMatches) }
    var linking by remember { mutableStateOf<RemoteProduct?>(null) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "follow") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.feed_products_hint), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onOpenFeeds) { Text(stringResource(R.string.feed_follow_feeds)) }
            }
        }
        if (total == 0) item(key = "empty") {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.feed_products_empty), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FilledTonalButton(onClick = onOpenFeeds) { Text(stringResource(R.string.feed_find_feeds)) }
            }
        } else if (rows.isEmpty()) item(key = "nomatch") {
            Text(stringResource(R.string.no_matches), Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(rows, key = { it.remote.id }) { feedRow ->
            val r = feedRow.remote
            val best = feedRow.row.headline
            val local = mine[r.id].orEmpty().mapNotNull { snapshot.productById[it] }
            // Opens the matching product of this user's; a card without one is not clickable but must not look disabled.
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth().clickable(enabled = local.isNotEmpty()) { local.firstOrNull()?.let { onOpenProduct(it.id) } },
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = MaterialTheme.typography.titleMedium)
                            val details = listOfNotNull(r.brand, r.packSize?.let { size -> formatAmount(size, locale) + (r.packUnit?.let { " $it" } ?: "") })
                            if (details.isNotEmpty()) Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(stringResource(R.string.feed_by, r.author), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (best != null) Column(horizontalAlignment = Alignment.End) {
                            Text(money(best.cents), style = MaterialTheme.typography.titleMedium)
                            Text(snapshot.remoteStoreById[best.storeId]?.name ?: "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (local.isNotEmpty()) {
                        Text(stringResource(R.string.feed_in_your_products, local.joinToString { it.name }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { onAdd(r) }) { Text(stringResource(R.string.feed_add)) }
                        OutlinedButton(onClick = { linking = r }) { Text(stringResource(R.string.feed_link)) }
                    }
                }
            }
        }
    }
    linking?.let { r ->
        ProductPickerDialog(
            products = snapshot.products, onDismiss = { linking = null },
            onPick = { id -> onLink(id, r); linking = null },
            title = stringResource(R.string.feed_link_to, r.name),
        )
    }
}
