package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.AfterTrip
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AfterTripTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var lists: ListRepository
    private lateinit var purchases: PurchaseRepository
    private lateinit var backup: BackupRepository
    private lateinit var sync: SyncRepository

    private fun database() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()

    @Before fun setUp() {
        db = database()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        lists = ListRepository(db.lists(), time, db)
        purchases = PurchaseRepository(db, db.purchases(), db.aliases(), db.products(), catalog, PriceRepository(db.prices(), time), time)
        backup = BackupRepository(db, PhotoStore(context, db.products(), time), ReceiptImageStore(context, db.purchases(), time), time)
        sync = SyncRepository(db, time)
    }

    @After fun tearDown() = db.close()

    /** A list with a bought, an unbought and a skipped item. */
    private inner class Trip(val list: String, val store: String, val bought: String, val unbought: String, val skipped: String)

    private suspend fun trip(mode: AfterTrip = AfterTrip.SKIP): Trip {
        val store = catalog.saveStore(Store("", "Shop"))
        val list = lists.create("Weekly", mode)
        val ids = listOf("Milk", "Bread", "Rice").map { name ->
            val p = catalog.saveProduct(Product("", name))
            lists.addItem(list, p)
            lists.observeEntries(list).first().first { it.item.productId == p }.id
        }
        lists.setDisabled(ids[2], true)
        buy(list, store, ids[0], LocalDate.of(2026, 11, 14))
        return Trip(list, store, ids[0], ids[1], ids[2])
    }

    private suspend fun buy(list: String, store: String, itemId: String, day: LocalDate) {
        val item = db.lists().getItem(itemId)!!
        lists.setTicked(itemId, true)
        purchases.recordShoppingLine(list, store, itemId, item.productId, 1, 100, day, "EUR")
    }

    private suspend fun livePurchaseTotals() = db.purchases().allPurchases().filter { it.deletedAt == null }.map { it.totalCents }

    private suspend fun completeAndCheckOthers(mode: AfterTrip): Trip {
        val t = trip()
        val before = listOf(t.unbought, t.skipped).map { db.lists().getItem(it) }
        time.now = 5_000
        lists.completeTrip(t.list, mode)
        assertEquals(before, listOf(t.unbought, t.skipped).map { db.lists().getItem(it) })
        assertEquals(listOf(100L), livePurchaseTotals())
        assertNull(db.purchases().allLines().single().sourceRef)
        assertEquals(5_000, db.purchases().allLines().single().updatedAt)
        assertEquals(5_000, db.lists().getItem(t.bought)!!.updatedAt)
        return t
    }

    @Test fun recurrentListUnticksBoughtItems() = runBlocking {
        val t = completeAndCheckOthers(AfterTrip.KEEP)
        val row = db.lists().getItem(t.bought)!!
        assertEquals(listOf(false, false, null), listOf(row.ticked, row.disabled, row.deletedAt))
    }

    @Test fun skipModeSkipsBoughtItems() = runBlocking {
        val t = completeAndCheckOthers(AfterTrip.SKIP)
        val row = db.lists().getItem(t.bought)!!
        assertEquals(listOf(false, true, null), listOf(row.ticked, row.disabled, row.deletedAt))
    }

    @Test fun deleteModeRemovesBoughtItems() = runBlocking {
        val t = completeAndCheckOthers(AfterTrip.DELETE)
        assertEquals(5_000L, db.lists().getItem(t.bought)!!.deletedAt)
        assertEquals(setOf(t.unbought, t.skipped), lists.observeEntries(t.list).first().map { it.id }.toSet())
    }

    @Test fun buyingAKeptItemAgainLeavesEarlierSpendingAlone() = runBlocking {
        val t = trip(AfterTrip.KEEP)
        lists.completeTrip(t.list, AfterTrip.KEEP)
        // A second trip the same day, then one a week later.
        time.now = 10_000
        buy(t.list, t.store, t.bought, LocalDate.of(2026, 11, 14))
        assertEquals(listOf(200L), livePurchaseTotals())
        lists.completeTrip(t.list, AfterTrip.KEEP)
        time.now = 20_000
        buy(t.list, t.store, t.bought, LocalDate.of(2026, 11, 21))
        // Unticking only takes back the current trip's line.
        assertEquals(listOf(100L, 200L), livePurchaseTotals().sorted())
        purchases.removeShoppingLine(t.bought)
        assertEquals(listOf(200L), livePurchaseTotals())
    }

    @Test fun paidAmountsFollowTheTickedItemsOfOneList() = runBlocking {
        val t = trip()
        val other = trip() // another list's ticked item never shows
        suspend fun paid() = purchases.observeShoppingPaid(t.list).first()
        assertEquals(mapOf(t.bought to 100L), paid())

        val product = db.lists().getItem(t.unbought)!!.productId
        purchases.recordShoppingLine(t.list, t.store, t.unbought, product, 1, 1000, LocalDate.of(2026, 11, 15), "EUR", amount = 0.5, paidCents = 499)
        assertEquals(mapOf(t.bought to 100L, t.unbought to 499L), paid())
        purchases.updateShoppingQuantity(t.bought, 3.0)
        assertEquals(300L, paid()[t.bought])
        purchases.removeShoppingLine(t.unbought)
        assertEquals(mapOf(t.bought to 300L), paid())

        lists.completeTrip(t.list, AfterTrip.KEEP)
        assertEquals(emptyMap<String, Long>(), paid())
        assertEquals(mapOf(other.bought to 100L), purchases.observeShoppingPaid(other.list).first())
    }

    @Test fun addingASkippedProductIncludesItAgain() = runBlocking {
        val t = trip()
        val product = db.lists().getItem(t.skipped)!!.productId
        lists.addItem(t.list, product)
        assertEquals(false to 1, db.lists().getItem(t.skipped)!!.let { it.disabled to it.quantity })
        lists.setDisabled(t.skipped, true)
        lists.addItems(t.list, listOf(product))
        assertEquals(false to 1, db.lists().getItem(t.skipped)!!.let { it.disabled to it.quantity })
    }

    @Test fun listModeTakesPrecedenceOverTheSetting() = runBlocking {
        val id = lists.create("Weekly")
        val fresh = lists.observeList(id).first()!!
        assertNull(fresh.afterTripOverride)
        AfterTrip.entries.forEach { assertEquals(it, fresh.afterTrip(it)) }

        lists.setAfterTrip(id, AfterTrip.KEEP)
        assertEquals(AfterTrip.KEEP, lists.observeList(id).first()!!.afterTrip(AfterTrip.DELETE))

        lists.setAfterTrip(id, null)
        assertEquals(AfterTrip.DELETE, lists.observeList(id).first()!!.afterTrip(AfterTrip.DELETE))
    }

    @Test fun modeIsSetClearedCopiedAndQueuedForSync() = runBlocking {
        sync.enable()
        val list = lists.create("Weekly")
        while (true) sync.ack(sync.nextBatch(500, "u", "d")?.maxSeq ?: break)
        time.now = 5_000
        lists.setAfterTrip(list, AfterTrip.KEEP)
        val set = sync.nextBatch(500, "u", "d")!!
        val copy = lists.duplicate(list)!!
        assertEquals(AfterTrip.KEEP, lists.observeList(copy).first()!!.afterTripOverride)
        while (true) sync.ack(sync.nextBatch(500, "u", "d")?.maxSeq ?: break)
        time.now = 6_000
        lists.setAfterTrip(list, null)
        val cleared = sync.nextBatch(500, "u", "d")!!

        // Another phone applies both rows in turn.
        val other = database()
        try {
            val remote = SyncRepository(other, FakeTime())
            remote.apply(set.changes)
            assertEquals("KEEP", other.lists().allLists().single().afterTripOverride)
            remote.apply(cleared.changes)
            assertNull(other.lists().allLists().single().afterTripOverride)
        } finally {
            other.close()
        }
    }

    @Test fun modeRoundTripsThroughBackupAndOldOrUnknownValuesFollowTheSetting() = runBlocking {
        val keep = lists.create("Keep", AfterTrip.KEEP)
        val plain = lists.create("Plain")
        val parsed = backup.parse(backup.export("EUR"))
        db.clearAllTables()
        backup.importReplace(parsed)
        assertEquals(AfterTrip.KEEP, lists.observeList(keep).first()!!.afterTripOverride)
        assertNull(lists.observeList(plain).first()!!.afterTripOverride)

        // An older file has no override, whatever its legacy mode says.
        val old = """{"version":5,"lists":[{"id":"a","name":"Old","createdAt":1,"updatedAt":1,"afterTrip":"KEEP"},
            {"id":"b","name":"Odd","createdAt":1,"updatedAt":1,"afterTripOverride":"LATER"}]}"""
        backup.importMerge(backup.parse(old))
        listOf("a", "b").forEach { assertNull(lists.observeList(it).first()!!.afterTripOverride) }
    }
}
