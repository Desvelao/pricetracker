package app.example.pricetracker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.domain.FeedMembership
import app.example.pricetracker.domain.Product
import app.example.pricetracker.sync.SyncController
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.SelectionBar
import app.example.pricetracker.ui.SelectionState
import app.example.pricetracker.ui.rememberNameOrder
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.synckit.protocol.model.Feed
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Member
import dev.synckit.protocol.model.Role
import dev.synckit.protocol.model.Space
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

// ---- the list of feeds ------------------------------------------------------------------------------------------

/** One of this account's feeds with how many of its products are shared in it. */
data class FeedCard(val space: Space, val products: Int)

@HiltViewModel
class FeedsViewModel @Inject constructor(
    private val sync: SyncController,
    book: PriceBook,
    @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
) : SharingViewModel(context) {
    private val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    private val mine = MutableStateFlow<List<Space>>(emptyList())

    val cards = combine(mine, sync.feedSetup, snapshot) { spaces, setup, snap ->
        spaces.map { s -> FeedCard(s, snap?.let { FeedMembership.productsOf(s.id, setup, it.ownStoresByProduct).size } ?: 0) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val available = MutableStateFlow<List<Feed>>(emptyList())
    /** A home account exists: only it can publish this account's feeds. */
    val hasHome = MutableStateFlow(false)
    /** Feeds followed through a public connection (no account), which the server does not report as followed. */
    val followedPublic = MutableStateFlow<Set<String>>(emptySet())
    /** More than one server is connected: feeds show theirs. */
    val multi = MutableStateFlow(false)

    init { load() }

    fun host(feed: Feed): String = sync.feedHost(feed.spaceId)

    fun load() = run {
        hasHome.value = sync.servers.value.any { it.home && it.signedIn }
        multi.value = sync.servers.value.count { it.signedIn || it.url != null && it.mode == dev.synckit.android.ConnectionMode.PUBLIC } > 1
        mine.value = sync.myFeeds()
        available.value = sync.availableFeeds()
        followedPublic.value = available.value.map { it.spaceId }.filter { sync.followsPublicly(it) }.toSet()
    }

    fun create(name: String, onCreated: (String) -> Unit) = run { sync.createFeed(name)?.let { onCreated(it.id) }; load() }
    fun follow(feed: Feed) = run { sync.follow(feed); load() }
    fun unfollow(feed: Feed) = run { sync.unfollow(feed.spaceId); load() }
}

@Composable
fun FeedsScreen(onBack: () -> Unit, onOpen: (String) -> Unit, vm: FeedsViewModel = hiltViewModel()) {
    val cards by vm.cards.collectAsStateWithLifecycle()
    val available by vm.available.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val hasHome by vm.hasHome.collectAsStateWithLifecycle()
    val followedPublic by vm.followedPublic.collectAsStateWithLifecycle()
    val multi by vm.multi.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }
    // Back from a feed (renamed, published, deleted): the list shows what the feed screen changed.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { vm.load() }

    Scaffold(topBar = { BackTopBar(stringResource(R.string.feeds_title), onBack) }) { pad ->
        Column(Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.feeds_hint), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.feed_mine), style = MaterialTheme.typography.titleMedium)
            if (!hasHome) {
                Text(stringResource(R.string.feed_needs_home), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                if (cards.isEmpty()) Text(stringResource(R.string.feed_none_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
                cards.forEach { FeedCardRow(it) { onOpen(it.space.id) } }
                OutlinedButton(enabled = !busy, onClick = { creating = true }) { Text(stringResource(R.string.feed_new)) }
            }
            HorizontalDivider()
            Text(stringResource(R.string.feed_following), style = MaterialTheme.typography.titleMedium)
            if (available.isEmpty()) Text(stringResource(R.string.feed_none_available), color = MaterialTheme.colorScheme.onSurfaceVariant)
            available.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name)
                        val where = if (multi) vm.host(f).takeIf { it.isNotBlank() } else null
                        Text(listOfNotNull(f.owner, where).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val following = f.subscribed || f.spaceId in followedPublic
                    Switch(checked = following, enabled = !busy, onCheckedChange = { if (it) vm.follow(f) else vm.unfollow(f) })
                }
            }
        }
    }
    if (creating) TextFieldDialog(stringResource(R.string.feed_new), stringResource(R.string.feed_name), busy, { creating = false }) {
        creating = false
        vm.create(it, onOpen)
    }
    error?.let { MessageDialog(it) { vm.error.value = null } }
}

