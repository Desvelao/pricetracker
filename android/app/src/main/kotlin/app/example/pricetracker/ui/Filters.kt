package app.example.pricetracker.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.launch
import app.example.pricetracker.PriceStatus
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.domain.TextSearch
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material3.AssistChip
import androidx.compose.material.icons.filled.Check
import app.example.pricetracker.R
import app.example.pricetracker.data.repo.GroupMode
import androidx.compose.ui.semantics.heading

/** The names of the user's language in alphabetical order. */
@Composable
fun rememberNameOrder(): Comparator<String> {
    val locale = currentLocale()
    return remember(locale) { nameOrder(locale) }
}

/** A filter chip that opens a menu of options; [current] is ticked in the menu. */
@Composable
fun <T> FilterMenu(label: String, selected: Boolean, options: List<Pair<T, String>>, current: T, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        FilterChip(selected = selected, onClick = { open = true }, label = { Text(label) })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) ->
                val chosen = value == current
                DropdownMenuItem(
                    text = { Text(text) }, onClick = { open = false; onPick(value) },
                    trailingIcon = if (chosen) { { Icon(Icons.Filled.Check, contentDescription = null) } } else null,
                    modifier = Modifier.semantics { this.selected = chosen },
                )
            }
        }
    }
}

/** "Price: any | stale | offer | none", offering [options]. */
@Composable
fun PriceStatusMenu(current: PriceStatus, options: List<PriceStatus>, onPick: (PriceStatus) -> Unit) {
    val labels = options.map {
        it to stringResource(
            when (it) {
                PriceStatus.ANY -> R.string.price_status_any
                PriceStatus.STALE -> R.string.price_status_stale
                PriceStatus.OFFER -> R.string.price_status_offer
                PriceStatus.NONE -> R.string.price_status_none
            },
        )
    }
    FilterMenu(
        label = stringResource(R.string.filter_price, labels.firstOrNull { it.first == current }?.second ?: ""),
        selected = current != PriceStatus.ANY, options = labels, current = current, onPick = onPick,
    )
}

/**
 * "Group: none | category | tag | store", offering [options]. A saved mode a screen does not offer counts as none.
 */
@Composable
fun GroupMenu(current: GroupMode, options: List<GroupMode>, onPick: (GroupMode) -> Unit) {
    val shown = current.takeIf { it in options } ?: GroupMode.NONE
    val labels = options.map {
        it to stringResource(
            when (it) {
                GroupMode.NONE -> R.string.group_none
                GroupMode.CATEGORY -> R.string.group_category
                GroupMode.TAG -> R.string.group_tag
                GroupMode.STORE -> R.string.group_store
            },
        )
    }
    FilterMenu(
        label = stringResource(R.string.group_prefix, labels.firstOrNull { it.first == shown }?.second ?: ""),
        selected = shown != GroupMode.NONE, options = labels, current = shown, onPick = onPick,
    )
}

