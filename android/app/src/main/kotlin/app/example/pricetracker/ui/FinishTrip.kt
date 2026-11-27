package app.example.pricetracker.ui

import androidx.compose.runtime.remember
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.example.pricetracker.R
import app.example.pricetracker.data.repo.AfterTrip

fun afterTripLabel(mode: AfterTrip) = when (mode) {
    AfterTrip.KEEP -> R.string.after_trip_keep
    AfterTrip.SKIP -> R.string.after_trip_skip
    AfterTrip.DELETE -> R.string.after_trip_delete
}

private fun afterTripHint(mode: AfterTrip) = when (mode) {
    AfterTrip.KEEP -> R.string.after_trip_keep_hint
    AfterTrip.SKIP -> R.string.after_trip_skip_hint
    AfterTrip.DELETE -> R.string.after_trip_delete_hint
}

/** The three after-trip modes as radio rows. */
@Composable
fun AfterTripOptions(selected: AfterTrip, onSelect: (AfterTrip) -> Unit) {
    Column(Modifier.selectableGroup()) {
        AfterTrip.entries.forEach { mode ->
            Row(
                Modifier.fillMaxWidth().selectable(selected = mode == selected, role = Role.RadioButton) { onSelect(mode) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = mode == selected, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(stringResource(afterTripLabel(mode)), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(afterTripHint(mode)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The opt-in way to end a trip with another mode: the usual Finish button applies the list's own. */
@Composable
fun FinishMenu(onDifferently: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.finish_options)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.finish_differently)) }, onClick = { open = false; onDifferently() })
        }
    }
}

/** Ends a trip with a chosen mode. [listMode] is preselected; another choice applies to this trip only. */
@Composable
fun FinishTripDialog(bought: Int, listMode: AfterTrip, onDismiss: () -> Unit, onConfirm: (AfterTrip) -> Unit) {
    var mode by rememberSaveable { mutableStateOf(listMode) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.finish_trip_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(pluralStringResource(R.plurals.finish_trip_bought, bought, bought), Modifier.padding(bottom = 8.dp))
                AfterTripOptions(mode) { mode = it }
                Text(stringResource(R.string.finish_trip_once), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(mode) }) { Text(stringResource(R.string.finish_shopping)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
