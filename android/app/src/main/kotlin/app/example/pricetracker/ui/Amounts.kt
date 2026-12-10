package app.example.pricetracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.example.pricetracker.R
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

// Products priced per unit of measure (kg, L, m, dozen, ...): amounts estimated on a list and measured at the till.

/** The unit a product priced per unit is sold in: the user's own text, trimmed ("l" is shown as "L"); "unit" when blank. */
fun unitLabel(packUnit: String?): String {
    val u = packUnit?.trim().orEmpty()
    return when {
        u.isEmpty() -> "unit"
        u.lowercase() == "l" -> "L"
        else -> u
    }
}

fun formatAmount(amount: Double, locale: Locale): String = DecimalFormat("0.###", DecimalFormatSymbols(locale)).format(amount)

/** A positive amount with a decimal point or comma; null when blank, invalid or absurd. */
fun parseAmount(text: String): Double? {
    val s = text.trim().replace(',', '.')
    if (s.isEmpty() || s.length > 10) return null
    return s.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.001 && it <= 9999.0 }
}

/** Asks for an amount in [unit] (a list item's estimate). */
@Composable
fun AmountDialog(
    productName: String, unit: String, current: Double, onDismiss: () -> Unit,
    hint: String = stringResource(R.string.amount_hint), label: String = stringResource(R.string.amount_label, unit), onConfirm: (Double) -> Unit,
) {
    val locale = currentLocale()
    var text by rememberSaveable { mutableStateOf(formatAmount(current, locale)) }
    val amount = parseAmount(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(productName) },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true, isError = text.isNotBlank() && amount == null,
                label = { Text(label) },
                supportingText = { Text(hint) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(onClick = { amount?.let(onConfirm) }, enabled = amount != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Asks for a line's quantity: a whole count when [whole], else any amount. [isAllowed] can refuse a valid number, and
 * then [refused] says why.
 */
@Composable
fun QuantityDialog(
    productName: String, current: Double, whole: Boolean, onDismiss: () -> Unit, onConfirm: (Double) -> Unit,
    isAllowed: (Double) -> Boolean = { true }, refused: String? = null,
) {
    val locale = currentLocale()
    var text by rememberSaveable { mutableStateOf(formatAmount(current, locale)) }
    val number = parseAmount(text)?.takeIf { !whole || it % 1.0 == 0.0 }
    val allowed = number != null && isAllowed(number)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(productName) },
        text = {
            OutlinedTextField(
                text, { text = it }, singleLine = true, isError = text.isNotBlank() && !allowed,
                label = { Text(stringResource(R.string.quantity)) },
                supportingText = if (number != null && !allowed && refused != null) ({ Text(refused) }) else null,
                keyboardOptions = KeyboardOptions(keyboardType = if (whole) KeyboardType.Number else KeyboardType.Decimal),
            )
        },
        confirmButton = {
            // An untouched field keeps all the decimals of the current value.
            TextButton(onClick = { number?.let { onConfirm(if (text == formatAmount(current, locale)) current else it) } }, enabled = allowed) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** "−  2  +" for one product's quantity; the number can be tapped to type it. */
@Composable
fun QuantityStepper(
    productName: String, quantity: String, canDecrease: Boolean, onDecrease: () -> Unit, onIncrease: () -> Unit, onType: () -> Unit,
    buttonSize: Dp = 44.dp,
) {
    val lessLabel = stringResource(R.string.decrease_quantity_of, productName)
    val moreLabel = stringResource(R.string.increase_quantity_of, productName)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onDecrease, enabled = canDecrease, modifier = Modifier.size(buttonSize).semantics { contentDescription = lessLabel }) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        QuantityValue(productName, quantity, onType)
        IconButton(onClick = onIncrease, modifier = Modifier.size(buttonSize).semantics { contentDescription = moreLabel }) {
            Text("+", style = MaterialTheme.typography.titleLarge)
        }
    }
}

/** A tappable quantity or amount that opens a dialog to type it. */
@Composable
fun QuantityValue(productName: String, quantity: String, onClick: () -> Unit) {
    val label = stringResource(R.string.edit_quantity_of, productName)
    Box(
        Modifier.heightIn(min = 44.dp).widthIn(min = 44.dp).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(quantity, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * The quantity controls of a saved purchase line: −/+ for a whole count, else (weighed, fractional or priced per unit)
 * the tappable amount. [canSet] says whether a quantity may be applied.
 */
@Composable
fun LineQuantity(
    productName: String, quantity: Double, pricedPerUnit: Boolean, unit: String?,
    canSet: (Double) -> Boolean, onStep: (Int) -> Unit, onType: () -> Unit,
) {
    val locale = currentLocale()
    if (!pricedPerUnit && quantity % 1.0 == 0.0) QuantityStepper(
        productName, formatAmount(quantity, locale), canDecrease = quantity > 1 && canSet(quantity - 1),
        onDecrease = { onStep(-1) }, onIncrease = { onStep(1) }, onType = onType,
    ) else {
        // A fraction of a counted product has no unit to show.
        val shownUnit = unit?.takeIf { pricedPerUnit || quantity % 1.0 != 0.0 }?.let { " $it" }.orEmpty()
        QuantityValue(productName, formatAmount(quantity, locale) + shownUnit, onType)
    }
}
