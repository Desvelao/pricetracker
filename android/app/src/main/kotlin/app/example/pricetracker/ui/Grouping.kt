package app.example.pricetracker.ui

import app.example.pricetracker.domain.nameOrder
import app.example.pricetracker.data.repo.GroupMode

/**
 * Groups items under their category for "follow the aisles": categories sorted alphabetically (ignoring case),
 * items without a category last under a null key. Items keep their original order inside a group.
 */
fun <T> groupedByCategory(items: List<T>, order: Comparator<String> = nameOrder(), category: (T) -> String?): List<Pair<String?, List<T>>> {
    val named = items.filter { !category(it).isNullOrBlank() }.groupBy { category(it)!!.trim() }
    val sorted = named.entries.sortedWith(compareBy(order) { it.key }).map { it.key to it.value }
    val none = items.filter { category(it).isNullOrBlank() }
    return if (none.isEmpty()) sorted else sorted + (null to none)
}

/**
 * Groups items under their tags: tags sorted alphabetically (ignoring case), items without a tag last under a null
 * key. By default an item with several tags is listed in every one of its tag groups ([eachTag] = false lists it once,
 * which shopping mode uses so that every product is on screen once). Items keep their order inside a group.
 */
fun <T> groupedByTag(
    items: List<T>, eachTag: Boolean = true, order: Comparator<String> = nameOrder(), tags: (T) -> List<String>,
): List<Pair<String?, List<T>>> {
    val byTag = sortedMapOf<String, MutableList<T>>(order)
    val none = mutableListOf<T>()
    for (item in items) {
        val own = tags(item).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            // With eachTag = false an item is listed once, under its alphabetically first tag.
            .let { all -> if (eachTag) all else all.sortedWith(order).take(1) }
        if (own.isEmpty()) none += item else own.forEach { byTag.getOrPut(it) { mutableListOf() } += item }
    }
    val sorted = byTag.entries.map { it.key to it.value.toList() }
    return if (none.isEmpty()) sorted else sorted + (null to none)
}

/** The store an item is grouped under. */
data class StoreRef(val id: String, val name: String)

/** What a group holds: everything (no grouping), the items under a name, or one of the leftovers listed last. */
enum class GroupKind { ALL, NAMED, NO_CATEGORY, NO_TAG, NO_PRICE, SKIPPED }

/**
 * One group on screen. [key] is unique within a grouping (for lazy-list keys), [title] is the category, tag or store
 * name of a [GroupKind.NAMED] group, and [storeId] is set when grouped by store.
 */
data class ItemGroup<T>(val key: String, val kind: GroupKind, val items: List<T>, val title: String? = null, val storeId: String? = null)

/**
 * Groups items under their store: stores in alphabetical order (two with the same name stay apart), then the items
 * with no price, then the [skipped] ones. Items keep their order inside a group.
 */
fun <T> groupedByStore(
    items: List<T>, order: Comparator<String> = nameOrder(), skipped: (T) -> Boolean = { false }, store: (T) -> StoreRef?,
): List<ItemGroup<T>> {
    val (out, kept) = items.partition(skipped)
    val byStore = kept.groupBy { store(it) }
    val named = byStore.keys.filterNotNull()
        .sortedWith(Comparator<StoreRef> { a, b -> order.compare(a.name, b.name) }.thenBy { it.id })
        .map { ItemGroup(it.id, GroupKind.NAMED, byStore.getValue(it), it.name, it.id) }
    return named + listOfNotNull(
        byStore[null]?.let { ItemGroup("", GroupKind.NO_PRICE, it) },
        out.takeIf { it.isNotEmpty() }?.let { ItemGroup("skipped", GroupKind.SKIPPED, it) },
    )
}

/**
 * The groups for the chosen mode. [category] and [tags] read the product behind an item, [store] and [skipped] are
 * only used when grouping by store. With a tag filter on, [onlyTag] keeps the other tags of the matching items from
 * showing as groups.
 */
fun <T> groupedBy(
    mode: GroupMode, items: List<T>, category: (T) -> String?, tags: (T) -> List<String>, eachTag: Boolean = true,
    order: Comparator<String> = nameOrder(), onlyTag: String? = null, skipped: (T) -> Boolean = { false },
    store: (T) -> StoreRef? = { null },
): List<ItemGroup<T>> {
    fun List<Pair<String?, List<T>>>.named(none: GroupKind) = map { (title, group) ->
        ItemGroup(title ?: "", if (title == null) none else GroupKind.NAMED, group, title)
    }
    return when (mode) {
        GroupMode.NONE -> listOf(ItemGroup("", GroupKind.ALL, items))
        GroupMode.CATEGORY -> groupedByCategory(items, order, category).named(GroupKind.NO_CATEGORY)
        GroupMode.TAG -> groupedByTag(items, eachTag, order) { item ->
            tags(item).filter { onlyTag == null || it.equals(onlyTag, ignoreCase = true) }
        }.named(GroupKind.NO_TAG)
        GroupMode.STORE -> groupedByStore(items, order, skipped, store)
    }
}
