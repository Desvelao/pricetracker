package app.example.pricetracker

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import app.example.pricetracker.domain.TextSearch
import app.example.pricetracker.sync.FeedRule
import app.example.pricetracker.sync.ServerEntry
import app.example.pricetracker.sync.SyncController
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.currentLocale
import app.example.pricetracker.ui.rememberNameOrder
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.synckit.android.SyncHttpException
import dev.synckit.protocol.model.Feed
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Invite
import dev.synckit.protocol.model.Member
import dev.synckit.protocol.model.Role
import dev.synckit.protocol.model.Space
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The sync flavour's screens: shared spaces and price feeds. */
fun NavGraphBuilder.syncRoutes(nav: NavController) {
    composable(ROUTE_SPACES) { SpacesScreen(onBack = { nav.popBackStack() }) }
    composable(ROUTE_FEEDS) { FeedsScreen(onBack = { nav.popBackStack() }, onOpen = { nav.navigate(feedRoute(it)) }) }
    composable("sync/feed/{id}", arguments = listOf(androidx.navigation.navArgument("id") { type = androidx.navigation.NavType.StringType })) {
        FeedDetailScreen(onBack = { nav.popBackStack() })
    }
}

const val ROUTE_SPACES = "sync/spaces"
const val ROUTE_FEEDS = FEEDS_ROUTE

/** Runs [block] with a busy flag and turns failures into a message (server texts as the server sent them). */
abstract class SharingViewModel(private val context: android.content.Context) : ViewModel() {
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)

    protected fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            busy.value = true
            try { block() } catch (e: Exception) {
                error.value = when (e) {
                    is SyncHttpException -> e.error?.message ?: context.getString(R.string.sync_err_server)
                    is java.io.IOException -> context.getString(R.string.sync_err_unreachable)
                    else -> e.message ?: context.getString(R.string.sync_err_other)
                }
            } finally { busy.value = false }
        }
    }
}

// ---- spaces ---------------------------------------------------------------------------------------------------

@HiltViewModel
class SpacesViewModel @Inject constructor(
    private val sync: SyncController,
    @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
) : SharingViewModel(context) {
    val spaces = MutableStateFlow<List<Space>>(emptyList())
    val members = MutableStateFlow<Pair<Space, List<Member>>?>(null)
    val invite = MutableStateFlow<Invite?>(null)
    val moved = MutableStateFlow<Int?>(null)
    val me: String? get() = sync.username

    init { load() }

    fun load() = run { spaces.value = sync.households() }
    fun create(name: String, serverId: String?) = run {
        if (serverId != null) sync.createHousehold(name, serverId) else sync.createHousehold(name)
        spaces.value = sync.households()
    }
    fun join(code: String, serverId: String?) = run {
        if (serverId != null) sync.join(code, serverId) else sync.join(code)
        spaces.value = sync.households()
    }

    /** Accounts this phone is signed in to; with more than one, households show their server and creating asks where. */
    fun accounts(): List<ServerEntry> = sync.accountServers()
    fun host(space: Space): String = sync.serverHost(space.id)
    fun leave(space: Space) = run { sync.leave(space.id); spaces.value = sync.households() }
    fun openMembers(space: Space) = run { members.value = space to sync.members(space.id) }
    fun addMember(space: Space, username: String) = run { sync.addMember(space.id, username); members.value = space to sync.members(space.id) }
    fun removeMember(space: Space, m: Member) = run { sync.removeMember(space.id, m.userId); members.value = space to sync.members(space.id) }
    fun invite(space: Space) = run { invite.value = sync.invite(space.id) }
    fun moveEverything(space: Space) = run { moved.value = sync.moveEverything(space.id) }
    fun delete(space: Space) = run { sync.deleteSpace(space.id); spaces.value = sync.households() }
}

private sealed interface SpaceDialog {
    /** Which server a new or joined household is on (asked when signed in to several). */
    data class PickServer(val join: Boolean) : SpaceDialog
    data class Create(val serverId: String? = null) : SpaceDialog
    data class Join(val serverId: String? = null) : SpaceDialog
    data class Move(val space: Space) : SpaceDialog
    data class Leave(val space: Space) : SpaceDialog
    data class Delete(val space: Space) : SpaceDialog
    data class AddMember(val space: Space) : SpaceDialog
}

