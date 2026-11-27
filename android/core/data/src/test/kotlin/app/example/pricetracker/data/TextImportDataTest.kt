package app.example.pricetracker.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ImportTarget
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.TextImportRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.textimport.ImportDraft
import app.example.pricetracker.domain.textimport.TextImportParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TextImportDataTest {
    private lateinit var db: AppDatabase
    private lateinit var catalog: CatalogRepository
    private lateinit var lists: ListRepository
    private lateinit var importer: TextImportRepository

    @Before fun setUp() {
        val time = FakeTime()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        lists = ListRepository(db.lists(), time, db)
        importer = TextImportRepository(db, catalog, lists)
    }

    @After fun tearDown() = db.close()

    @Test fun importsNewProductsTagsThemAndFillsANewList() = runBlocking {
        val milkId = catalog.saveProduct(Product("", "Milk"))
        val draft = ImportDraft.build(TextImportParser.parse("milk\n2x Bread\n☑ Eggs"), catalog.observeProducts().first())
        val result = importer.import(draft.toPlan(), ImportTarget.NewList("Keep import"))
        assertEquals(1, result.created)
        assertEquals(1, result.matched)
        val products = catalog.observeProducts().first()
        assertEquals(setOf("Milk", "Bread"), products.map { it.name }.toSet())
        assertEquals(listOf("from-keep"), products.first { it.name == "Bread" }.tags)
        assertEquals(emptyList<String>(), products.first { it.id == milkId }.tags)
        val entries = lists.observeEntries(result.listId!!).first()
        assertEquals(2, entries.size)
        assertEquals(2, entries.first { it.item.productId != milkId }.item.quantity)
    }

    @Test fun noTargetOnlyCreatesProducts() = runBlocking {
        val draft = ImportDraft.build(TextImportParser.parse("Tea"), emptyList())
        val result = importer.import(draft.toPlan(), ImportTarget.None)
        assertEquals(null, result.listId)
        assertEquals(1, catalog.observeProducts().first().size)
    }
}
