package app.example.pricetracker

import app.example.pricetracker.ui.afterTripLabel
import app.example.pricetracker.ui.AfterTripOptions
import app.example.pricetracker.data.repo.AfterTrip
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.backup.BackupException
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.backup.LoadedBackup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import java.io.File
import kotlinx.coroutines.NonCancellable
import app.example.pricetracker.data.repo.Settings
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.data.repo.ThemeMode
import app.example.pricetracker.data.repo.ShoppingRowStyle
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.CsvExporter
import app.example.pricetracker.ui.currentLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.DateFormat
import java.util.Currency
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface BackupMessage {
    data object Exported : BackupMessage
    data class Imported(val merged: Boolean) : BackupMessage
    data class CsvExported(val records: Int, val products: Int) : BackupMessage
    data class Failed(val reason: String) : BackupMessage
}

/** [receiptPhotosLost]: kept receipt photos of this phone that Replace would erase without bringing them back. */
class PendingImport(val backup: LoadedBackup, val receiptPhotosLost: Int)

private const val BACKUP_FILE_NAME = "price-tracker-backup.zip"

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepo: SettingsRepository,
    private val backup: BackupRepository,
    private val book: PriceBook,
    private val time: TimeSource,
    gate: SyncGate,
) : ViewModel() {
    /** True while syncing with a server: Replace-import would only be undone by the next pull, so it is not offered. */
    val syncing = gate.active.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val message = MutableStateFlow<BackupMessage?>(null)
    /** An opened file waiting for the user to choose replace or merge. */
    val pending = MutableStateFlow<PendingImport?>(null)
    /** True while a backup is being written, read or imported: images can make it take a while. */
    val busy = MutableStateFlow(false)
    /** The private copy of the picked file; the images are read from it while importing. */
    private var importCopy: File? = null

    fun setCurrency(code: String) { viewModelScope.launch { settingsRepo.setCurrency(code) } }

    /** Whether any price is stored: changing the currency then only relabels amounts, so the user is asked first. */
    suspend fun hasPrices(): Boolean = book.snapshot.first().records.isNotEmpty()
    fun setStaleDays(days: Int) { viewModelScope.launch { settingsRepo.setStaleDays(days) } }
    fun setTheme(mode: ThemeMode) { viewModelScope.launch { settingsRepo.setTheme(mode) } }
    fun setShoppingRowStyle(style: ShoppingRowStyle) { viewModelScope.launch { settingsRepo.setShoppingRowStyle(style) } }
    fun setDefaultAfterTrip(mode: AfterTrip) { viewModelScope.launch { settingsRepo.setDefaultAfterTrip(mode) } }
    fun setKeepReceiptPhotos(on: Boolean) { viewModelScope.launch { settingsRepo.setKeepReceiptPhotos(on) } }
    fun dismissMessage() { message.value = null }

    suspend fun receiptPhotoCount(): Int = backup.receiptPhotoIds().size

    fun export(uri: Uri, currency: String, includeReceiptPhotos: Boolean) = whileBusy {
        message.value = try {
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri, "wt")?.use { backup.exportZip(it, currency, includeReceiptPhotos) } ?: error("cannot open")
            }
            settingsRepo.markBackup(time.nowMillis())
            BackupMessage.Exported
        } catch (e: Exception) { BackupMessage.Failed(e.message ?: "") }
    }

    private fun whileBusy(block: suspend () -> Unit) {
        if (busy.value) return
        busy.value = true
        viewModelScope.launch { try { block() } finally { busy.value = false } }
    }

    /** Writes every visible price record as CSV (see CsvExporter for the format) to the chosen file. */
    fun exportCsv(uri: Uri) {
        viewModelScope.launch {
            message.value = try {
                val snap = book.snapshot.first()
                val csv = CsvExporter.toCsv(snap.records, snap.productById, snap.storeById)
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(csv.toByteArray(Charsets.UTF_8)) } ?: error("cannot open")
                }
                val written = snap.records.filter { snap.productById.containsKey(it.productId) && snap.storeById.containsKey(it.storeId) }
                BackupMessage.CsvExported(written.size, written.map { it.productId }.distinct().size)
            } catch (e: Exception) { BackupMessage.Failed(e.message ?: "") }
        }
    }

    /** Copies and validates the file; the user then picks replace or merge. */
    fun readImport(uri: Uri) = whileBusy {
        try {
            val loaded = backup.open(copyToCache(uri))
            val lost = (backup.receiptPhotoIds() - loaded.receiptPhotoIds).size
            pending.value = PendingImport(loaded, lost)
        } catch (e: BackupException) {
            deleteImportCopy()
            message.value = BackupMessage.Failed(context.getString(when (e.reason) {
                BackupException.Reason.NotBackup -> R.string.backup_err_invalid
                BackupException.Reason.TooNew -> R.string.backup_err_newer
                BackupException.Reason.UnsupportedVersion -> R.string.backup_err_version
                BackupException.Reason.TooLarge -> R.string.backup_err_too_large
            }))
        } catch (e: Exception) {
            deleteImportCopy()
            message.value = BackupMessage.Failed(e.message ?: "")
        }
    }

    private suspend fun copyToCache(uri: Uri): File = withContext(Dispatchers.IO) {
        // A copy left behind by a killed process goes too.
        context.cacheDir.listFiles { f -> f.name.startsWith(IMPORT_PREFIX) }?.forEach { it.delete() }
        val copy = File.createTempFile(IMPORT_PREFIX, null, context.cacheDir).also { importCopy = it }
        context.contentResolver.openInputStream(uri)?.use { input ->
            copy.outputStream().use { out ->
                val buf = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    // Refuse anything absurd rather than fill the phone.
                    require(total <= MAX_IMPORT_BYTES) { context.getString(R.string.backup_err_too_large) }
                    out.write(buf, 0, n)
                }
            }
        } ?: error("cannot open")
        copy
    }

    private fun deleteImportCopy() { importCopy?.delete(); importCopy = null }

    fun applyImport(merge: Boolean) {
        val loaded = pending.value?.backup ?: return
        pending.value = null
        whileBusy {
            message.value = try {
                // Not cancellable: half an import would leave rows without their photos.
                withContext(NonCancellable) {
                    if (merge) backup.importMerge(loaded) else backup.importReplace(loaded)
                    if (!merge) settingsRepo.setCurrency(loaded.data.currency)
                }
                BackupMessage.Imported(merge)
            } catch (e: Exception) {
                BackupMessage.Failed(e.message ?: "")
            } finally { deleteImportCopy() }
        }
    }

    fun cancelImport() { pending.value = null; deleteImportCopy() }

    override fun onCleared() = deleteImportCopy()

    private companion object {
        const val IMPORT_PREFIX = "backup-import"
        const val MAX_IMPORT_BYTES = 2L * 1024 * 1024 * 1024
    }
}

