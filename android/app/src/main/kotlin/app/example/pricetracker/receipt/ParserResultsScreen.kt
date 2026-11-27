package app.example.pricetracker.receipt

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.PriceBook
import app.example.pricetracker.R
import app.example.pricetracker.domain.receipt.ParserEvaluation
import app.example.pricetracker.domain.receipt.ParserMode
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.rememberMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ParserResultsViewModel @Inject constructor(
    private val session: ReceiptSession,
    private val drafts: ReceiptDraftFactory,
    book: PriceBook,
) : ViewModel() {
    val evaluations = session.evaluations
    val lines: List<String> get() = session.lines
    val selected = MutableStateFlow(0)
    val assign = MutableStateFlow(true)
    val currency = book.snapshot.map { it.settings.currency }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "EUR")

    fun select(index: Int) { selected.value = index }
    fun setAssign(on: Boolean) { assign.value = on }

    /** Builds the review draft from the chosen parser's reading; the receipt is not read again. */
    fun choose(onDone: () -> Unit) {
        viewModelScope.launch {
            val e = evaluations.value.getOrNull(selected.value) ?: return@launch
            if (e.receipt.items.isEmpty()) return@launch
            session.draft.value = drafts.build(e.receipt)
            session.assignParserId = if (assign.value) e.parser?.id else null
            onDone()
        }
    }

    fun cancel() = session.clear()
}

@Composable
fun ParserResultsScreen(onClose: () -> Unit, onReview: () -> Unit, vm: ParserResultsViewModel = hiltViewModel()) {
    val evaluations by vm.evaluations.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val assign by vm.assign.collectAsStateWithLifecycle()
    val currency by vm.currency.collectAsStateWithLifecycle()
    val money = rememberMoney(currency)
    val close = { vm.cancel(); onClose() }
    // The session is gone when the app was restarted: nothing to choose from.
    LaunchedEffect(evaluations.isEmpty()) { if (evaluations.isEmpty()) onClose() }
    val chosen = evaluations.getOrNull(selected)
    val genericName = stringResource(R.string.parser_generic)

    Scaffold(topBar = { BackTopBar(stringResource(R.string.parser_results_title), close) }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            LazyColumn(Modifier.weight(1f), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Column {
                        Text(stringResource(R.string.parser_results_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ScannedTextButton(vm.lines)
                    }
                }
                itemsIndexed(evaluations) { index, e ->
                    EvaluationCard(e, genericName, index == 0 && e.receipt.items.isNotEmpty(), index == selected, money) { vm.select(index) }
                }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val parser = chosen?.parser
                if (parser != null) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = assign, onCheckedChange = vm::setAssign)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.parser_assign_title, parser.name), style = MaterialTheme.typography.bodyLarge)
                            Text(stringResource(R.string.parser_assign_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Button(
                    onClick = { vm.choose(onReview) }, enabled = chosen != null && chosen.receipt.items.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text(stringResource(R.string.parser_continue, chosen?.parser?.name ?: genericName)) }
                Text(stringResource(R.string.parser_scores_hint), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EvaluationCard(e: ParserEvaluation, genericName: String, best: Boolean, selected: Boolean, money: (Long) -> String, onClick: () -> Unit) {
    val empty = e.receipt.items.isEmpty()
    Surface(
        onClick = onClick, shape = RoundedCornerShape(16.dp),
        color = if (empty) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectionMark(selected)
                Text(e.parser?.name ?: genericName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Tag(
                    stringResource(when { e.parser == null -> R.string.parser_builtin; e.parser?.config?.mode == ParserMode.ADVANCED -> R.string.parser_advanced; else -> R.string.parser_friendly }),
                    MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer,
                )
                if (best) Tag(stringResource(R.string.parser_best), MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
            }
            if (empty) {
                Text(stringResource(R.string.parser_read_nothing), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val good = MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                val warn = MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
                val neutral = MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
                val n = e.receipt.items.size
                Tag(pluralStringResource(R.plurals.parser_lines, n, n), neutral.first, neutral.second)
                val short = e.shortCents
                when {
                    e.addsUp -> Tag(stringResource(R.string.parser_adds_up), good.first, good.second)
                    short == null -> Tag(stringResource(R.string.parser_no_total), warn.first, warn.second)
                    short > 0 -> Tag(stringResource(R.string.parser_short, money(short)), warn.first, warn.second)
                    else -> Tag(stringResource(R.string.parser_over, money(abs(short))), warn.first, warn.second)
                }
                val store = e.receipt.storeName != null
                val date = e.receipt.date != null
                when {
                    store && date -> Tag(stringResource(R.string.parser_store_date), good.first, good.second)
                    store -> Tag(stringResource(R.string.parser_store_found), neutral.first, neutral.second)
                    date -> Tag(stringResource(R.string.parser_date_found), neutral.first, neutral.second)
                    else -> Tag(stringResource(R.string.parser_no_store_date), neutral.first, neutral.second)
                }
                if (e.receipt.timedOut) Tag(stringResource(R.string.parser_timed_out), warn.first, warn.second)
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (item in e.receipt.items.take(PREVIEW_LINES)) {
                    Row {
                        Text(item.rawText, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, modifier = Modifier.weight(1f))
                        Text(money(item.netCents), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
                val more = e.receipt.items.size - PREVIEW_LINES
                if (more > 0) Text(pluralStringResource(R.plurals.parser_more_lines, more, more), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SelectionMark(selected: Boolean) {
    Box(
        Modifier.size(24.dp).clip(CircleShape).let {
            if (selected) it.background(MaterialTheme.colorScheme.primary) else it.border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)
        },
        contentAlignment = Alignment.Center,
    ) { if (selected) Icon(Icons.Default.Check, contentDescription = stringResource(R.string.selected), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp)) }
}

@Composable
internal fun Tag(text: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(8.dp), color = container, contentColor = content) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
    }
}

private const val PREVIEW_LINES = 3
