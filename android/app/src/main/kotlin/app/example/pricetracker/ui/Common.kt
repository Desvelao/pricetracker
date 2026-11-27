package app.example.pricetracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.example.pricetracker.R
import app.example.pricetracker.domain.Money
import app.example.pricetracker.domain.PriceResolver
import java.time.LocalDate
import java.util.Locale

/** The locale comes from the Compose configuration (not Locale.getDefault()), so it follows the device. */
@Composable
fun currentLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT

/** Formats cents in the installation's currency, following the device locale (decimal comma included). */
@Composable
fun rememberMoney(currency: String): (Long) -> String {
    val locale = currentLocale()
    return remember(currency, locale) { { cents: Long -> Money.format(cents, currency, locale) } }
}

@Composable
fun ageText(recordedOn: LocalDate, today: LocalDate): String {
    val days = PriceResolver.ageDays(recordedOn, today).toInt()
    return when (days) {
        0 -> stringResource(R.string.age_today)
        else -> pluralStringResource(R.plurals.age_days, days, days)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackTopBar(
    title: String, onBack: () -> Unit, titleMaxLines: Int = Int.MAX_VALUE, actions: @Composable () -> Unit = {},
) {
    TopAppBar(
        title = { Text(title, style = MaterialTheme.typography.titleLarge, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
        },
        actions = { Row(Modifier.padding(end = 4.dp), horizontalArrangement = Arrangement.spacedBy(0.dp)) { actions() } },
    )
}
