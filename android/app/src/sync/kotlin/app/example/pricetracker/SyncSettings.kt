package app.example.pricetracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.protocol.InviteResponse
import app.example.pricetracker.protocol.SpaceInfo
import app.example.pricetracker.ui.currentLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the sync section shows and asks for. One dialog at a time. */
sealed interface SyncDialog {
    data class SignIn(val error: String? = null) : SyncDialog
    data class Spaces(val spaces: List<SpaceInfo>) : SyncDialog
    data class ConfirmSwitch(val space: SpaceInfo) : SyncDialog
    data object NewSpace : SyncDialog
    data object Join : SyncDialog
    data class Invite(val invite: InviteResponse) : SyncDialog
    data object ConfirmSignOut : SyncDialog
    data class Error(val text: String) : SyncDialog
}

@HiltViewModel
class SyncSettingsViewModel @Inject constructor(
    private val engine: SyncEngine,
    store: SyncSettingsStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    val config = store.config.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val dialog = MutableStateFlow<SyncDialog?>(null)
    val busy = MutableStateFlow(false)
    val result = MutableStateFlow<String?>(null)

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
        is IllegalArgumentException -> e.message ?: context.getString(R.string.sync_err_invalid)
        is SyncHttpException -> e.message ?: context.getString(R.string.sync_err_server)
        is java.io.IOException -> context.getString(R.string.sync_err_unreachable)
        else -> context.getString(R.string.sync_err_other)
    }

    fun signIn(server: String, user: String, password: String, register: Boolean, invite: String) = launchBusy {
        try {
            val spaces = engine.signIn(server, user, password, register, invite)
            // Use the first space, or make a private one, so syncing works straight away; "Space" switches later.
            val space = spaces.firstOrNull() ?: engine.createSpace(DEFAULT_SPACE_NAME)
            engine.selectSpace(space)
            dialog.value = null
            sync()
        } catch (e: Exception) { dialog.value = SyncDialog.SignIn(message(e)) }
    }

    fun openSpaces() = launchBusy {
        try { dialog.value = SyncDialog.Spaces(engine.spaces()) } catch (e: Exception) { dialog.value = SyncDialog.Error(message(e)) }
    }

    fun switchTo(space: SpaceInfo) = launchBusy {
        try { engine.selectSpace(space); dialog.value = null; sync() } catch (e: Exception) { dialog.value = SyncDialog.Error(message(e)) }
    }

    fun createSpace(name: String) = launchBusy {
        try { dialog.value = SyncDialog.ConfirmSwitch(engine.createSpace(name.trim())) } catch (e: Exception) { dialog.value = SyncDialog.Error(message(e)) }
    }

    fun join(code: String) = launchBusy {
        try { dialog.value = SyncDialog.ConfirmSwitch(engine.joinSpace(code)) } catch (e: Exception) { dialog.value = SyncDialog.Error(message(e)) }
    }

    fun invite(spaceId: String) = launchBusy {
        try { dialog.value = SyncDialog.Invite(engine.invite(spaceId)) } catch (e: Exception) { dialog.value = SyncDialog.Error(message(e)) }
    }

    fun signOut() = launchBusy { engine.signOut(); dialog.value = null }

    fun syncNow() = launchBusy { sync() }

    private suspend fun sync() {
        result.value = when (val o = engine.syncOnce()) {
            is SyncOutcome.Done -> "ok:${o.pushed}:${o.pulled}"
            is SyncOutcome.Failed -> "failed:${o.message}"
            SyncOutcome.NotConfigured -> null
        }
    }

    private companion object { const val DEFAULT_SPACE_NAME = "Private" }
}

