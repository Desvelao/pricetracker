package app.example.pricetracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.example.pricetracker.R
import app.example.pricetracker.domain.PriceChange
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.PriceStats
import app.example.pricetracker.domain.Trend
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs

/** A store of the product, in a stable order so its line keeps its colour whatever the filter. */
data class HistoryStore(val id: String, val name: String)

private val seriesColors = listOf(
    Color(0xFF0F766E), Color(0xFF1D4ED8), Color(0xFFB45309), Color(0xFF7E22CE), Color(0xFFBE123C), Color(0xFF4D7C0F),
)

/** Green for a price that went down, red for up, neutral for no change. Always shown with an arrow too. */
@Composable
fun trendColor(trend: Trend): Color {
    val c = LocalPriceColors.current
    return when (trend) {
        Trend.DOWN -> c.priceDown
        Trend.UP -> c.priceUp
        Trend.FLAT -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

private fun arrow(trend: Trend) = when (trend) {
    Trend.DOWN -> "▼"
    Trend.UP -> "▲"
    Trend.FLAT -> "■"
}

private fun signedMoney(change: PriceChange, money: (Long) -> String): String {
    val sign = when (change.trend) { Trend.UP -> "+"; Trend.DOWN -> "−"; Trend.FLAT -> "" }
    return sign + money(abs(change.deltaCents))
}

private fun signedPercent(change: PriceChange, locale: Locale): String {
    val sign = when (change.trend) { Trend.UP -> "+"; Trend.DOWN -> "−"; Trend.FLAT -> "" }
    return sign + String.format(locale, "%.1f%%", abs(change.percent))
}

/**
 * One line per store over time, on a Compose Canvas (no charting dependency). Offers are hollow dots, the
 * lowest price is a dashed line and the newest point takes the trend colour.
 */
@Composable
fun PriceHistoryChart(
    records: List<PriceRecord>,
    stores: List<HistoryStore>,
    storeFilter: String?,
    money: (Long) -> String,
    locale: Locale,
    modifier: Modifier = Modifier,
    height: Dp = 160.dp,
) {
    val shown = PriceStats.series(records, storeFilter)
    if (shown.isEmpty()) return
    val stats = PriceStats.compute(records, storeFilter) ?: return
    val grid = MaterialTheme.colorScheme.surfaceVariant
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val latestColor = trendColor(stats.lastChange?.trend ?: Trend.FLAT)
    val lowColor = LocalPriceColors.current.priceDown
    val dateFmt = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale) }
    val byStore = shown.groupBy { it.storeId }
    val minDay = shown.first().recordedOn.toEpochDay()
    val maxDay = maxOf(shown.last().recordedOn.toEpochDay(), minDay + 1)
    val minC = stats.minCents
    val maxC = maxOf(stats.maxCents, minC + 1)
    val summary = stringResource(R.string.history_chart_summary, shown.size, money(stats.minCents), money(stats.maxCents), money(stats.latest.cents))
    Card(colors = CardDefaults.cardColors(containerColor = surface), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(money(stats.maxCents), style = MaterialTheme.typography.labelSmall, color = label)
                Text(stringResource(R.string.history_offer_hint), style = MaterialTheme.typography.labelSmall, color = label)
            }
            Canvas(Modifier.fillMaxWidth().height(height).semantics { contentDescription = summary }) {
                val pad = 8.dp.toPx()
                val w = size.width - 2 * pad
                val h = size.height - 2 * pad
                fun x(r: PriceRecord) = pad + w * (r.recordedOn.toEpochDay() - minDay) / (maxDay - minDay).toFloat()
                fun y(cents: Long) = pad + h * (1f - (cents - minC) / (maxC - minC).toFloat())
                for (i in 0..2) drawLine(grid, Offset(0f, pad + h * i / 2), Offset(size.width, pad + h * i / 2), strokeWidth = 1.dp.toPx())
                // Dashed line at the lowest price ever shown.
                drawLine(
                    lowColor.copy(alpha = 0.7f), Offset(0f, y(minC)), Offset(size.width, y(minC)),
                    strokeWidth = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                )
                byStore.forEach { (id, list) ->
                    val color = seriesColors[stores.indexOfFirst { it.id == id }.coerceAtLeast(0) % seriesColors.size]
                    val path = Path().apply {
                        list.forEachIndexed { i, r -> if (i == 0) moveTo(x(r), y(r.cents)) else lineTo(x(r), y(r.cents)) }
                    }
                    drawPath(path, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                    list.forEach { r ->
                        val p = Offset(x(r), y(r.cents))
                        if (r.isOffer) {
                            drawCircle(surface, 4.dp.toPx(), p)
                            drawCircle(color, 4.dp.toPx(), p, style = Stroke(width = 2.dp.toPx()))
                        } else drawCircle(color, 3.5.dp.toPx(), p)
                    }
                }
                // The newest point is ringed in the trend colour.
                val last = stats.latest
                drawCircle(latestColor, 7.dp.toPx(), Offset(x(last), y(last.cents)), style = Stroke(width = 2.5.dp.toPx()))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(dateFmt.format(shown.first().recordedOn), style = MaterialTheme.typography.labelSmall, color = label)
                Text(money(minC), style = MaterialTheme.typography.labelSmall, color = lowColor)
                Text(dateFmt.format(shown.last().recordedOn), style = MaterialTheme.typography.labelSmall, color = label)
            }
            if (storeFilter == null && stores.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
                    stores.forEachIndexed { idx, st ->
                        if (st.id in byStore) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.size(10.dp).background(seriesColors[idx % seriesColors.size], CircleShape))
                                Text(st.name, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** "All stores" plus one chip per store; [selected] null means all. */
@Composable
fun StoreFilterChips(stores: List<HistoryStore>, selected: String?, onSelect: (String?) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected == null, { onSelect(null) }, { Text(stringResource(R.string.all_stores)) })
        stores.forEach { st -> FilterChip(selected == st.id, { onSelect(st.id) }, { Text(st.name) }) }
    }
}

/** The change line, coloured by direction, e.g. "▼ −0,20 € (−5,1%) since 12/10/26". */
@Composable
fun ChangeText(change: PriceChange, money: (Long) -> String, locale: Locale, dateFmt: DateTimeFormatter, modifier: Modifier = Modifier) {
    val color = trendColor(change.trend)
    val text = if (change.trend == Trend.FLAT) {
        stringResource(R.string.stat_no_change, dateFmt.format(change.since))
    } else {
        stringResource(R.string.stat_change_since, signedMoney(change, money), signedPercent(change, locale), dateFmt.format(change.since))
    }
    Text("${arrow(change.trend)} $text", style = MaterialTheme.typography.bodyMedium, color = color, modifier = modifier)
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, color = color)
    }
}

