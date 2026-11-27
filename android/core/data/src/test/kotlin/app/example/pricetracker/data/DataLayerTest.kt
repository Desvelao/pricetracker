package app.example.pricetracker.data

import app.example.pricetracker.data.repo.active
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.backup.BackupException
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class FakeTime(var now: Long = 1_000, var day: LocalDate = LocalDate.of(2026, 11, 14)) : TimeSource {
    private var n = 0
    private var floor = 0L
    override fun nowMillis() = maxOf(now, floor + 1)
    override fun observe(updatedAt: Long) { floor = maxOf(floor, updatedAt) }
    override fun today() = day
    override fun newId() = "id-${n++}"
}

@RunWith(RobolectricTestRunner::class)
class DataLayerTest {
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private lateinit var lists: ListRepository
    private lateinit var backup: BackupRepository

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        lists = ListRepository(db.lists(), time, db)
        backup = BackupRepository(db, PhotoStore(ApplicationProvider.getApplicationContext(), db.products(), time), ReceiptImageStore(ApplicationProvider.getApplicationContext(), db.purchases(), time), time)
    }

    @After fun tearDown() = db.close()

    private suspend fun seed(): Pair<String, String> {
        val p = catalog.saveProduct(Product("", "Milk", packSize = 1.0, packUnit = "L"))
        val s = catalog.saveStore(Store("", "Store A"))
        return p to s
    }

    @Test fun weighedProductAndListAmountRoundTripThroughBackup() = runBlocking {
        val tom = catalog.saveProduct(Product("", "Tomatoes", packSize = 1.0, packUnit = "kg", pricedPerUnit = true))
        val milk = catalog.saveProduct(Product("", "Milk"))
        val list = lists.create("Weekly")
        lists.addItem(list, tom)
        lists.addItem(list, milk)
        lists.addItem(list, tom) // adding a weighed item again changes nothing
        val entries = lists.observeEntries(list).first().associateBy { it.item.productId }
        assertEquals(1.0, entries.getValue(tom).item.amount!!, 0.0) // starts at one kg
        assertEquals(null, entries.getValue(milk).item.amount)
        lists.setAmount(entries.getValue(tom).id, 1.5)
        val parsed = backup.parse(backup.export("EUR"))
        db.clearAllTables()
        backup.importReplace(parsed)
        assertEquals(true, catalog.observeProducts().first().first { it.id == tom }.pricedPerUnit)
        assertEquals(1.5, lists.observeEntries(list).first().first { it.item.productId == tom }.item.amount!!, 0.0)
    }

    @Test fun anyUnitCanBePricedPerUnitAndSurvivesBackup() = runBlocking {
        val ribbon = catalog.saveProduct(Product("", "Ribbon", packSize = 1.0, packUnit = "m", pricedPerUnit = true))
        val store = catalog.saveStore(Store("", "Craft shop"))
        prices.add(ribbon, store, 120, "EUR", LocalDate.of(2026, 11, 1)) // 1.20 per metre
        val list = lists.create("Project")
        lists.addItem(list, ribbon)
        val item = lists.observeEntries(list).first().single()
        lists.setAmount(item.id, 2.5)
        val entry = lists.observeEntries(list).first().single().item
        assertEquals(300L, entry.costOf(120)) // 2.5 m x 1.20
        val parsed = backup.parse(backup.export("EUR"))
        db.clearAllTables()
        backup.importReplace(parsed)
        val back = catalog.observeProducts().first().single()
        assertEquals("m", back.packUnit)
        assertEquals(true, back.pricedPerUnit)
        assertEquals(2.5, lists.observeEntries(list).first().single().item.amount!!, 0.0)
    }

    @Test fun newPriceNeverOverwritesOldOne() = runBlocking {
        val (p, s) = seed()
        prices.add(p, s, 100, "EUR", LocalDate.of(2026, 11, 1))
        time.now += 10
        prices.add(p, s, 90, "EUR", LocalDate.of(2026, 11, 10))
        assertEquals(listOf(90L, 100L), prices.observeAll().first().map { it.cents })
    }

    @Test fun deletingStoreHidesItsRecordsAndCountsThem() = runBlocking {
        val (p, s) = seed()
        prices.add(p, s, 100, "EUR", LocalDate.of(2026, 11, 1))
        prices.add(p, s, 95, "EUR", LocalDate.of(2026, 11, 2))
        assertEquals(2, catalog.recordsAffectedByStore(s))
        catalog.deleteStore(s)
        assertTrue(prices.observeAll().first().isEmpty())
        assertTrue(catalog.observeStores().first().isEmpty())
        assertEquals(1, db.stores().all().size) // soft delete keeps the row
    }

    @Test fun correctEditsOneRecord() = runBlocking {
        val (p, s) = seed()
        val id = prices.add(p, s, 100, "EUR", LocalDate.of(2026, 11, 1))
        prices.correct(id, 110, LocalDate.of(2026, 11, 1), false, null)
        assertEquals(110L, prices.observeAll().first().single().cents)
    }

    @Test fun disablingAnItemUnticksItKeepsItOnTheListAndDuplicateKeepsIt() = runBlocking {
        val (p, _) = seed()
        val l = lists.create("Weekly")
        lists.addItem(l, p, 2)
        val id = lists.observeEntries(l).first().single().id
        lists.setTicked(id, true)
        lists.setDisabled(id, true)
        val e = lists.observeEntries(l).first().single()
        assertTrue(e.disabled); assertFalse(e.ticked)
        assertTrue(lists.observeEntries(l).first().active().isEmpty())
        assertTrue(lists.observeEntries(lists.duplicate(l)!!).first().single().disabled)
        lists.setDisabled(id, false)
        assertFalse(lists.observeEntries(l).first().single().disabled)
    }

    @Test fun listAddItemMergesQuantityAndDuplicateResetsTicks() = runBlocking {
        val (p, _) = seed()
        val l = lists.create("Weekly")
        lists.addItem(l, p, 2)
        lists.addItem(l, p, 3)
        val entry = lists.observeEntries(l).first().single()
        assertEquals(5, entry.item.quantity)
        lists.setTicked(entry.id, true)
        val copy = lists.duplicate(l)!!
        val copied = lists.observeEntries(copy).first().single()
        assertEquals(5, copied.item.quantity)
        assertEquals(false, copied.ticked)
        lists.setQuantity(entry.id, 0)
        assertTrue(lists.observeEntries(l).first().isEmpty())
        assertEquals("Weekly (copia)", lists.observeList(lists.duplicate(l, "copia")!!).first()!!.name)
    }

    @Test fun exportThenReplaceRoundTrips() = runBlocking {
        val (p, s) = seed()
        prices.add(p, s, 100, "EUR", LocalDate.of(2026, 11, 1))
        val text = backup.export("EUR")
        db.clearAllTables()
        backup.importReplace(backup.parse(text))
        assertEquals(1, catalog.observeProducts().first().size)
        assertEquals(100L, prices.observeAll().first().single().cents)
    }

    @Test fun mergeKeepsNewerRowAndAddsNewRecords() = runBlocking {
        val (p, s) = seed()
        prices.add(p, s, 100, "EUR", LocalDate.of(2026, 11, 1))
        val other = backup.parse(backup.export("EUR"))
        // This phone later renames the product and adds a price; the other file adds a different price.
        time.now += 100
        catalog.saveProduct(Product(p, "Whole milk"))
        prices.add(p, s, 90, "EUR", LocalDate.of(2026, 11, 5))
        val older = other.copy(prices = other.prices + other.prices.first().copy(id = "from-other", cents = 95))
        backup.importMerge(older)
        assertEquals("Whole milk", catalog.observeProducts().first().single().name)
        assertEquals(setOf(100L, 90L, 95L), prices.observeAll().first().map { it.cents }.toSet())
    }

    @Test fun mergeDeleteBeatsOlderEdit() = runBlocking {
        val (p, _) = seed()
        val file = backup.parse(backup.export("EUR"))
        time.now += 100
        catalog.deleteProduct(p)
        backup.importMerge(file)
        assertTrue(catalog.observeProducts().first().isEmpty())
    }

    @Test fun mergeDeleteWinsWhenTimestampsAreEqual() = runBlocking {
        val (p, _) = seed()
        val live = backup.parse(backup.export("EUR"))
        // The same row, deleted at exactly the same millisecond on another device.
        val deleted = live.copy(products = live.products.map { it.copy(deletedAt = it.updatedAt) })
        backup.importMerge(deleted)
        assertTrue(catalog.observeProducts().first().none { it.id == p })
        // And a live file row does not revive a local delete with an equal timestamp.
        backup.importMerge(live)
        assertTrue(catalog.observeProducts().first().none { it.id == p })
    }

    @Test fun parseDropsRowsWithUnsafeIdsFutureTimesAndLongTexts() {
        val far = Long.MAX_VALUE
        val long = "x".repeat(5_000)
        val cleaned = backup.parse(
            """{"version":4,"products":[{"id":"p","name":"$long","notes":"$long","createdAt":1,"updatedAt":1},
                                         {"id":"../evil","name":"A","createdAt":1,"updatedAt":1},
                                         {"id":"future","name":"A","createdAt":1,"updatedAt":$far},
                                         {"id":"zero","name":"A","createdAt":1,"updatedAt":0}],
               "stores":[{"id":"s","name":"S","createdAt":1,"updatedAt":1}],
               "prices":[{"id":"ok","productId":"p","storeId":"s","cents":5,"currency":"EUR","recordedOn":1,"createdAt":1,"updatedAt":1,"recordedBy":"$long"},
                         {"id":"cur","productId":"p","storeId":"s","cents":5,"currency":"EUROS","recordedOn":1,"createdAt":1,"updatedAt":1}],
               "purchases":[{"id":"u","storeId":"s","dateEpochDay":1,"totalCents":5,"createdAt":1,"updatedAt":1}],
               "purchaseLines":[{"id":"l","purchaseId":"u","label":"a","priceRecordId":"gone","createdAt":1,"updatedAt":1}]}""",
        )
        assertEquals(listOf("p"), cleaned.products.map { it.id })
        assertEquals(200, cleaned.products.single().name.length)
        assertEquals(200, cleaned.products.single().notes!!.length)
        assertEquals(listOf("ok"), cleaned.prices.map { it.id })
        assertEquals(200, cleaned.prices.single().recordedBy!!.length)
        assertEquals(null, cleaned.purchaseLines.single().priceRecordId)
    }

    @Test fun parseRejectsGarbageAndCleansDanglingRows() {
        try { backup.parse("not json"); fail() } catch (_: BackupException) {}
        try { backup.parse("""{"version":99}"""); fail() } catch (_: BackupException) {}
        val cleaned = backup.parse(
            """{"version":1,"products":[{"id":"p","name":"A","createdAt":1,"updatedAt":1}],
               "stores":[{"id":"s","name":"S","createdAt":1,"updatedAt":1}],
               "prices":[{"id":"ok","productId":"p","storeId":"s","cents":5,"currency":"EUR","recordedOn":1,"createdAt":1,"updatedAt":1},
                         {"id":"neg","productId":"p","storeId":"s","cents":-5,"currency":"EUR","recordedOn":1,"createdAt":1,"updatedAt":1},
                         {"id":"dangling","productId":"x","storeId":"s","cents":5,"currency":"EUR","recordedOn":1,"createdAt":1,"updatedAt":1}]}""",
        )
        assertEquals(listOf("ok"), cleaned.prices.map { it.id })
    }

    @Test fun parseDropsOutOfRangeDatesAndHugeAmounts() {
        val cleaned = backup.parse(
            """{"version":4,"products":[{"id":"p","name":"A","createdAt":1,"updatedAt":1}],
               "stores":[{"id":"s","name":"S","createdAt":1,"updatedAt":1}],
               "prices":[{"id":"ok","productId":"p","storeId":"s","cents":5,"currency":"EUR","recordedOn":20000,"createdAt":1,"updatedAt":1},
                         {"id":"day","productId":"p","storeId":"s","cents":5,"currency":"EUR","recordedOn":9223372036854775807,"createdAt":1,"updatedAt":1},
                         {"id":"end","productId":"p","storeId":"s","cents":5,"currency":"EUR","recordedOn":1,"offerEnd":-9223372036854775808,"createdAt":1,"updatedAt":1},
                         {"id":"big","productId":"p","storeId":"s","cents":9223372036854775807,"currency":"EUR","recordedOn":1,"createdAt":1,"updatedAt":1}],
               "purchases":[{"id":"u1","storeId":"s","dateEpochDay":99999999999,"totalCents":5,"createdAt":1,"updatedAt":1},
                            {"id":"u2","storeId":"s","dateEpochDay":20000,"totalCents":5,"createdAt":1,"updatedAt":1}]}""",
        )
        assertEquals(listOf("ok"), cleaned.prices.map { it.id })
        assertEquals(listOf("u2"), cleaned.purchases.map { it.id })
    }
}
