package app.example.pricetracker.receipt

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.PriceBook
import app.example.pricetracker.R
import app.example.pricetracker.data.repo.ParserRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.receipt.AliasMatcher
import app.example.pricetracker.domain.receipt.ParserMatcher
import app.example.pricetracker.domain.receipt.ReceiptParser
import app.example.pricetracker.ui.BackTopBar
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Why a file could not be read, so the screen can say it in the app language. */
enum class FailKind { PasswordProtected, Damaged, Other }

internal fun failKind(e: Exception): FailKind = when (e) {
    is SecurityException -> FailKind.PasswordProtected // PdfRenderer: a password-protected PDF
    is java.io.IOException, is IllegalArgumentException -> FailKind.Damaged
    else -> FailKind.Other
}

sealed interface ScanState {
    data object Reading : ScanState
    /** Nothing readable, or no item lines in what was read. */
    data object NoText : ScanState
    data class Failed(val kind: FailKind, val detail: String?) : ScanState
    /** The draft is ready in the session: go to the review screen. */
    data object Done : ScanState
    /** No store was recognised and parsers exist: every parser's reading is in the session, the user picks one. */
    data object Choose : ScanState
}

@HiltViewModel
class ScanReceiptViewModel @Inject constructor(
    private val session: ReceiptSession,
    private val recognizer: ReceiptRecognizer,
    private val book: PriceBook,
    private val parsers: ParserRepository,
    private val sample: ReceiptSample,
    private val drafts: ReceiptDraftFactory,
    private val time: TimeSource,
) : ViewModel() {
    val state = MutableStateFlow<ScanState>(ScanState.Reading)
    private var job: Job? = null

    /** What was recognised, empty when nothing was. */
    val lines: List<String> get() = session.lines

    /** Reads the receipt handed over through the session. Safe to call again while a read is running. */
    fun start() {
        val source = session.source
        if (source == null) { state.value = ScanState.NoText; return }
        if (job?.isActive == true || state.value == ScanState.Done) return
        state.value = ScanState.Reading
        job = viewModelScope.launch {
            try {
                val reading = recognizer.readWithInfo(source)
                val lines = reading.lines
                session.skippedPages = reading.skippedPages
                session.lines = lines
                sample.set(lines, ReceiptSample.Origin.Scan)
                val today = time.today()
                val templates = parsers.observeAll().first()
                val stores = book.snapshot.first().stores
                val generic = ReceiptParser.parse(lines, today)
                // The store is known from its printed name, or from a parser whose identifying text is on the receipt.
                val byText = templates.filter { ParserMatcher.textMatches(it, lines) }.map { it.id }.toSet()
                val store = AliasMatcher.matchStore(generic.storeName, stores)
                    ?: stores.filter { it.parserId in byText }.singleOrNull()
                if (store != null) {
                    val parser = store.parserId?.let { id -> templates.firstOrNull { it.id == id } }
                    val parsed = if (parser != null) ReceiptParser.parse(lines, today, parser.config) else generic
                    if (parsed.items.isNotEmpty()) { session.draft.value = drafts.build(parsed); state.value = ScanState.Done; return@launch }
                }
                if (templates.isEmpty()) {
                    if (generic.items.isEmpty()) { state.value = ScanState.NoText; return@launch }
                    session.draft.value = drafts.build(generic)
                    state.value = ScanState.Done
                    return@launch
                }
                val ranked = ParserMatcher.evaluateAll(lines, today, templates)
                if (ranked.none { it.receipt.items.isNotEmpty() }) { state.value = ScanState.NoText; return@launch }
                session.evaluations.value = ranked
                state.value = ScanState.Choose
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.value = ScanState.Failed(failKind(e), e.message)
            }
        }
    }

    /** A new file after a failed read. */
    fun again(uri: Uri, isPdf: Boolean) {
        job?.cancel()
        job = null
        session.begin(uri, isPdf)
        state.value = ScanState.Reading
        start()
    }

    fun cancel() {
        job?.cancel()
        session.clear()
    }
}

@Composable
fun ScanReceiptScreen(onClose: () -> Unit, onReview: () -> Unit, onChoose: () -> Unit, vm: ScanReceiptViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.start() }
    LaunchedEffect(state) {
        if (state == ScanState.Done) onReview()
        if (state == ScanState.Choose) onChoose()
    }
    val sources = rememberReceiptSourceActions { uri, isPdf -> vm.again(uri, isPdf) }
    val close = { vm.cancel(); onClose() }

    Scaffold(topBar = { BackTopBar(stringResource(if (state == ScanState.Reading) R.string.reading_receipt_title else R.string.scan_receipt), close) }) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).padding(24.dp), contentAlignment = Alignment.Center) {
            when (val s = state) {
                ScanState.Reading, ScanState.Done, ScanState.Choose -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.reading_receipt), style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(R.string.reading_receipt_hint), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = close) { Text(stringResource(R.string.cancel)) }
                }
                ScanState.NoText, is ScanState.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.errorContainer, CircleShape), contentAlignment = Alignment.Center) {
                        Text("!", Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                    Text(stringResource(R.string.no_receipt_text), style = MaterialTheme.typography.titleLarge)
                    Text(
                        if (s is ScanState.Failed) when (s.kind) {
                            FailKind.PasswordProtected -> stringResource(R.string.receipt_read_password)
                            FailKind.Damaged -> stringResource(R.string.receipt_read_damaged)
                            FailKind.Other -> stringResource(R.string.receipt_read_failed, s.detail ?: "")
                        } else stringResource(R.string.no_receipt_text_hint),
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(stringResource(R.string.receipt_photo_tips), style = MaterialTheme.typography.bodyMedium)
                    if (s == ScanState.NoText) ScannedTextButton(vm.lines)
                    Button(onClick = sources.takePhoto, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.take_another_photo)) }
                    OutlinedButton(onClick = sources.chooseImage, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.choose_different_image)) }
                    OutlinedButton(onClick = sources.importPdf, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_receipt_pdf)) }
                }
            }
        }
    }
}