@Composable
fun SyncSettingsSection(vm: SyncSettingsViewModel = hiltViewModel()) {
    val cfg by vm.config.collectAsStateWithLifecycle()
    val dialog by vm.dialog.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val c = cfg ?: return
    val locale = currentLocale()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.sync_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 16.dp))
        if (!c.signedIn) {
            SettingRow(stringResource(R.string.sync_setup), c.lastError ?: stringResource(R.string.sync_setup_hint), null) { vm.show(SyncDialog.SignIn()) }
        } else {
            SettingRow(stringResource(R.string.sync_server), c.username + " · " + c.serverUrl.removePrefix("https://"), null) { }
            SettingRow(stringResource(R.string.sync_space), stringResource(R.string.sync_space_hint), c.spaceName) { vm.openSpaces() }
            val status = when {
                busy -> stringResource(R.string.sync_syncing)
                c.lastError != null -> stringResource(R.string.sync_failed, c.lastError!!)
                c.lastSyncAt != null -> stringResource(R.string.sync_last, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(c.lastSyncAt!!)))
                else -> stringResource(R.string.sync_never)
            }
            val detail = result?.takeIf { it.startsWith("ok:") && !busy }?.split(":")?.let { stringResource(R.string.sync_result, it[1].toInt(), it[2].toInt()) }
            SettingRow(stringResource(R.string.sync_now), listOfNotNull(status, detail, c.lastRejected.takeIf { it > 0 }?.let { stringResource(R.string.sync_rejected, it) }).joinToString("\n"), null) { if (!busy) vm.syncNow() }
            SettingRow(stringResource(R.string.sync_sign_out), null, null) { vm.show(SyncDialog.ConfirmSignOut) }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is SyncDialog.SignIn -> SignInDialog(d.error, busy, onDismiss = { vm.show(null) }, c.serverUrl, c.username) { server, user, pw, register, invite -> vm.signIn(server, user, pw, register, invite) }
        is SyncDialog.Spaces -> AlertDialog(
            onDismissRequest = { vm.show(null) }, title = { Text(stringResource(R.string.sync_choose_space)) },
            text = {
                Column {
                    d.spaces.forEach { s ->
                        Row(Modifier.fillMaxWidth().clickable { if (s.id != c.spaceId) vm.show(SyncDialog.ConfirmSwitch(s)) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = s.id == c.spaceId, onClick = null)
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(s.name)
                                Text(stringResource(if (s.role == "owner") R.string.sync_role_owner else R.string.sync_role_member), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    TextButton(onClick = { vm.show(SyncDialog.NewSpace) }) { Text(stringResource(R.string.sync_new_space)) }
                    TextButton(onClick = { vm.show(SyncDialog.Join) }) { Text(stringResource(R.string.sync_join_space)) }
                    if (c.spaceRole == "owner" && c.spaceId != null) TextButton(onClick = { vm.invite(c.spaceId!!) }) { Text(stringResource(R.string.sync_invite_someone)) }
                }
            },
            confirmButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.ok)) } },
        )
        is SyncDialog.ConfirmSwitch -> AlertDialog(
            onDismissRequest = { vm.show(null) }, title = { Text(stringResource(R.string.sync_switch_title, d.space.name)) },
            text = { Text(stringResource(R.string.sync_switch_text)) },
            confirmButton = { TextButton(enabled = !busy, onClick = { vm.switchTo(d.space) }) { Text(stringResource(R.string.sync_now)) } },
            dismissButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.cancel)) } },
        )
        SyncDialog.NewSpace -> OneFieldDialog(stringResource(R.string.sync_new_space), stringResource(R.string.sync_space_name), busy, { vm.show(null) }) { vm.createSpace(it) }
        SyncDialog.Join -> OneFieldDialog(stringResource(R.string.sync_join_space), stringResource(R.string.sync_invite_code), busy, { vm.show(null) }) { vm.join(it) }
        is SyncDialog.Invite -> AlertDialog(
            onDismissRequest = { vm.show(null) }, title = { Text(stringResource(R.string.sync_invite_code)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(d.invite.code, style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.sync_invite_text, DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(d.invite.expiresAt))))
                }
            },
            confirmButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.ok)) } },
        )
        SyncDialog.ConfirmSignOut -> AlertDialog(
            onDismissRequest = { vm.show(null) }, title = { Text(stringResource(R.string.sync_sign_out_title)) },
            text = { Text(stringResource(R.string.sync_sign_out_text)) },
            confirmButton = { TextButton(onClick = vm::signOut) { Text(stringResource(R.string.sync_sign_out)) } },
            dismissButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.cancel)) } },
        )
        is SyncDialog.Error -> AlertDialog(
            onDismissRequest = { vm.show(null) }, text = { Text(d.text) },
            confirmButton = { TextButton(onClick = { vm.show(null) }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun SignInDialog(
    error: String?, busy: Boolean, onDismiss: () -> Unit, server0: String, user0: String,
    onSubmit: (server: String, user: String, password: String, register: Boolean, invite: String) -> Unit,
) {
    var server by remember { mutableStateOf(server0) }
    var user by remember { mutableStateOf(user0) }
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

@Composable
private fun OneFieldDialog(title: String, label: String, busy: Boolean, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(label) }) },
        confirmButton = { TextButton(enabled = !busy && text.isNotBlank(), onClick = { onSubmit(text) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
