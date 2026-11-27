package app.example.pricetracker

import app.example.pricetracker.ui.StoreRef
import app.example.pricetracker.ui.ItemGroup
import app.example.pricetracker.ui.GroupKind
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.ui.groupedBy
import app.example.pricetracker.ui.groupedByTag
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupingTest {
    private data class Item(val name: String, val tags: List<String>, val category: String? = null)

    private val milk = Item("milk", listOf("organic", "Kids"), "Dairy")
    private val oil = Item("oil", listOf("organic"))
    private val coffee = Item("coffee", emptyList())
    private val soap = Item("soap", listOf("  "))

    @Test fun anItemWithSeveralTagsIsListedUnderEach() {
        val groups = groupedByTag(listOf(milk, oil, coffee)) { it.tags }
        assertEquals(listOf("Kids", "organic", null), groups.map { it.first })
        assertEquals(listOf(listOf(milk), listOf(milk, oil), listOf(coffee)), groups.map { it.second })
    }

    @Test fun tagsSortIgnoringCaseAndBlankTagsCountAsNone() {
        val groups = groupedByTag(listOf(soap, milk)) { it.tags }
        assertEquals(listOf("Kids", "organic", null), groups.map { it.first })
        assertEquals(listOf(soap), groups.last().second)
    }

    @Test fun noUntaggedItemsMeansNoNullGroup() {
        assertEquals(listOf("organic"), groupedByTag(listOf(oil)) { it.tags }.map { it.first })
        assertEquals(emptyList<Any>(), groupedByTag(emptyList<Item>()) { it.tags })
    }

    @Test fun groupedByPicksTheGrouperForTheMode() {
        val items = listOf(milk, oil, coffee)
        assertEquals(listOf(ItemGroup("", GroupKind.ALL, items)), groupedBy(GroupMode.NONE, items, { it.category }, { it.tags }))
        assertEquals(listOf("Dairy", null), groupedBy(GroupMode.CATEGORY, items, { it.category }, { it.tags }).map { it.title })
        assertEquals(listOf("Kids", "organic", null), groupedBy(GroupMode.TAG, items, { it.category }, { it.tags }).map { it.title })
    }

    @Test fun aTagFilterLeavesOnlyThatTagsGroup() {
        val groups = groupedBy(GroupMode.TAG, listOf(milk, oil), { it.category }, { it.tags }, onlyTag = "organic")
        assertEquals(listOf("organic"), groups.map { it.title })
        assertEquals(listOf(milk, oil), groups.single().items)
    }

    @Test fun storeGroupsSortByNameWithNoPriceAndSkippedLast() {
        val stores = mapOf("milk" to StoreRef("2", "Álamo"), "oil" to StoreRef("1", "Zeta"), "soap" to StoreRef("3", "Zeta"))
        val groups = groupedBy(
            GroupMode.STORE, listOf(coffee, oil, soap, milk, oil.copy(name = "gone")), { it.category }, { it.tags },
            skipped = { it.name == "gone" }, store = { stores[it.name] },
        )
        // two stores with the same name stay apart
        assertEquals(listOf("2", "1", "3", null, null), groups.map { it.storeId })
        assertEquals(listOf(GroupKind.NAMED, GroupKind.NAMED, GroupKind.NAMED, GroupKind.NO_PRICE, GroupKind.SKIPPED), groups.map { it.kind })
        assertEquals(listOf(coffee), groups[3].items)
        assertEquals(groups.size, groups.map { it.key }.distinct().size)
    }

    @Test fun withEachTagOffAnItemIsListedOnceUnderItsFirstTag() {
        val groups = groupedByTag(listOf(milk, oil, coffee), eachTag = false) { it.tags }
        assertEquals(listOf("Kids", "organic", null), groups.map { it.first })
        assertEquals(listOf(listOf(milk), listOf(oil), listOf(coffee)), groups.map { it.second })
        assertEquals(3, groups.sumOf { it.second.size })
    }
}