@Composable
fun SettingsScreen(onOpenParsers: () -> Unit, onNavigate: (String) -> Unit = {}, vm: SettingsViewModel = hiltViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val pending by vm.pending.collectAsStateWithLifecycle()
    val syncing by vm.syncing.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    // The number of kept receipt photos while the export question is open.
    var askReceipts by remember { mutableStateOf<Int?>(null) }
    // Saveable: the activity can be recreated while the system file picker is open.
    var includeReceipts by rememberSaveable { mutableStateOf(true) }
    val s = settings ?: return
    var dialog by remember { mutableStateOf<String?>(null) }
    var confirmCurrency by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> uri?.let { vm.export(it, s.currency, includeReceipts) } }
    val csvLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(vm::exportCsv) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::readImport) }
    val locale = currentLocale()
    // Read on every composition: the activity is recreated after a change, and the system picker can change it too.
    val appLanguage = AppCompatDelegate.getApplicationLocales().toLanguageTags().substringBefore('-')

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.tab_settings), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(bottom = 8.dp))
        SettingsHeader(stringResource(R.string.settings_general))
        SettingRow(stringResource(R.string.currency), stringResource(R.string.currency_hint), s.currency) { dialog = "currency" }
        SettingRow(stringResource(R.string.stale_after), stringResource(R.string.stale_hint), stringResource(R.string.days_value, s.staleDays)) { dialog = "stale" }
        SettingsHeader(stringResource(R.string.settings_appearance))
        SettingRow(stringResource(R.string.theme), null, stringResource(themeLabel(s.themeMode))) { dialog = "theme" }
        SettingRow(stringResource(R.string.language), null, stringResource(languageLabel(appLanguage))) { dialog = "language" }
        SettingsHeader(stringResource(R.string.settings_shopping))
        SettingRow(stringResource(R.string.shopping_rows), stringResource(R.string.shopping_rows_hint), stringResource(rowStyleLabel(s.shoppingRowStyle))) { dialog = "rows" }
        SettingRow(stringResource(R.string.default_after_trip), stringResource(R.string.default_after_trip_hint), stringResource(afterTripLabel(s.defaultAfterTrip))) { dialog = "afterTrip" }
        SettingsHeader(stringResource(R.string.receipts))
        SettingRow(stringResource(R.string.parsers_title), stringResource(R.string.parsers_settings_hint), null, onClick = onOpenParsers)
        SettingSwitchRow(stringResource(R.string.keep_receipt_photos), stringResource(R.string.keep_receipt_photos_hint), s.keepReceiptPhotos, vm::setKeepReceiptPhotos)
        SettingsHeader(stringResource(R.string.backup))
        SettingRow(
            stringResource(R.string.export_backup),
            s.lastBackupMillis?.let { stringResource(R.string.last_backup, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(it))) } ?: stringResource(R.string.never_backed_up),
            null,
        ) {
            scope.launch {
                val count = vm.receiptPhotoCount()
                includeReceipts = true
                if (count > 0) askReceipts = count else exportLauncher.launch(BACKUP_FILE_NAME)
            }
        }
        SettingRow(stringResource(R.string.import_backup), stringResource(R.string.import_hint), null) { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/json", "text/plain", "application/octet-stream")) }
        SettingRow(stringResource(R.string.export_csv), stringResource(R.string.export_csv_hint), null) { csvLauncher.launch("price-tracker-prices.csv") }
        SyncSettingsSection(onNavigate)
        SettingsHeader(stringResource(R.string.settings_about))
        SettingRow(stringResource(R.string.settings_about), null, stringResource(R.string.version_value, BuildConfig.VERSION_NAME)) { dialog = "about" }
    }

    when (dialog) {
        "currency" -> CurrencyDialog(s.currency, onDismiss = { dialog = null }) { code ->
            dialog = null
            when {
                code == s.currency -> Unit
                // Prices already stored are not converted, only shown with the new code: ask before doing that.
                else -> scope.launch { if (vm.hasPrices()) confirmCurrency = code else vm.setCurrency(code) }
            }
        }
        "stale" -> TextValueDialog(stringResource(R.string.stale_after), s.staleDays.toString(), KeyboardType.Number, onDismiss = { dialog = null }) { v ->
            val d = v.trim().toIntOrNull()
            if (d != null && d in 1..3650) { vm.setStaleDays(d); dialog = null; true } else false
        }
        "about" -> AboutDialog(onDismiss = { dialog = null })
        "language" -> OptionsDialog(stringResource(R.string.language), APP_LANGUAGES, appLanguage.takeIf { it in APP_LANGUAGES } ?: "", ::languageLabel, onDismiss = { dialog = null }) { tag ->
            dialog = null
            // Empty tag list = follow the system. The activity is recreated and the new strings load.
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }
        "afterTrip" -> AlertDialog(
            onDismissRequest = { dialog = null }, title = { Text(stringResource(R.string.default_after_trip)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AfterTripOptions(s.defaultAfterTrip) { vm.setDefaultAfterTrip(it); dialog = null }
                }
            },
            confirmButton = {},
        )
        "theme" -> OptionsDialog(stringResource(R.string.theme), ThemeMode.entries, s.themeMode, ::themeLabel, onDismiss = { dialog = null }) {
            vm.setTheme(it); dialog = null
        }
        "rows" -> OptionsDialog(stringResource(R.string.shopping_rows), ShoppingRowStyle.entries, s.shoppingRowStyle, ::rowStyleLabel, onDismiss = { dialog = null }) {
            vm.setShoppingRowStyle(it); dialog = null
        }
    }
    confirmCurrency?.let { code ->
        AlertDialog(
            onDismissRequest = { confirmCurrency = null }, title = { Text(stringResource(R.string.currency_change_title)) },
            text = { Text(stringResource(R.string.currency_change_body, s.currency, code)) },
            confirmButton = { TextButton(onClick = { vm.setCurrency(code); confirmCurrency = null }) { Text(stringResource(R.string.currency_change_confirm, code)) } },
            dismissButton = { TextButton(onClick = { confirmCurrency = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    askReceipts?.let { count ->
        AlertDialog(
            onDismissRequest = { askReceipts = null }, title = { Text(stringResource(R.string.export_backup)) },
            text = {
                Column {
                    Row(Modifier.fillMaxWidth().toggleable(includeReceipts, role = Role.Checkbox) { includeReceipts = it }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeReceipts, onCheckedChange = null)
                        Text(stringResource(R.string.export_include_receipts, count), Modifier.padding(start = 12.dp))
                    }
                    Text(stringResource(R.string.export_include_receipts_hint), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { askReceipts = null; exportLauncher.launch(BACKUP_FILE_NAME) }) { Text(stringResource(R.string.export_action)) } },
            dismissButton = { TextButton(onClick = { askReceipts = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (busy) AlertDialog(
        onDismissRequest = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(stringResource(R.string.backup_working), Modifier.padding(start = 16.dp))
            }
        },
        confirmButton = {},
    )
    pending?.let { waiting ->
        val file = waiting.backup.data
        AlertDialog(
            onDismissRequest = vm::cancelImport, title = { Text(stringResource(R.string.import_how)) },
            text = {
                Column {
                    Text(stringResource(R.string.import_summary, file.products.size, file.stores.size, file.prices.size))
                    Text(stringResource(R.string.import_summary_photos, waiting.backup.productPhotos, waiting.backup.receiptPhotoIds.size))
                    if (!syncing && waiting.receiptPhotosLost > 0) Text(
                        stringResource(R.string.import_replace_loses_receipts, waiting.receiptPhotosLost),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp),
                    )
                    if (file.currency != s.currency) Text(
                        stringResource(R.string.import_currency_mismatch, file.currency, s.currency),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp),
                    )
                    if (syncing) Text(stringResource(R.string.sync_replace_unavailable), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton(onClick = { vm.applyImport(merge = true) }) { Text(stringResource(R.string.merge)) } },
            dismissButton = {
                Column {
                    if (!syncing) TextButton(onClick = { vm.applyImport(merge = false) }) { Text(stringResource(R.string.replace_all)) }
                    TextButton(onClick = vm::cancelImport) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    message?.let { m ->
        AlertDialog(
            onDismissRequest = vm::dismissMessage,
            text = {
                Text(when (m) {
                    BackupMessage.Exported -> stringResource(R.string.backup_saved)
                    is BackupMessage.Imported -> stringResource(if (m.merged) R.string.import_merged else R.string.import_replaced)
                    is BackupMessage.CsvExported -> stringResource(R.string.csv_saved, m.records, m.products)
                    is BackupMessage.Failed -> stringResource(R.string.backup_failed, m.reason)
                })
            },
            confirmButton = { TextButton(onClick = vm::dismissMessage) { Text(stringResource(R.string.ok)) } },
        )
    }
}

/** App language tags: "" follows the system. Keep in sync with res/xml/locales_config.xml. */
private val APP_LANGUAGES = listOf("", "en", "es")

private fun languageLabel(tag: String) = when (tag) {
    "en" -> R.string.language_english
    "es" -> R.string.language_spanish
    else -> R.string.language_system
}

private fun rowStyleLabel(r: ShoppingRowStyle) = when (r) {
    ShoppingRowStyle.TWO_LINE -> R.string.shopping_rows_two_line
    ShoppingRowStyle.ONE_LINE -> R.string.shopping_rows_one_line
}

private fun themeLabel(m: ThemeMode) = when (m) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.LIGHT -> R.string.theme_light
    ThemeMode.DARK -> R.string.theme_dark
}

/** A section heading of the Settings screen. */
@Composable
internal fun SettingsHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp).semantics { heading() })
}

@Composable
internal fun SettingRow(title: String, subtitle: String?, value: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).alpha(if (enabled) 1f else DISABLED_ALPHA),
    ) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = subtitle?.let { { Text(it) } },
            trailingContent = value?.let { { Text(it) } },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        )
    }
}

/** An on/off setting: the whole row toggles it, read as one switch by screen readers. */
@Composable
internal fun SettingSwitchRow(title: String, subtitle: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
    ) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = subtitle?.let { { Text(it) } },
            trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
            colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        )
    }
}

