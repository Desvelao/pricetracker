package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.TagEntity
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.GroupMode
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.ProductBulkEditor
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.resolveListGroupMode
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BulkEditTest {
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var bulk: ProductBulkEditor
    private lateinit var lists: ListRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK) // seeds sync_state and the outbox triggers, as on a real install
            .allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        bulk = ProductBulkEditor(db, time)
        lists = ListRepository(db.lists(), time, db)
    }

    @After fun tearDown() = db.close()

    private suspend fun tagsOf(id: String) = catalog.observeProducts().first().first { it.id == id }.tags

    @Test fun duplicateLiveTagRowsShowOnceAndAreAllRemoved() = runBlocking {
        val a = catalog.saveProduct(Product("", "Milk", tags = listOf("dairy")))
        // A second device added the same tag offline: another live row with its own id.
        db.products().upsertTags(listOf(TagEntity("dup", a, "dairy", 5, 5, null)))
        assertEquals(listOf("dairy"), tagsOf(a))
        assertEquals(1, bulk.editTags(listOf(a), add = emptyList(), remove = listOf("dairy")))
        assertEquals(emptyList<String>(), tagsOf(a))
        assertTrue(db.products().tagsOf(a).all { it.deletedAt != null })
    }

    @Test fun tagsAreAddedRemovedNormalisedAndRevivedAcrossProducts() = runBlocking {
        val a = catalog.saveProduct(Product("", "Milk", tags = listOf("dairy")))
        val b = catalog.saveProduct(Product("", "Rice"))

        assertEquals(2, bulk.editTags(listOf(a, b), add = listOf(" Organic ", "organic", "bulk"), remove = emptyList()))
        assertEquals(listOf("bulk", "dairy", "organic"), tagsOf(a))
        assertEquals(listOf("bulk", "organic"), tagsOf(b))

        // Only product a has "dairy": b is untouched by the removal, and a's other tags stay.
        assertEquals(1, bulk.editTags(listOf(a, b), add = emptyList(), remove = listOf("DAIRY")))
        assertEquals(listOf("bulk", "organic"), tagsOf(a))
        assertEquals(listOf("bulk", "organic"), tagsOf(b))
        val rowsBefore = db.products().tagsOf(a).size

        // Adding a removed tag again revives its row instead of creating a new one.
        bulk.editTags(listOf(a), add = listOf("dairy"), remove = emptyList())
        assertEquals(listOf("bulk", "dairy", "organic"), tagsOf(a))
        assertEquals(rowsBefore, db.products().tagsOf(a).size)

        // Nothing to do changes nothing; a tag in both lists counts as added.
        assertEquals(0, bulk.editTags(listOf(a), emptyList(), emptyList()))
        assertEquals(0, bulk.editTags(emptyList(), listOf("x"), emptyList()))
        bulk.editTags(listOf(b), add = listOf("fresh"), remove = listOf("fresh"))
        assertEquals(listOf("bulk", "fresh", "organic"), tagsOf(b))
    }

    @Test fun categoryIsSetAndCleared() = runBlocking {
        val a = catalog.saveProduct(Product("", "Milk", category = "Dairy"))
        val b = catalog.saveProduct(Product("", "Rice"))
        assertEquals(2, bulk.setCategory(listOf(a, b), "  Pantry "))
        assertEquals(listOf("Pantry", "Pantry"), catalog.observeProducts().first().map { it.category })
        bulk.setCategory(listOf(a, b), "  ")
        assertEquals(listOf(null, null), catalog.observeProducts().first().map { it.category })
    }

    @Test fun deleteHidesProductsAndCountsTheirPriceRecords() = runBlocking {
        val prices = PriceRepository(db.prices(), time)
        val store = catalog.saveStore(Store("", "A"))
        val a = catalog.saveProduct(Product("", "Milk"))
        val b = catalog.saveProduct(Product("", "Rice"))
        val keep = catalog.saveProduct(Product("", "Tea"))
        prices.add(a, store, 100, "EUR", LocalDate.of(2026, 11, 1))
        prices.add(a, store, 110, "EUR", LocalDate.of(2026, 11, 2))
        prices.add(b, store, 200, "EUR", LocalDate.of(2026, 11, 2))
        prices.add(keep, store, 300, "EUR", LocalDate.of(2026, 11, 2))

        assertEquals(3, bulk.affectedRecords(listOf(a, b)))
        assertEquals(2, bulk.delete(listOf(a, b, "does-not-exist")))
        assertEquals(listOf(keep), catalog.observeProducts().first().map { it.id })
        assertEquals(0, bulk.delete(listOf(a))) // already deleted
        // Soft delete: the rows are still there.
        assertTrue(db.products().get(a)!!.deletedAt != null)
    }

    @Test fun bulkEditsBumpUpdatedAtAndAreQueuedForSync() = runBlocking {
        val a = catalog.saveProduct(Product("", "Milk"))
        val b = catalog.saveProduct(Product("", "Rice"))
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO sync_state (id,enabled,applying,cursor) VALUES (1,1,0,0)")
        db.openHelper.writableDatabase.execSQL("DELETE FROM sync_outbox")

        time.now = 5_000
        bulk.setCategory(listOf(a, b), "Pantry")
        bulk.editTags(listOf(a), add = listOf("bulk"), remove = emptyList())
        bulk.delete(listOf(b))

        assertEquals(5_000L, db.products().get(a)!!.updatedAt)
        assertEquals(5_000L, db.products().get(b)!!.updatedAt)
        assertEquals(5_000L, db.products().tagsOf(a).single().updatedAt)
        val queued = mutableSetOf<Pair<String, String>>()
        db.openHelper.readableDatabase.query("SELECT tbl, rowId FROM sync_outbox").use { c ->
            while (c.moveToNext()) queued += c.getString(0) to c.getString(1)
        }
        assertTrue(queued.contains("product" to a)); assertTrue(queued.contains("product" to b))
        assertTrue(queued.any { it.first == "tag" })
    }

    @Test fun listItemsAreSkippedIncludedAndRemovedInBulk() = runBlocking {
        val p1 = catalog.saveProduct(Product("", "Milk"))
        val p2 = catalog.saveProduct(Product("", "Rice"))
        val p3 = catalog.saveProduct(Product("", "Tea"))
        val list = lists.create("Weekly")
        listOf(p1, p2, p3).forEach { lists.addItem(list, it) }
        val ids = lists.observeEntries(list).first().map { it.id }
        lists.setTicked(ids[0], true)

        time.now = 7_000
        lists.setDisabled(ids.take(2), true)
        var entries = lists.observeEntries(list).first()
        assertEquals(listOf(true, true, false), entries.map { it.disabled })
        assertEquals(listOf(false, false, false), entries.map { it.ticked }) // skipping unticks
        assertEquals(7_000L, db.lists().getItem(ids[0])!!.updatedAt)
        assertEquals(1_000L, db.lists().getItem(ids[2])!!.updatedAt) // untouched

        lists.setDisabled(ids.take(2), false)
        assertEquals(listOf(false, false, false), lists.observeEntries(list).first().map { it.disabled })

        lists.removeItems(listOf(ids[1], ids[2]))
        entries = lists.observeEntries(list).first()
        assertEquals(listOf(ids[0]), entries.map { it.id })
        assertTrue(db.lists().getItem(ids[1])!!.deletedAt != null)
        lists.removeItems(emptyList()) // no-op
    }

    @Test fun addItemsAddsManyAndMergesDuplicates() = runBlocking {
        val p1 = catalog.saveProduct(Product("", "Milk"))
        val p2 = catalog.saveProduct(Product("", "Rice"))
        val p3 = catalog.saveProduct(Product("", "Tea"))
        val list = lists.create("Weekly")
        lists.addItem(list, p1)

        time.now = 8_000
        lists.addItems(list, listOf(p1, p2, p3, p3)) // p3 twice in the input counts once
        val byProduct = lists.observeEntries(list).first().associateBy { it.item.productId }
        assertEquals(3, byProduct.size)
        assertEquals(2, byProduct[p1]!!.item.quantity)
        assertEquals(1, byProduct[p2]!!.item.quantity)
        assertEquals(1, byProduct[p3]!!.item.quantity)
        assertEquals(8_000L, db.lists().getItem(byProduct[p1]!!.id)!!.updatedAt)
        lists.addItems(list, emptyList()) // no-op
        assertEquals(3, lists.observeEntries(list).first().size)
    }

    @Test fun groupModeFallsBackToTheOldSwitch() {
        assertEquals(GroupMode.NONE, resolveListGroupMode(null, null))
        assertEquals(GroupMode.CATEGORY, resolveListGroupMode(null, true))
        assertEquals(GroupMode.NONE, resolveListGroupMode(null, false))
        assertEquals(GroupMode.TAG, resolveListGroupMode("TAG", true)) // the new setting wins
        assertEquals(GroupMode.NONE, resolveListGroupMode("NONE", true))
        assertEquals(GroupMode.CATEGORY, resolveListGroupMode("bogus", true)) // unknown counts as unset
    }
}
