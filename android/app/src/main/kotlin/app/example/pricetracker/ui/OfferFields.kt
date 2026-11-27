package app.example.pricetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.example.pricetracker.R

/** The offer switch and, when on, its optional end date. [endText] is the formatted date, null for an open-ended offer. */
@Composable
fun OfferFields(
    isOffer: Boolean, endText: String?, onOffer: (Boolean) -> Unit, onPickEnd: () -> Unit, onClearEnd: () -> Unit,
    spacing: Dp = 8.dp,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacing)) {
        Row(Modifier.fillMaxWidth().toggleable(isOffer, role = Role.Switch, onValueChange = onOffer), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.offer_price), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.offer_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = isOffer, onCheckedChange = null)
        }
        if (isOffer) OfferEndRow(endText, onPickEnd, onClearEnd)
    }
}

@Composable
fun OfferEndRow(endText: String?, onPick: () -> Unit, onClear: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(endText?.let { stringResource(R.string.offer_until, it) } ?: stringResource(R.string.offer_no_end), Modifier.weight(1f))
        TextButton(onClick = onPick) { Text(stringResource(R.string.set_end_date)) }
        if (endText != null) TextButton(onClick = onClear) { Text(stringResource(R.string.clear)) }
    }
}