private const val DISABLED_ALPHA = 0.38f

/** Pick one of [options]; the current one is marked. */
@Composable
private fun <T> OptionsDialog(title: String, options: List<T>, current: T, label: (T) -> Int, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup()) {
                options.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = o == current, role = Role.RadioButton) { onPick(o) }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = o == current, onClick = null)
                        Text(stringResource(label(o)), Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A currency chosen from a searchable list of ISO codes with their names, so nobody types a code. */
@Composable
private fun CurrencyDialog(current: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val locale = currentLocale()
    // Only currencies a country uses today (no ADP or AFA of 1927), the current one first.
    val all = remember(locale, current) {
        java.util.Locale.getISOCountries()
            .mapNotNull { runCatching { Currency.getInstance(java.util.Locale.Builder().setRegion(it).build()) }.getOrNull() }
            .distinct().map { it.currencyCode to it.getDisplayName(locale) }
            .sortedWith(compareByDescending<Pair<String, String>> { it.first == current }.thenBy { it.first })
    }
    val shown = remember(query, all) {
        val q = query.trim()
        if (q.isEmpty()) all else all.filter { it.first.contains(q, ignoreCase = true) || it.second.contains(q, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.currency)) },
        text = {
            Column {
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(stringResource(R.string.search_currency)) }, modifier = Modifier.fillMaxWidth())
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(shown, key = { it.first }) { (code, name) ->
                        Row(Modifier.fillMaxWidth().clickable { onPick(code) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(code, style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(56.dp))
                            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (code == current) Text("✓", Modifier.clearAndSetSemantics { }, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun TextValueDialog(title: String, initial: String, keyboard: KeyboardType, onDismiss: () -> Unit, onSave: (String) -> Boolean) {
    // The current value is selected on open, so typing replaces it instead of adding to it.
    var field by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    var error by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            OutlinedTextField(field, { field = it; error = false }, singleLine = true, isError = error, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                modifier = Modifier.focusRequester(focus), supportingText = { if (error) Text(stringResource(R.string.error_invalid_value)) })
        },
        confirmButton = { TextButton(onClick = { error = !onSave(field.text) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun AboutDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val url = BuildConfig.APP_URL.trim().takeIf { it.startsWith("https://") || it.startsWith("http://") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.version_full, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.about_description))
                if (url != null) {
                    Text(
                        url, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.clickable {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }.padding(vertical = 8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}