/** The heading of a group, with how many rows it shows and, when given, their store's [total]. */
@Composable
fun GroupHeader(group: ItemGroup<*>, total: String? = null) {
    val title = group.title ?: stringResource(
        when (group.kind) {
            GroupKind.NO_CATEGORY -> R.string.no_category
            GroupKind.NO_TAG -> R.string.no_tag
            GroupKind.NO_PRICE -> R.string.no_price_group
            else -> R.string.skipped_group
        },
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "${title.uppercase(currentLocale())} · ${group.items.size}", Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (total != null) Text(total, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Editable set of tags: removable chips, an input with an Add button and suggestion chips of tags already in use.
 * Tags are trimmed and lower-case, like everywhere else. Used by the product form and the bulk tag dialog.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagEditor(tags: SnapshotStateList<String>, known: List<String>, modifier: Modifier = Modifier) {
    var input by remember { mutableStateOf("") }
    fun addTag(raw: String) {
        val tag = raw.trim().lowercase()
        if (tag.isNotEmpty() && tag !in tags) tags.add(tag)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tags.toList().forEach { tag ->
                InputChip(
                    selected = true, onClick = { tags.remove(tag) }, label = { Text(tag) },
                    trailingIcon = { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_tag, tag), modifier = Modifier.size(18.dp)) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                input, { input = it }, label = { Text(stringResource(R.string.add_tag)) }, singleLine = true, modifier = Modifier.weight(1f),
                // The keyboard's Done adds the tag, like the Add button.
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { addTag(input); input = "" }),
            )
            TextButton(onClick = { addTag(input); input = "" }, enabled = input.isNotBlank()) { Text(stringResource(R.string.add)) }
        }
        // What is typed narrows the suggestions, so every tag can be reached.
        val order = rememberNameOrder()
        val suggestions = known.filter { it !in tags && TextSearch.matches(input, it) }.sortedWith(order).take(8)
        if (suggestions.isNotEmpty()) {
            Text(stringResource(R.string.tag_suggestions), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions.forEach { tag -> SuggestionChip(onClick = { addTag(tag) }, label = { Text(tag) }) }
            }
        }
    }
}

/** The key of the `LazyColumn` item that holds a [ListSearchField] given a `listState`. */
const val SEARCH_ITEM_KEY = "search"

/**
 * Search field of a list screen or picker: a clear button while there is text, then [trailing] if given.
 * Inside a scrolling list, pass its [listState] and put the field in `item(key = SEARCH_ITEM_KEY)`: on focus the field
 * scrolls to the top, so the matches fill the space above the keyboard instead of the content above the field.
 */
@Composable
fun ListSearchField(
    query: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null, listState: LazyListState? = null,
) {
    val scope = rememberCoroutineScope()
    // Scrolls the field's own item to the top. Needs the item on screen, which it is whenever the user can tap or type in it.
    fun toTop() {
        if (listState == null) return
        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == SEARCH_ITEM_KEY }?.index
            ?.let { scope.launch { listState.animateScrollToItem(it) } }
    }
    // A tap also counts when the field is already focused (the user scrolled away and taps it again); the initial
    // pass only observes the touch, the field still gets it.
    val focusToTop = if (listState == null) Modifier else Modifier
        .onFocusChanged { if (it.isFocused) toTop() }
        .pointerInput(Unit) {
            awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); toTop() }
        }
    OutlinedTextField(
        value = query, onValueChange = { onChange(it); toTop() }, singleLine = true, placeholder = { Text(hint) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isEmpty() && trailing == null) null else { {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Filled.Close, stringResource(R.string.clear_search)) }
                trailing?.invoke()
            }
        } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = LocalFocusManager.current.let { focus -> KeyboardActions(onSearch = { focus.clearFocus() }) },
        modifier = modifier.then(focusToTop).fillMaxWidth(),
    )
}

/** Shown beside the filter chips while any filter or search is on. The sort is kept. */
@Composable
fun ClearFiltersChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    AssistChip(
        onClick = onClick, label = { Text(stringResource(R.string.clear_filters)) }, modifier = modifier,
        leadingIcon = { Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp)) },
    )
}

/**
 * Top bar of selection mode: close, "N selected", Select all, and a row of action buttons given by [actions]
 * (each should take `Modifier.weight(1f)`). [windowInsets] is empty where a parent already pads for the status bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(
    count: Int, onClose: () -> Unit, onSelectAll: () -> Unit,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    /** A second row of buttons, for screens whose actions no longer fit one row at a large font size. */
    moreActions: (@Composable RowScope.() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit,
) {
    val container = MaterialTheme.colorScheme.primaryContainer
    Column(Modifier.background(container)) {
        TopAppBar(
            title = { Text(pluralStringResource(R.plurals.selected_count, count, count), style = MaterialTheme.typography.titleLarge) },
            navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.leave_selection)) } },
            actions = { TextButton(onClick = onSelectAll) { Text(stringResource(R.string.select_all)) } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = container),
            windowInsets = windowInsets,
        )
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        if (moreActions != null) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = moreActions)
        }
    }
}

/** Which rows of a screen are selected for a bulk action; null while not selecting. Lives in the ViewModel. */
class SelectionState<K> {
    private val mutable = MutableStateFlow<Set<K>?>(null)
    val keys: StateFlow<Set<K>?> = mutable.asStateFlow()

    fun start(key: K) { mutable.value = setOf(key) }
    fun toggle(key: K) = mutable.update { it?.let { set -> if (key in set) set - key else set + key } }
    fun selectAll(keys: Collection<K>) { mutable.value = keys.toSet() }
    fun stop() { mutable.value = null }
}

/** Picks the store the selected rows move to. */
@Composable
fun BulkStoreDialog(title: String, stores: List<Pair<String, String>>, hint: String?, onDismiss: () -> Unit, onApply: (storeId: String) -> Unit) {
    var picked by remember { mutableStateOf<String?>(null) }
    val order = rememberNameOrder()
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                stores.sortedWith { a, b -> order.compare(a.second, b.second) }.forEach { (id, name) ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = picked == id, role = Role.RadioButton, onClick = { picked = id }).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = picked == id, onClick = null)
                        Text(name, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { picked?.let(onApply) }, enabled = picked != null) { Text(stringResource(R.string.apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
