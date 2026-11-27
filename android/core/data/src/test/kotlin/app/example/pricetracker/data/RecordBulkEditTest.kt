package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceBulkEditor
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import app.example.pricetracker.domain.receipt.ProductRef
import app.example.pricetracker.domain.receipt.PlanLine
import app.example.pricetracker.domain.receipt.SavePlan
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Bulk actions on price records and purchases. */
@RunWith(RobolectricTestRunner::class)
class RecordBulkEditTest {
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private lateinit var purchases: PurchaseRepository
    private lateinit var bulk: PriceBulkEditor
    private val day = LocalDate.of(2026, 11, 10)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        purchases = PurchaseRepository(db, db.purchases(), db.aliases(), db.products(), catalog, prices, time)
        bulk = PriceBulkEditor(db, time)
    }

    @After fun tearDown() = db.close()

    private suspend fun store(name: String = "A") = catalog.saveStore(Store("", name))
    private suspend fun product(name: String = "Milk") = catalog.saveProduct(Product("", name))
    private suspend fun records() = prices.observeAll().first()
    private suspend fun trips() = purchases.observeAll().first()

    private suspend fun receipt(store: String, product: String, cents: Long = 100) = purchases.saveReceipt(
        SavePlan(store, day, "EUR", cents, listOf(PlanLine("LECHE", ProductRef.Existing(product), 1.0, cents, cents, cents, cents))),
    )

    private fun queued(): Set<Pair<String, String>> {
        val rows = mutableSetOf<Pair<String, String>>()
        db.openHelper.readableDatabase.query("SELECT tbl, rowId FROM sync_outbox").use { c ->
            while (c.moveToNext()) rows += c.getString(0) to c.getString(1)
        }
        return rows
    }

    private fun startSync() {
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO sync_state (id,enabled,applying,cursor) VALUES (1,1,0,0)")
        db.openHelper.writableDatabase.execSQL("DELETE FROM sync_outbox")
    }

    @Test fun pricesAreDeletedOnceAndQueuedForSync() = runBlocking {
        val s = store()
        val milk = product()
        val a = prices.add(milk, s, 100, "EUR", day)
        val b = prices.add(milk, s, 110, "EUR", day)
        val keep = prices.add(milk, s, 120, "EUR", day)
        startSync()
        time.now = 5_000

        assertEquals(2, bulk.delete(listOf(a, b, a, "unknown")))
        assertEquals(listOf(keep), records().map { it.id })
        assertEquals(5_000L, db.prices().get(a)!!.updatedAt)
        assertEquals(setOf("price" to a, "price" to b), queued())
        assertEquals(0, bulk.delete(listOf(a)))
    }

    @Test fun offerFlagIsSetAndClearedOnlyWhereItDiffers() = runBlocking {
        val s = store()
        val milk = product()
        val regular = prices.add(milk, s, 100, "EUR", day)
        val offer = prices.add(milk, s, 90, "EUR", day, isOffer = true, offerEnd = day.plusDays(5))

        assertEquals(1, bulk.setOffer(listOf(regular, offer), true))
        assertNull(db.prices().get(regular)!!.offerEnd)
        assertEquals(day.plusDays(5).toEpochDay(), db.prices().get(offer)!!.offerEnd)

        assertEquals(2, bulk.setOffer(listOf(regular, offer), false))
        assertTrue(records().none { it.isOffer || it.offerEnd != null })
    }

    @Test fun aNewDateNeverFollowsTheEndOfAnOffer() = runBlocking {
        val s = store()
        val milk = product()
        val short = prices.add(milk, s, 90, "EUR", day, isOffer = true, offerEnd = day.plusDays(1))
        val long = prices.add(milk, s, 80, "EUR", day, isOffer = true, offerEnd = day.plusDays(30))
        val there = prices.add(milk, s, 100, "EUR", day.plusDays(7))

        assertEquals(2, bulk.setDate(listOf(short, long, there), day.plusDays(7)))
        val byId = records().associateBy { it.id }
        assertTrue(byId.values.all { it.recordedOn == day.plusDays(7) })
        assertEquals(day.plusDays(7), byId.getValue(short).offerEnd)
        assertEquals(day.plusDays(30), byId.getValue(long).offerEnd)
    }

    @Test fun movingToAStoreReplacesTheRecordAndKeepsItsData() = runBlocking {
        val a = store("A")
        val b = store("B")
        val milk = product()
        val moved = prices.add(milk, a, 90, "EUR", day, isOffer = true, offerEnd = day.plusDays(2), packSize = 2.0, source = "receipt")
        db.prices().upsert(db.prices().get(moved)!!.copy(recordedBy = "Ann", deviceName = "Phone"))
        val there = prices.add(milk, b, 100, "EUR", day)
        val before = db.prices().get(moved)!!
        startSync()
        time.now = 7_000

        assertEquals(1, bulk.moveToStore(listOf(moved, there), b))
        assertNotNull(db.prices().get(moved)!!.deletedAt)
        val copy = db.prices().all().single { it.deletedAt == null && it.id != there }
        assertNotEquals(moved, copy.id)
        assertEquals(before.copy(id = copy.id, storeId = b, updatedAt = 7_000), copy)
        assertEquals(setOf("price" to moved, "price" to copy.id), queued())
    }

    @Test fun stillCorrectAppendsARecordDatedToday() = runBlocking {
        val s = store()
        val milk = product()
        val old = prices.add(milk, s, 90, "EUR", day.minusDays(100), isOffer = true, packSize = 2.0)

        assertEquals(1, bulk.confirmStillCorrect(listOf(old), day))
        val added = records().single { it.id != old }
        assertEquals(day, added.recordedOn)
        assertEquals(90L, added.cents)
        assertEquals("review", added.source)
        assertTrue(added.isOffer)
        assertEquals(2.0, added.packSize!!, 0.0)
        assertEquals(day.minusDays(100), records().single { it.id == old }.recordedOn)
    }

    @Test fun deletingPurchasesKeepsTheirPricesUnlessAsked() = runBlocking {
        val s = store()
        val milk = product()
        val a = receipt(s, milk, 100)
        val b = receipt(s, milk, 110)

        assertEquals(listOf(a), purchases.deleteAll(listOf(a, "unknown")))
        assertEquals(2, records().size)
        assertEquals(listOf(b), purchases.deleteAll(listOf(a, b), deletePrices = true))
        assertTrue(trips().isEmpty())
        assertEquals(listOf(100L), records().map { it.cents }) // only b's price went
        assertTrue(db.purchases().liveLines(b).isEmpty())
    }

    @Test fun aPriceARemainingPurchaseUsesSurvivesTheDelete() = runBlocking {
        val s = store()
        val milk = product()
        purchases.recordShoppingLine("a", s, "i1", milk, 1, 100, day, "EUR")
        purchases.recordShoppingLine("b", s, "i2", milk, 1, 100, day, "EUR")
        val record = prices.add(milk, s, 100, "EUR", day, source = "shopping")
        val (first, second) = trips().map { it.id }

        purchases.deleteAll(listOf(first), deletePrices = true)
        assertEquals(listOf(record), records().map { it.id })
        purchases.deleteAll(listOf(second), deletePrices = true)
        assertTrue(records().isEmpty())
    }

    @Test fun aPriceSharedOnlyByDeletedPurchasesGoesWithThem() = runBlocking {
        val s = store()
        val milk = product()
        purchases.recordShoppingLine("a", s, "i1", milk, 1, 100, day, "EUR")
        purchases.recordShoppingLine("b", s, "i2", milk, 1, 100, day, "EUR")
        prices.add(milk, s, 100, "EUR", day, source = "shopping")

        purchases.deleteAll(trips().map { it.id }, deletePrices = true)
        assertTrue(records().isEmpty())
    }

    @Test fun storeAndDateOfSeveralPurchasesMoveTheirPrices() = runBlocking {
        val a = store("A")
        val b = store("B")
        val milk = product()
        val first = receipt(a, milk, 100)
        val second = receipt(a, milk, 110)

        purchases.setStore(listOf(first, second, "unknown"), b)
        assertTrue(trips().all { it.storeId == b })
        assertEquals(listOf(b, b), records().map { it.storeId })

        purchases.setDate(listOf(first, second), day.minusDays(2))
        assertTrue(trips().all { it.date == day.minusDays(2) })
        assertEquals(listOf(day.minusDays(2), day.minusDays(2)), records().map { it.recordedOn })
        assertEquals(listOf(100L, 110L), trips().map { it.totalCents }.sorted())
        assertEquals(1, purchases.observeLines(first).first().size)
    }

    @Test fun onlyChangedPurchasesAreQueuedForSync() = runBlocking {
        val a = store("A")
        val b = store("B")
        val milk = product()
        val moving = receipt(a, milk, 100)
        val there = receipt(b, milk, 110)
        startSync()

        purchases.setStore(listOf(moving, there), b)
        assertEquals(listOf(moving), queued().filter { it.first == "purchase" }.map { it.second })
    }
}
