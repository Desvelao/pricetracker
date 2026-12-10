package app.example.pricetracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.example.pricetracker.domain.FeedMembership
import app.example.pricetracker.domain.FeedSetup
import app.example.pricetracker.domain.OwnFeed
import app.example.pricetracker.ui.FeedIcon

/** A small "shared in a feed" mark for a product row, described for screen readers by the feeds' names. */
@Composable
fun FeedMark(feeds: List<OwnFeed>, modifier: Modifier = Modifier) {
    if (feeds.isEmpty()) return
    val description = stringResource(R.string.in_feeds, feeds.joinToString { it.name })
    Icon(
        FeedIcon, contentDescription = null,
        modifier = modifier.size(16.dp).semantics { contentDescription = description },
        tint = MaterialTheme.colorScheme.primary,
    )
}

/** Adds the selected products to a feed, or removes them from it (bulk action on Products). */
@Composable
fun BulkFeedDialog(count: Int, feeds: List<OwnFeed>, onDismiss: () -> Unit, onApply: (feedId: String, add: Boolean) -> Unit) {
    var chosen by remember { mutableStateOf(feeds.singleOrNull()?.id) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(pluralStringResource(R.plurals.bulk_feeds_title, count, count)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                feeds.forEach { f ->
                    Row(Modifier.fillMaxWidth().clickable { chosen = f.id }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = chosen == f.id, onClick = null)
                        Text(f.name, Modifier.padding(start = 12.dp))
                    }
                }
                Text(stringResource(R.string.bulk_feeds_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(enabled = chosen != null, onClick = { chosen?.let { onApply(it, true) } }) { Text(stringResource(R.string.bulk_feeds_add)) } },
        dismissButton = {
            Row {
                TextButton(enabled = chosen != null, onClick = { chosen?.let { onApply(it, false) } }) { Text(stringResource(R.string.bulk_feeds_remove)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** Which feeds one product is shared in: tick to share it in a feed, untick to stop (a store or "all" rule keeps it in). */
@Composable
fun ProductFeedsDialog(productId: String, setup: FeedSetup, storesByProduct: Map<String, Set<String>>, onToggle: (feedId: String, on: Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.product_feeds_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                setup.feeds.forEach { f ->
                    val explicit = setup.rules.any { it.feedId == f.id && it.kind == "product" && it.targetId == productId }
                    val inFeed = productId in FeedMembership.productsOf(f.id, setup, storesByProduct)
                    val indirect = inFeed && !explicit
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !indirect) { onToggle(f.id, !explicit) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = inFeed, onCheckedChange = null, enabled = !indirect)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(f.name)
                            if (indirect) Text(stringResource(R.string.feed_via_rule_short), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else if (!f.published) Text(stringResource(R.string.feed_not_published), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    )
}
