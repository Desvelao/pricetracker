package app.example.pricetracker

import app.example.pricetracker.domain.PurchaseSummary
import app.example.pricetracker.domain.PurchaseLineSummary
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.data.repo.ListInfo
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.ListResult
import app.example.pricetracker.data.repo.ListEntry
import app.example.pricetracker.domain.ListItem
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchFiltersTest {
    private fun result(total: Long) = ListResult(
        lines = emptyList(), bestSplitCents = total, bestSplitStoreCount = 1, bestSplitStale = false, storeTotals = emptyList(),
        cheapestSingleStore = null, savingCents = null, unpricedProductIds = emptyList(),
    )
    private fun list(name: String, items: Int, total: Long) = ListRow(ListInfo(name, name, items), result(total))

    private val lists = listOf(list("Weekly shop", 3, 1949), list("Barbecue", 8, 4210), list("Big shop", 12, 6340))

    @Test fun listSearchMatchesNameIgnoringCase() {
        assertEquals(listOf("Big shop", "Weekly shop"), filterLists(lists, ListsFilters("SHOP")).map { it.info.name })
        assertEquals(3, filterLists(lists, ListsFilters("  ")).size)
        assertEquals(0, filterLists(lists, ListsFilters("zzz")).size)
    }

    @Test fun listSorts() {
        assertEquals(listOf("Barbecue", "Big shop", "Weekly shop"), filterLists(lists, ListsFilters(sort = ListSort.NAME)).map { it.info.name })
        assertEquals(listOf("Big shop", "Barbecue", "Weekly shop"), filterLists(lists, ListsFilters(sort = ListSort.TOTAL)).map { it.info.name })
        assertEquals(listOf("Big shop", "Barbecue", "Weekly shop"), filterLists(lists, ListsFilters(sort = ListSort.ITEMS)).map { it.info.name })
    }

    @Test fun newestKeepsTheGivenOrderAndAccentsSortWithTheirLetter() {
        assertEquals(lists, filterLists(lists, ListsFilters(sort = ListSort.NEWEST)))
        val accented = listOf(list("Zoo", 1, 1), list("Árbol", 1, 1), list("bar", 1, 1))
        assertEquals(listOf("Árbol", "bar", "Zoo"), filterLists(accented, ListsFilters()).map { it.info.name })
        assertEquals(listOf("Árbol"), filterLists(accented, ListsFilters("arbol")).map { it.info.name })
    }

    private fun row(name: String, cents: Long?, unitCents: Long? = null, unit: String = "kg", trend: Int? = null, offer: Boolean = false, stale: Boolean = false) = ProductRow(
        Product(name, name), cents?.let { CurrentPrice("s", it, d0, offer, stale, "r$name") }, cents?.let { "Store" }, trend,
        unitCents?.let { PriceResolver.UnitPrice(it, unit) },
    )
    private val d0 = LocalDate.of(2026, 11, 19)
    private val priced = listOf(
        row("Apple", 300, 600, trend = -5), row("Beer", 100, 200, unit = "L", offer = true), row("Cheese", 200, 400, trend = 10, stale = true), row("Dill", null),
    )

    private fun names(f: ProductsFilters) = filterProducts(priced, f).map { it.product.name }

    @Test fun productSorts() {
        assertEquals(listOf("Apple", "Beer", "Cheese", "Dill"), names(ProductsFilters()))
        assertEquals(listOf("Beer", "Cheese", "Apple", "Dill"), names(ProductsFilters(sort = ProductSort.CHEAPEST)))
        // litres before kilos: unlike units are never ranked against each other; no unit price last
        assertEquals(listOf("Beer", "Cheese", "Apple", "Dill"), names(ProductsFilters(sort = ProductSort.UNIT_PRICE)))
        assertEquals(listOf("Cheese", "Apple", "Beer", "Dill"), names(ProductsFilters(sort = ProductSort.PRICE_RISE)))
        assertEquals(listOf("Apple", "Beer", "Cheese", "Dill"), names(ProductsFilters(sort = ProductSort.RECENT)))
    }

    @Test fun productPriceStatusAndStoreFilters() {
        assertEquals(listOf("Cheese"), names(ProductsFilters(price = PriceStatus.STALE)))
        assertEquals(listOf("Beer"), names(ProductsFilters(price = PriceStatus.OFFER)))
        assertEquals(listOf("Dill"), names(ProductsFilters(price = PriceStatus.NONE)))
        assertEquals(listOf("Apple", "Beer", "Cheese"), names(ProductsFilters(storeFilter = "s")))
        assertEquals(listOf("Dill"), names(ProductsFilters(storeFilter = "s", price = PriceStatus.NONE)))
    }

    @Test fun purchaseStoreFilterAndSort() {
        fun p(id: String, store: String, cents: Long) = PurchaseSummary(id, store, d0, cents, "receipt")
        val all = listOf(p("1", "a", 100), p("2", "b", 300), p("3", "a", 200))
        assertEquals(listOf("1", "3"), filterPurchases(all, "a", PurchaseSort.DATE).map { it.id })
        assertEquals(listOf("2", "3", "1"), filterPurchases(all, null, PurchaseSort.AMOUNT).map { it.id })
    }

    private fun line(i: Int, label: String, cents: Long, product: Product?) =
        PurchaseLineRow(i, PurchaseLineSummary("l$i", product?.id, label, 1.0, cents, cents), product)
    private val receipt = listOf(
        line(0, "LECHE ENT 1L", 120, Product("milk", "Milk", brand = "Farm", category = "Dairy", tags = listOf("breakfast"))),
        line(1, "PAN BARRA", 90, Product("bread", "Bread", category = "Bakery", tags = listOf("breakfast"))),
        line(2, "BOLSA", 10, null),
        line(3, "AGUACATE", 250, Product("avocado", "Ávocado", category = "Fruit")),
    )
    private fun lineIds(f: PurchaseLineFilters = PurchaseLineFilters(), sort: PurchaseLineSort = PurchaseLineSort.NAME) =
        filterPurchaseLines(receipt, f, sort).map { it.index }

    @Test fun purchaseLinesSortByNameByDefaultAndKeepTheirIndex() {
        // Product name, else the printed text; accents sort with their letter.
        assertEquals(listOf(3, 2, 1, 0), lineIds())
        assertEquals(listOf(3, 0, 1, 2), lineIds(sort = PurchaseLineSort.AMOUNT))
        assertEquals(listOf(0, 1, 2, 3), lineIds(sort = PurchaseLineSort.RECEIPT))
    }

    @Test fun purchaseLinesSearchAndFilters() {
        assertEquals(listOf(0), lineIds(PurchaseLineFilters("leche")))
        assertEquals(listOf(0), lineIds(PurchaseLineFilters("farm")))
        assertEquals(listOf(2), lineIds(PurchaseLineFilters("bolsa")))
        assertEquals(listOf(3), lineIds(PurchaseLineFilters("avocado")))
        assertEquals(listOf(1, 0), lineIds(PurchaseLineFilters(tag = "breakfast")))
        // A line without a product never matches a category.
        assertEquals(listOf(1), lineIds(PurchaseLineFilters(category = "Bakery")))
        assertEquals(true, PurchaseLineFilters(tag = "x").isActive)
        assertEquals(false, PurchaseLineFilters().isActive)
    }

    private val d = LocalDate.of(2026, 11, 19)
    private val stores = listOf(
        StoreRow(Store("a", "Store A"), 24, d.minusDays(3), false, setOf("Dairy", "Pantry")),
        StoreRow(Store("b", "Store B"), 18, d.minusDays(12), false),
        StoreRow(Store("c", "Store C"), 9, d.minusDays(81), true, setOf("Pantry")),
        StoreRow(Store("d", "Corner D"), 4, null, false),
    )

    @Test fun storeSearchAndStaleFilter() {
        assertEquals(listOf("Corner D"), filterStores(stores, StoresFilters("corner")).map { it.store.name })
        assertEquals(listOf("Store C"), filterStores(stores, StoresFilters(staleOnly = true)).map { it.store.name })
        assertEquals(emptyList<String>(), filterStores(stores, StoresFilters("corner", staleOnly = true)).map { it.store.name })
    }

    @Test fun storeCategoryFilter() {
        assertEquals(listOf("Store A"), filterStores(stores, StoresFilters(category = "Dairy")).map { it.store.name })
        assertEquals(listOf("Store A", "Store C"), filterStores(stores, StoresFilters(category = "Pantry")).map { it.store.name })
        assertEquals(listOf("Store C"), filterStores(stores, StoresFilters(category = "Pantry", staleOnly = true)).map { it.store.name })
    }

    @Test fun storeSorts() {
        assertEquals(listOf("Store A", "Store B", "Store C", "Corner D"), filterStores(stores, StoresFilters(sort = StoreSort.MOST_PRODUCTS)).map { it.store.name })
        // never-updated first, then oldest
        assertEquals(listOf("Corner D", "Store C", "Store B", "Store A"), filterStores(stores, StoresFilters(sort = StoreSort.OLDEST_UPDATE)).map { it.store.name })
        assertEquals(listOf("Corner D", "Store A", "Store B", "Store C"), filterStores(stores, StoresFilters(sort = StoreSort.NAME)).map { it.store.name })
    }

    private fun cur(cents: Long) = CurrentPrice("s", cents, d, false, false, "r")
    private val products = listOf(
        StoreProductRow(Product("milk", "Whole milk", brand = "Acme", category = "Dairy", tags = listOf("daily"), barcodes = listOf("84100")), cur(89), 89),
        StoreProductRow(Product("oil", "Olive oil", category = "Pantry", tags = listOf("bulk")), cur(920), 795),
        StoreProductRow(Product("rice", "Rice"), cur(150), 120),
    )

    @Test fun storeProductSearchMatchesNameBrandAndBarcode() {
        fun ids(f: StoreDetailFilters) = filterStoreProducts(products, f).map { it.product.id }
        assertEquals(listOf("oil"), ids(StoreDetailFilters("olive")))
        assertEquals(listOf("milk"), ids(StoreDetailFilters("acme")))
        assertEquals(listOf("milk"), ids(StoreDetailFilters("8410")))
    }

    @Test fun storeProductFilters() {
        fun ids(f: StoreDetailFilters) = filterStoreProducts(products, f).map { it.product.id }
        assertEquals(listOf("milk"), ids(StoreDetailFilters(cheapestOnly = true)))
        assertEquals(listOf("oil"), ids(StoreDetailFilters(tag = "bulk")))
        assertEquals(listOf("milk"), ids(StoreDetailFilters(category = "Dairy")))
        assertEquals(emptyList<String>(), ids(StoreDetailFilters(cheapestOnly = true, tag = "bulk")))
    }

    @Test fun storeProductFavouritePriceStatusAndNewSorts() {
        val rows = listOf(
            StoreProductRow(Product("a", "A", packSize = 2.0, packUnit = "kg", favourite = true), CurrentPrice("s", 400, d.minusDays(2), false, false, "1"), 400),
            StoreProductRow(Product("b", "B", packSize = 1.0, packUnit = "kg"), CurrentPrice("s", 300, d, true, false, "2"), 300),
            StoreProductRow(Product("c", "C"), CurrentPrice("s", 100, d.minusDays(90), false, true, "3"), 100),
        )
        fun ids(f: StoreDetailFilters) = filterStoreProducts(rows, f).map { it.product.id }
        assertEquals(listOf("a"), ids(StoreDetailFilters(favouritesOnly = true)))
        assertEquals(listOf("b"), ids(StoreDetailFilters(price = PriceStatus.OFFER)))
        assertEquals(listOf("c"), ids(StoreDetailFilters(price = PriceStatus.STALE)))
        assertEquals(listOf("a", "b", "c"), ids(StoreDetailFilters(sort = StoreProductSort.UNIT_PRICE)))
        assertEquals(listOf("b", "a", "c"), ids(StoreDetailFilters(sort = StoreProductSort.RECENT)))
    }

    @Test fun storeProductSorts() {
        fun ids(s: StoreProductSort) = filterStoreProducts(products, StoreDetailFilters(sort = s)).map { it.product.id }
        assertEquals(listOf("oil", "rice", "milk"), ids(StoreProductSort.NAME))
        assertEquals(listOf("milk", "rice", "oil"), ids(StoreProductSort.PRICE))
        assertEquals(listOf("oil", "rice", "milk"), ids(StoreProductSort.PRICE_GAP))
    }

    @Test fun shoppingSearchMatchesNameBrandAndBarcodeAndKeepsOrder() {
        val products = listOf(
            Product("a", "Leche entera", brand = "Pascual"), Product("b", "Pan"), Product("c", "Yogur"),
        ).associateBy { it.id }
        val entries = listOf("c", "a", "b").map { ListEntry("e$it", ListItem(it, 1), ticked = false) }
        assertEquals(entries, filterShoppingEntries(entries, "  ", products))
        assertEquals(listOf("ea"), filterShoppingEntries(entries, "LECHE", products).map { it.id })
        assertEquals(listOf("ea"), filterShoppingEntries(entries, "pascual", products).map { it.id })
        assertEquals(listOf("ea", "eb"), filterShoppingEntries(entries, "pa", products).map { it.id }) // Pascual, Pan: list order kept
        assertEquals(emptyList<String>(), filterShoppingEntries(entries, "zzz", products).map { it.id })
    }
}
