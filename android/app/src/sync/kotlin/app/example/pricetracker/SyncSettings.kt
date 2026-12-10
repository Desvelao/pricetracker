package app.example.pricetracker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.sync.ServerEntry
import app.example.pricetracker.sync.SyncController
import app.example.pricetracker.sync.SyncGroup
import app.example.pricetracker.sync.SyncInputException
import app.example.pricetracker.sync.SyncScope
import app.example.pricetracker.ui.currentLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.synckit.android.ConnectionMode
import dev.synckit.android.ServerRef
import dev.synckit.android.SyncHttpException
import dev.synckit.android.SyncStatus
import dev.synckit.protocol.model.StorageUsage
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the sync section shows and asks for. One dialog at a time. */
sealed interface SyncDialog {
    /** Sign in or create an account on a server, or add one for its public feeds only. */
    data class SignIn(val error: String? = null) : SyncDialog
    data class ConfirmSignOut(val server: ServerEntry, val error: String? = null) : SyncDialog
    /** Make [server] home (or, with null, stop syncing this account's own data anywhere). */
    data class ConfirmHome(val server: ServerEntry?, val current: ServerEntry?, val error: String? = null) : SyncDialog
}

@HiltViewModel
class SyncSettingsViewModel @Inject constructor(
    private val controller: SyncController,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    val servers: StateFlow<List<ServerEntry>> = controller.servers
    val dialog = MutableStateFlow<SyncDialog?>(null)
    val busy = MutableStateFlow(false)
    val photosOnWifi = MutableStateFlow(controller.photosOnWifiOnly)
    val scope: StateFlow<SyncScope> = controller.syncScope
    /** Server storage per account connection; missing until loaded (or when the server cannot be reached). */
    val usage = MutableStateFlow<Map<String, StorageUsage>>(emptyMap())

    fun statusOf(serverId: String): StateFlow<SyncStatus> = controller.statusOf(serverId)

    /**
     * The error shown on the setup row while no server is listed: the default connection's, else any other's (a
     * connection signed out by an error is no longer listed). SyncStatus has no error time, so this is not "the latest".
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val setupError: StateFlow<String?> = controller.servers
        .flatMapLatest { list ->
            val ids = (listOf(ServerRef.DEFAULT_ID) + list.map { it.id }).distinct()
            combine(ids.map { controller.statusOf(it) }) { statuses -> statuses.firstNotNullOfOrNull { it.lastError } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun show(d: SyncDialog?) { dialog.value = d }

    private fun launchBusy(block: suspend () -> Unit) {
        viewModelScope.launch {
            busy.value = true
            try { block() } finally { busy.value = false }
        }
    }

    // Resolved when the error happens, with the app language of that moment. Server texts are shown as the server sent them.
    private fun message(e: Throwable) = when (e) {
        is SyncInputException -> context.getString(e.resId)
        is SyncHttpException -> e.error?.message ?: context.getString(R.string.sync_err_server)
        is IllegalArgumentException -> e.message ?: context.getString(R.string.sync_err_invalid)
        is java.io.IOException -> context.getString(R.string.sync_err_unreachable)
        else -> context.getString(R.string.sync_err_other)
    }

    fun signIn(server: String, user: String, password: String, register: Boolean, invite: String) = launchBusy {
        try {
            controller.signIn(server, user, password, register, invite)
            dialog.value = null
        } catch (e: Exception) { dialog.value = SyncDialog.SignIn(message(e)) }
    }

    fun addPublic(server: String) = launchBusy {
        try {
            controller.addPublicServer(server)
            dialog.value = null
        } catch (e: Exception) { dialog.value = SyncDialog.SignIn(message(e)) }
    }

    fun signOut(d: SyncDialog.ConfirmSignOut) = launchBusy {
        try {
            controller.signOut(d.server.id)
            dialog.value = null
        } catch (e: Exception) { dialog.value = d.copy(error = message(e)) }
    }

    fun setHome(d: SyncDialog.ConfirmHome) = launchBusy {
        try {
            controller.setHome(d.server?.id)
            dialog.value = null
        } catch (e: Exception) { dialog.value = d.copy(error = message(e)) }
    }

    fun syncNow() = launchBusy { controller.syncNow() }

    fun loadUsage(serverId: String) {
        viewModelScope.launch { runCatching { controller.usage(serverId) }.onSuccess { u -> usage.value = usage.value + (serverId to u) } }
    }

    fun setPhotosOnWifi(value: Boolean) { controller.setPhotosOnWifiOnly(value); photosOnWifi.value = value }

    fun setSyncGroup(group: SyncGroup, on: Boolean) { viewModelScope.launch { runCatching { controller.setSyncGroup(group, on) } } }
}

@Composable
fun SyncSettingsSection(onNavigate: (String) -> Unit, vm: SyncSettingsViewModel = hiltViewModel()) {
    val servers by vm.servers.collectAsStateWithLifecycle()
    val dialog by vm.dialog.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val photosOnWifi by vm.photosOnWifi.collectAsStateWithLifecycle()
    val scope by vm.scope.collectAsStateWithLifecycle()
    val usage by vm.usage.collectAsStateWithLifecycle()
    val setupError by vm.setupError.collectAsStateWithLifecycle()
    // Shown: signed-in accounts, and public connections (which have a server but no account).
    val shown = servers.filter { it.signedIn || (it.mode == ConnectionMode.PUBLIC && it.url != null) }
    val home = shown.firstOrNull { it.home }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsHeader(stringResource(R.string.sync_title))
        if (shown.isEmpty()) {
            SettingRow(stringResource(R.string.sync_setup), setupError ?: stringResource(R.string.sync_setup_hint), null) { vm.show(SyncDialog.SignIn()) }
        } else {
            for (s in shown) {
                ServerCard(s, busy, usage[s.id], onLoadUsage = { vm.loadUsage(s.id) }, vm.statusOf(s.id),
                    onHome = { on -> vm.show(SyncDialog.ConfirmHome(if (on) s else null, home)) },
                    onSignOut = { vm.show(SyncDialog.ConfirmSignOut(s)) })
            }
            SettingRow(stringResource(R.string.sync_now), null, null, enabled = !busy) { vm.syncNow() }
            SettingRow(stringResource(R.string.sync_add_server), stringResource(R.string.sync_add_server_hint), null) { vm.show(SyncDialog.SignIn()) }
            if (home == null && shown.any { it.mode == ConnectionMode.ACCOUNT }) {
                Text(stringResource(R.string.sync_no_home), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingSwitchRow(stringResource(R.string.sync_photos_wifi), stringResource(R.string.sync_photos_wifi_hint), photosOnWifi, vm::setPhotosOnWifi)
            SyncScopeSection(scope, vm::setSyncGroup)
            SettingsHeader(stringResource(R.string.sync_sharing))
            if (shown.any { it.mode == ConnectionMode.ACCOUNT }) {
                SettingRow(stringResource(R.string.spaces_title), stringResource(R.string.spaces_row_hint), null) { onNavigate(ROUTE_SPACES) }
            }
            SettingRow(stringResource(R.string.feeds_title), stringResource(R.string.feeds_row_hint), null) { onNavigate(ROUTE_FEEDS) }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is SyncDialog.SignIn -> SignInDialog(
            d.error, busy, onDismiss = { vm.show(null) }, server0 = if (shown.isEmpty()) servers.firstOrNull()?.url.orEmpty() else "",
            onSubmit = { server, user, pw, register, invite -> vm.signIn(server, user, pw, register, invite) },
            onPublic = { server -> vm.addPublic(server) },
        )
        is SyncDialog.ConfirmSignOut -> {
            val public = d.server.mode == ConnectionMode.PUBLIC
            AlertDialog(
                onDismissRequest = { vm.show(null) },
                title = { Text(stringResource(if (public) R.string.sync_remove_title else R.string.sync_sign_out_title, d.server.host)) },
                text = { DialogText(stringResource(if (public) R.string.sync_remove_text else R.string.sync_sign_out_text), d.error) },
                confirmButton = {
                    TextButton(enabled = !busy, onClick = { vm.signOut(d) }) { Text(stringResource(if (public) R.string.sync_remove else R.string.sync_sign_out)) }
                },
                dismissButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is SyncDialog.ConfirmHome -> AlertDialog(
            onDismissRequest = { vm.show(null) },
            title = { Text(if (d.server != null) stringResource(R.string.sync_home_title, d.server.host) else stringResource(R.string.sync_home_off_title)) },
            text = {
                DialogText(
                    when {
                        d.server == null -> stringResource(R.string.sync_home_off_text, d.current?.host.orEmpty())
                        d.current != null -> stringResource(R.string.sync_home_move_text, d.server.host, d.current.host)
                        else -> stringResource(R.string.sync_home_text, d.server.host)
                    },
                    d.error,
                )
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { vm.setHome(d) }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A confirmation's text, with the error of a failed attempt under it. */
@Composable
private fun DialogText(text: String, error: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text)
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

/** One connected server: who, its last sync, its storage, "sync my data here", and sign out (or remove). */
@Composable
private fun ServerCard(
    s: ServerEntry, busy: Boolean, usage: StorageUsage?, onLoadUsage: () -> Unit, statusFlow: StateFlow<SyncStatus>,
    onHome: (Boolean) -> Unit, onSignOut: () -> Unit,
) {
    val status by statusFlow.collectAsStateWithLifecycle()
    val locale = currentLocale()
    val context = LocalContext.current
    val account = s.mode == ConnectionMode.ACCOUNT
    LaunchedEffect(s.id, status.lastSyncAt) { if (account) onLoadUsage() }
    Card(Modifier.padding(vertical = 2.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s.host, style = MaterialTheme.typography.titleSmall)
            val who = if (account) s.username.orEmpty() else stringResource(R.string.sync_public_only)
            Text(who, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val state = when {
                // Only this server's own sync: [busy] is any action of the screen, so it only disables the buttons.
                status.running -> stringResource(R.string.sync_syncing)
                status.updateRequired -> stringResource(R.string.sync_update_required)
                status.lastError != null -> stringResource(R.string.sync_failed, status.lastError!!)
                status.lastSyncAt != null -> stringResource(R.string.sync_last, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(status.lastSyncAt!!)))
                else -> stringResource(R.string.sync_never)
            }
            val report = status.lastReport?.takeIf { !status.running && status.lastError == null }
            val detail = report?.let { stringResource(R.string.sync_result, it.pushed, it.pulled) }
            val rejected = report?.rejected?.takeIf { it > 0 }?.let { stringResource(R.string.sync_rejected, it) }
            // Changes over the storage quota stay queued (synckit keeps them).
            val quotaFull = status.lastReport?.quotaBlocked?.takeIf { status.quotaExceeded && it > 0 }
                ?.let { pluralStringResource(R.plurals.sync_quota_full, it, it) }
            Text(listOfNotNull(state, detail, rejected, quotaFull).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
            if (account && usage != null) {
                fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(context, bytes)
                val used = stringResource(R.string.sync_storage_used, size(usage.usedBytes), size(usage.quotaBytes))
                val split = stringResource(R.string.sync_storage_detail, size(usage.recordBytes), size(usage.fileBytes))
                Text(stringResource(R.string.sync_storage) + ": $used\n$split", style = MaterialTheme.typography.bodySmall)
            }
            if (account) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.sync_home_switch))
                        Text(
                            stringResource(if (s.home) R.string.sync_home_on_hint else R.string.sync_home_off_hint),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = s.home, enabled = !busy, onCheckedChange = onHome)
                }
            }
            TextButton(enabled = !busy, onClick = onSignOut) {
                Text(stringResource(if (account) R.string.sync_sign_out else R.string.sync_remove))
            }
        }
    }
}