@Composable
fun SpacesScreen(onBack: () -> Unit, vm: SpacesViewModel = hiltViewModel()) {
    val spaces by vm.spaces.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val members by vm.members.collectAsStateWithLifecycle()
    val invite by vm.invite.collectAsStateWithLifecycle()
    val moved by vm.moved.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<SpaceDialog?>(null) }
    val locale = currentLocale()
    val accounts = vm.accounts()
    val multi = accounts.size > 1

    Scaffold(topBar = { BackTopBar(stringResource(R.string.spaces_title), onBack) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.spaces_hint), style = MaterialTheme.typography.bodyMedium)
            if (spaces.isEmpty() && !busy) Text(stringResource(R.string.spaces_none), color = MaterialTheme.colorScheme.onSurfaceVariant)
            for (s in spaces) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(s.name, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.space_owner_role, s.owner, roleLabel(s.role)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (multi) vm.host(s).takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Row {
                            TextButton(enabled = !busy, onClick = { vm.openMembers(s) }) { Text(stringResource(R.string.space_members)) }
                            if (s.role == Role.OWNER) TextButton(enabled = !busy, onClick = { vm.invite(s) }) { Text(stringResource(R.string.space_invite)) }
                        }
                        Row {
                            if (s.role != Role.VIEWER) TextButton(enabled = !busy, onClick = { dialog = SpaceDialog.Move(s) }) { Text(stringResource(R.string.space_move_everything)) }
                            if (s.role != Role.OWNER) TextButton(enabled = !busy, onClick = { dialog = SpaceDialog.Leave(s) }) { Text(stringResource(R.string.space_leave), color = MaterialTheme.colorScheme.error) }
                            else TextButton(enabled = !busy, onClick = { dialog = SpaceDialog.Delete(s) }) { Text(stringResource(R.string.space_delete), color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
            Row {
                TextButton(enabled = !busy, onClick = { dialog = if (multi) SpaceDialog.PickServer(join = false) else SpaceDialog.Create() }) { Text(stringResource(R.string.space_new)) }
                TextButton(enabled = !busy, onClick = { dialog = if (multi) SpaceDialog.PickServer(join = true) else SpaceDialog.Join() }) { Text(stringResource(R.string.space_join)) }
            }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is SpaceDialog.PickServer -> PickDialog(accounts.map { it.id to "${it.host} · ${it.username.orEmpty()}" }, { dialog = null }, sorted = false) { id ->
            dialog = if (d.join) SpaceDialog.Join(id) else SpaceDialog.Create(id)
        }
        is SpaceDialog.Create -> TextFieldDialog(stringResource(R.string.space_new), stringResource(R.string.space_name), busy, { dialog = null }) { vm.create(it, d.serverId); dialog = null }
        is SpaceDialog.Join -> TextFieldDialog(stringResource(R.string.space_join), stringResource(R.string.space_invite_code), busy, { dialog = null }) { vm.join(it, d.serverId); dialog = null }
        is SpaceDialog.AddMember -> TextFieldDialog(stringResource(R.string.space_add_member), stringResource(R.string.sync_username), busy, { dialog = null }) { vm.addMember(d.space, it); dialog = null }
        is SpaceDialog.Move -> ConfirmDialog(stringResource(R.string.space_move_title, d.space.name), stringResource(R.string.space_move_text), stringResource(R.string.space_move_everything), { dialog = null }) { vm.moveEverything(d.space); dialog = null }
        is SpaceDialog.Delete -> ConfirmDialog(stringResource(R.string.space_delete_title, d.space.name), stringResource(R.string.space_delete_text), stringResource(R.string.space_delete), { dialog = null }) { vm.delete(d.space); dialog = null }
        is SpaceDialog.Leave -> ConfirmDialog(stringResource(R.string.space_leave_title, d.space.name), stringResource(R.string.space_leave_text), stringResource(R.string.space_leave), { dialog = null }) { vm.leave(d.space); dialog = null }
    }
    members?.let { (space, list) ->
        AlertDialog(
            onDismissRequest = { vm.members.value = null }, title = { Text(stringResource(R.string.space_members_of, space.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    list.forEach { m ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${m.username} · ${roleLabel(m.role)}", Modifier.weight(1f))
                            if (space.role == Role.OWNER && m.role != Role.OWNER) TextButton(onClick = { vm.removeMember(space, m) }) { Text(stringResource(R.string.space_remove)) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.members.value = null }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { if (space.role == Role.OWNER) TextButton(onClick = { vm.members.value = null; dialog = SpaceDialog.AddMember(space) }) { Text(stringResource(R.string.space_add_member)) } },
        )
    }
    invite?.let { inv ->
        AlertDialog(
            onDismissRequest = { vm.invite.value = null }, title = { Text(stringResource(R.string.space_invite_code)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(inv.code, style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.space_invite_text, DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(inv.expiresAt))))
                }
            },
            confirmButton = { TextButton(onClick = { vm.invite.value = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
    moved?.let { n -> MessageDialog(stringResource(R.string.space_moved, n)) { vm.moved.value = null } }
    error?.let { MessageDialog(it) { vm.error.value = null } }
}

@Composable
private fun roleLabel(role: Role?) = stringResource(
    when (role) { Role.OWNER -> R.string.role_owner; Role.VIEWER -> R.string.role_viewer; else -> R.string.role_editor },
)

// ---- share a list -------------------------------------------------------------------------------------------

@HiltViewModel
class ShareListViewModel @Inject constructor(
    private val sync: SyncController,
    @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
) : SharingViewModel(context) {
    val signedIn = sync.signedIn
    val households = MutableStateFlow<List<Space>?>(null)
    val done = MutableStateFlow(false)
    fun load() = run { households.value = sync.households().filter { it.role != Role.VIEWER } }
    fun share(listId: String, space: Space) = run { sync.shareList(listId, space.id); done.value = true }
}

/** List detail top bar: "Share list" (move it, with what it needs, into a household). Only while signed in. */
@Composable
fun ShareListAction(listId: String, vm: ShareListViewModel = hiltViewModel()) {
    val signedIn by vm.signedIn.collectAsStateWithLifecycle()
    if (!signedIn) return
    var open by remember { mutableStateOf(false) }
    val households by vm.households.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val done by vm.done.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    IconButton(onClick = { open = true; vm.load() }) { Icon(Icons.Filled.Share, stringResource(R.string.share_list)) }
    if (open) {
        var picked by remember { mutableStateOf<Space?>(null) }
        AlertDialog(
            onDismissRequest = { open = false }, title = { Text(stringResource(R.string.share_list)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.share_list_text), style = MaterialTheme.typography.bodyMedium)
                    val list = households
                    if (list != null && list.isEmpty()) Text(stringResource(R.string.share_list_no_household), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    list.orEmpty().forEach { s ->
                        Row(Modifier.fillMaxWidth().clickable { picked = s }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = picked?.id == s.id, onClick = { picked = s })
                            Text(s.name)
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy && picked != null, onClick = { picked?.let { vm.share(listId, it) }; open = false }) { Text(stringResource(R.string.share_list_confirm)) } },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (done) MessageDialog(stringResource(R.string.share_list_done)) { vm.done.value = false }
    error?.let { MessageDialog(it) { vm.error.value = null } }
}

// ---- feed helpers (the screens are in FeedsScreens.kt) ---------------------------------------------------------

@Composable
internal fun RuleRow(name: String, busy: Boolean, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.weight(1f))
        TextButton(enabled = !busy, onClick = onRemove) { Text(stringResource(R.string.space_remove)) }
    }
}

@Composable
internal fun PickDialog(options: List<Pair<String, String>>, onDismiss: () -> Unit, sorted: Boolean = true, onPick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val order = rememberNameOrder()
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(stringResource(R.string.feed_search)) }, modifier = Modifier.fillMaxWidth())
                options.filter { TextSearch.matches(query, it.second) }.let { l -> if (sorted) l.sortedWith { a, b -> order.compare(a.second, b.second) } else l }.take(200).forEach { (id, name) ->
                    Text(name, Modifier.fillMaxWidth().clickable { onPick(id) }.padding(vertical = 12.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ---- shared dialogs -------------------------------------------------------------------------------------------

@Composable
internal fun TextFieldDialog(title: String, label: String, busy: Boolean, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(label) }) },
        confirmButton = { TextButton(enabled = !busy && text.isNotBlank(), onClick = { onSubmit(text) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun MessageDialog(text: String, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, text = { Text(text) }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } })
}