/**
 * Lowest / highest / average / latest, and how the latest price moved. [compact] shows the last change and
 * the lowest and highest only (the product screen); the full card also compares against lowest and average.
 */
@Composable
fun PriceStatsCard(
    records: List<PriceRecord>,
    storeFilter: String?,
    money: (Long) -> String,
    locale: Locale,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val stats = PriceStats.compute(records, storeFilter) ?: return
    val dateFmt = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val colors = LocalPriceColors.current
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatTile(stringResource(R.string.stat_lowest), money(stats.minCents), Modifier.weight(1f), colors.priceDown)
                StatTile(stringResource(R.string.stat_highest), money(stats.maxCents), Modifier.weight(1f), colors.priceUp)
                if (!compact) StatTile(stringResource(R.string.stat_average), money(stats.averageCents), Modifier.weight(1f))
                StatTile(stringResource(R.string.stat_latest), money(stats.latest.cents), Modifier.weight(1f), trendColor(stats.lastChange?.trend ?: Trend.FLAT))
            }
            stats.lastChange?.let {
                Column {
                    Text(stringResource(R.string.stat_last_change), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ChangeText(it, money, locale, dateFmt)
                }
            }
            if (!compact) {
                Column {
                    Text(stringResource(R.string.stat_vs_lowest), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (stats.vsLowest.trend == Trend.FLAT) {
                        Text("${arrow(Trend.DOWN)} ${stringResource(R.string.stat_at_lowest)}", style = MaterialTheme.typography.bodyMedium, color = colors.priceDown)
                    } else ChangeText(stats.vsLowest, money, locale, dateFmt)
                }
                Column {
                    Text(stringResource(R.string.stat_vs_average), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ChangeText(stats.vsAverage, money, locale, dateFmt)
                }
            }
        }
    }
}