@Composable
private fun FeedCardRow(card: FeedCard, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(card.space.name, style = MaterialTheme.typography.titleMedium)
            Text(
                listOf(visibilityLabel(card.space.feedVisibility), pluralStringResource(R.plurals.feed_products_count, card.products, card.products))
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun visibilityLabel(v: FeedVisibility) = stringResource(
    when (v) { FeedVisibility.NONE -> R.string.feed_off; FeedVisibility.MEMBERS -> R.string.feed_members; FeedVisibility.PUBLIC -> R.string.feed_public },
)

// ---- one feed ---------------------------------------------------------------------------------------------------

/** A product shown in a feed; [indirect]: it is there through an `all` or store rule, so it cannot be removed one by one. */
data class FeedProduct(val product: Product, val indirect: Boolean)

@HiltViewModel
class FeedDetailViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val sync: SyncController,
    book: PriceBook,
    @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
) : SharingViewModel(context) {
    val id: String = checkNotNull(handle["id"])
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val feed = MutableStateFlow<Space?>(null)
    /** False until the first load ends, so "this feed no longer exists" is not flashed. */
    val loaded = MutableStateFlow(false)
    val members = MutableStateFlow<List<Member>>(emptyList())
    val selection = SelectionState<String>()

    val rules = sync.feedSetup.combine(feed) { setup, _ -> setup.rules.filter { it.feedId == id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Products in this feed, by name order given by the screen (unsorted here). */
    val products = combine(snapshot, sync.feedSetup) { snap, setup ->
        if (snap == null) emptyList() else {
            val ids = FeedMembership.productsOf(id, setup, snap.ownStoresByProduct)
            ids.mapNotNull { snap.productById[it] }.map { FeedProduct(it, FeedMembership.isIndirect(id, it.id, setup)) }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { load() }

    fun load() = run {
        val f = sync.myFeed(id)
        feed.value = f
        members.value = if (f?.feedVisibility == FeedVisibility.MEMBERS) sync.members(f.id).filter { it.role != Role.OWNER } else emptyList()
        loaded.value = true
    }

    fun publish(v: FeedVisibility) = run { sync.publish(id, v); load() }
    fun rename(name: String) = run { sync.renameFeed(id, name); load() }
    fun setRule(kind: String, target: String?, on: Boolean) = run { sync.setRule(id, kind, target, on); load() }
    fun addProducts(ids: Set<String>) = run { sync.setRules(id, "product", ids.toList(), true); load() }
    fun removeProducts(ids: Set<String>) = run { sync.setRules(id, "product", ids.toList(), false); selection.stop(); load() }
    fun addMember(username: String) = run { sync.addMember(id, username, Role.VIEWER); load() }
    fun removeMember(m: Member) = run { sync.removeMember(id, m.userId); load() }
    fun delete(done: () -> Unit) = run { sync.deleteSpace(id); done() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FeedDetailScreen(onBack: () -> Unit, vm: FeedDetailViewModel = hiltViewModel()) {
    val feed by vm.feed.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val members by vm.members.collectAsStateWithLifecycle()
    val products by vm.products.collectAsStateWithLifecycle()
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val picking by vm.selection.keys.collectAsStateWithLifecycle()
    val order = rememberNameOrder()
    var pickStore by remember { mutableStateOf(false) }
    var pickProducts by remember { mutableStateOf(false) }
    var addingMember by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    val sorted = remember(products, order) { products.sortedWith { a, b -> order.compare(a.product.name, b.product.name) } }
    val selectable = sorted.filter { !it.indirect }.map { it.product.id }
    val selecting = picking != null && selectable.isNotEmpty()
    val selected = picking.orEmpty().intersect(selectable.toSet())
    BackHandler(enabled = selecting) { vm.selection.stop() }

    val space = feed
    val visibility = space?.feedVisibility ?: FeedVisibility.NONE

    Scaffold(topBar = {
        if (selecting) {
            SelectionBar(selected.size, onClose = { vm.selection.stop() }, onSelectAll = { vm.selection.selectAll(selectable) }) {
                OutlinedButton(enabled = !busy && selected.isNotEmpty(), onClick = { vm.removeProducts(selected) }, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.feed_remove_products))
                }
            }
        } else BackTopBar(space?.name ?: stringResource(R.string.feeds_title), onBack)
    }) { pad ->
        if (space == null) {
            if (loaded) Text(stringResource(R.string.feed_gone), Modifier.padding(pad).padding(16.dp))
            return@Scaffold
        }
        LazyColumn(Modifier.padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.feed_who_sees), style = MaterialTheme.typography.titleSmall)
                    for (v in listOf(FeedVisibility.NONE, FeedVisibility.MEMBERS, FeedVisibility.PUBLIC)) {
                        Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { if (v != visibility) vm.publish(v) }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = v == visibility, onClick = null)
                            Text(visibilityLabel(v), Modifier.padding(start = 8.dp))
                        }
                    }
                    if (visibility == FeedVisibility.NONE && rules.isNotEmpty()) {
                        Text(stringResource(R.string.feed_off_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (visibility == FeedVisibility.MEMBERS) {
                        Text(stringResource(R.string.feed_who), style = MaterialTheme.typography.titleSmall)
                        members.forEach { m -> RuleRow(m.username, busy) { vm.removeMember(m) } }
                        TextButton(enabled = !busy, onClick = { addingMember = true }) { Text(stringResource(R.string.space_add_member)) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    val all = rules.any { it.kind == "all" }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.feed_everything), Modifier.weight(1f))
                        Switch(checked = all, enabled = !busy, onCheckedChange = { vm.setRule("all", null, it) })
                    }
                    if (!all) {
                        Text(stringResource(R.string.feed_stores), style = MaterialTheme.typography.titleSmall)
                        rules.filter { it.kind == "store" }.forEach { r -> snap?.storeById?.get(r.targetId)?.let { RuleRow(it.name, busy) { vm.setRule("store", r.targetId, false) } } }
                        TextButton(enabled = !busy, onClick = { pickStore = true }) { Text(stringResource(R.string.feed_add_store)) }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.feed_products_in, sorted.size), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        TextButton(enabled = !busy, onClick = { pickProducts = true }) { Text(stringResource(R.string.feed_add_products)) }
                    }
                    if (sorted.isEmpty()) Text(stringResource(R.string.feed_products_empty_here), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (sorted.any { it.indirect }) Text(stringResource(R.string.feed_indirect_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(sorted, key = { it.product.id }) { fp ->
                val id = fp.product.id
                val isSelected = id in selected
                Card(
                    Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (selecting && !fp.indirect) vm.selection.toggle(id) },
                        onLongClick = { if (!fp.indirect) { if (selecting) vm.selection.toggle(id) else vm.selection.start(id) } },
                    ),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selecting && !fp.indirect) Checkbox(isSelected, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(fp.product.name, style = MaterialTheme.typography.bodyLarge)
                            if (fp.indirect) Text(stringResource(R.string.feed_via_rule), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !busy, onClick = { renaming = true }) { Text(stringResource(R.string.feed_rename)) }
                    TextButton(enabled = !busy, onClick = { deleting = true }) { Text(stringResource(R.string.feed_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (pickStore) {
        val taken = rules.filter { it.kind == "store" }.mapNotNull { it.targetId }.toSet()
        PickDialog(snap?.stores.orEmpty().filter { it.id !in taken }.map { it.id to it.name }, { pickStore = false }) { vm.setRule("store", it, true); pickStore = false }
    }
    if (pickProducts) {
        val inFeed = rules.filter { it.kind == "product" }.mapNotNull { it.targetId }.toSet()
        MultiProductPickerDialog(
            products = snap?.products.orEmpty(), onList = inFeed, onDismiss = { pickProducts = false },
            onConfirm = { vm.addProducts(it); pickProducts = false },
            title = stringResource(R.string.feed_add_products), listedNote = stringResource(R.string.feed_already_in),
            confirmLabel = { n -> pluralStringResource(R.plurals.feed_add_n, n, n) },
        )
    }
    if (addingMember) TextFieldDialog(stringResource(R.string.space_add_member), stringResource(R.string.sync_username), busy, { addingMember = false }) { vm.addMember(it); addingMember = false }
    if (renaming) TextFieldDialog(stringResource(R.string.feed_rename), stringResource(R.string.feed_name), busy, { renaming = false }) { vm.rename(it); renaming = false }
    if (deleting) ConfirmDialog(stringResource(R.string.feed_delete_title), stringResource(R.string.feed_delete_text), stringResource(R.string.feed_delete), { deleting = false }) {
        deleting = false
        vm.delete(onBack)
    }
    error?.let { MessageDialog(it) { vm.error.value = null } }
}