@Composable
private fun SignInDialog(
    error: String?, busy: Boolean, onDismiss: () -> Unit, server0: String,
    onSubmit: (server: String, user: String, password: String, register: Boolean, invite: String) -> Unit,
    onPublic: (server: String) -> Unit,
) {
    var server by remember { mutableStateOf(server0) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.sync_setup)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(server, { server = it }, singleLine = true, label = { Text(stringResource(R.string.sync_server_address)) },
                    placeholder = { Text(stringResource(R.string.sync_server_hint)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(user, { user = it }, singleLine = true, label = { Text(stringResource(R.string.sync_username)) })
                OutlinedTextField(password, { password = it }, singleLine = true, label = { Text(stringResource(R.string.sync_password)) },
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(invite, { invite = it }, singleLine = true, label = { Text(stringResource(R.string.sync_invite_optional)) })
                TextButton(enabled = !busy, onClick = { onPublic(server) }) { Text(stringResource(R.string.sync_public_button)) }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { onSubmit(server, user, password, false, invite) }) { Text(stringResource(R.string.sync_sign_in)) } },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = { onSubmit(server, user, password, true, invite) }) { Text(stringResource(R.string.sync_register)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/** "What this phone syncs": one switch per [SyncGroup]; a photo switch needs its parent group on. */
@Composable
private fun SyncScopeSection(scope: SyncScope, onChange: (SyncGroup, Boolean) -> Unit) {
    SettingsHeader(stringResource(R.string.sync_scope_title))
    Text(stringResource(R.string.sync_scope_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    @Composable
    fun row(group: SyncGroup, title: Int, hint: Int, enabled: Boolean = true) =
        SettingSwitchRow(stringResource(title), stringResource(hint), group in scope && enabled, { onChange(group, it) }, enabled = enabled)
    row(SyncGroup.PRODUCTS, R.string.sync_scope_products, R.string.sync_scope_products_hint)
    row(SyncGroup.STORES, R.string.sync_scope_stores, R.string.sync_scope_stores_hint)
    row(SyncGroup.LISTS, R.string.sync_scope_lists, R.string.sync_scope_lists_hint)
    row(SyncGroup.PURCHASES, R.string.sync_scope_purchases, R.string.sync_scope_purchases_hint)
    row(SyncGroup.PRODUCT_PHOTOS, R.string.sync_scope_product_photos, R.string.sync_scope_product_photos_hint, enabled = SyncGroup.PRODUCTS in scope)
    row(SyncGroup.RECEIPT_PHOTOS, R.string.sync_receipt_photos, R.string.sync_receipt_photos_hint, enabled = SyncGroup.PURCHASES in scope)
}
