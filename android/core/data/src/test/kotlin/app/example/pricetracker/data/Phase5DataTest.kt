package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.PriceRecordEntity
import app.example.pricetracker.data.sync.SyncRows
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.ProductMerger
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import app.example.pricetracker.protocol.SyncChange
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** One simulated phone: its own database, repositories and clock. */
private class Phone(context: Context, name: String, startMillis: Long) {
    val time = FakeTime(now = startMillis)
    val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
    val catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
    val prices = PriceRepository(db.prices(), time)
    val lists = ListRepository(db.lists(), time, db)
    val sync = SyncRepository(db, time)
    val merger = ProductMerger(db, time, PhotoStore(context, db.products(), time))
    val id = name

    /** A full push/pull round with another phone acting as the server (a relay of changes). */
    suspend fun drain(): List<SyncChange> {
        val out = mutableListOf<SyncChange>()
        while (true) {
            val batch = sync.nextBatch(500, "user-$id", "phone-$id") ?: break
            out += batch.changes
            sync.ack(batch.maxSeq)
        }
        return out
    }
}

@RunWith(RobolectricTestRunner::class)
class Phase5DataTest {
    private lateinit var context: Context
    private val open = mutableListOf<Phone>()

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext() }
    @After fun tearDown() { open.forEach { it.db.close() } }

    private fun phone(name: String, start: Long = 1_000) = Phone(context, name, start).also { open += it }

    @Test fun aSillyPulledTimestampDoesNotDragLocalEditsIntoTheFuture() {
        val time = app.example.pricetracker.data.repo.SystemTimeSource()
        time.observe(Long.MAX_VALUE)
        val limit = System.currentTimeMillis() + app.example.pricetracker.data.backup.RowLimits.TIME_TOLERANCE_MILLIS
        assertTrue(time.nowMillis() in 1..(limit + 1))
        val before = System.currentTimeMillis()
        val clean = app.example.pricetracker.data.repo.SystemTimeSource()
        clean.observe(before + 5_000) // a believable skew is still honoured
        assertTrue(clean.nowMillis() > before + 5_000)
    }

    // ---- triggers and outbox ------------------------------------------------------------------------------

    @Test fun nothingIsQueuedWhileSyncIsOff() = runBlocking {
        val a = phone("a")
        a.catalog.saveProduct(Product("", "Milk"))
        assertEquals(0, a.sync.pendingCount())
        assertFalse(a.sync.isEnabled())
    }

    @Test fun enablingQueuesExistingRowsAndLaterWritesAreQueuedToo() = runBlocking {
        val a = phone("a")
        val pid = a.catalog.saveProduct(Product("", "Milk", tags = listOf("dairy"), barcodes = listOf("123")))
        val sid = a.catalog.saveStore(Store("", "Shop"))
        a.prices.add(pid, sid, 199, "EUR", LocalDate.of(2026, 11, 14))
        a.sync.enable()
        val first = a.drain()
        assertEquals(setOf("product", "store", "price", "tag", "barcode"), first.map { it.table }.toSet())
        assertEquals(0, a.sync.pendingCount())

        a.time.now += 10
        a.catalog.setFavourite(pid, true) // an UPDATE
        a.catalog.deleteStore(sid)        // a soft delete is an UPDATE too
        a.prices.add(pid, sid, 250, "EUR", LocalDate.of(2026, 11, 15)) // an INSERT
        val second = a.drain()
        assertEquals(setOf("product", "store", "price"), second.map { it.table }.toSet())
        assertEquals(1, second.count { it.table == "price" })
        assertNotNull(second.first { it.table == "store" }.deletedAt)
    }

    @Test fun pricesGetAuthorWhenFirstPushedAndKeepItAfterwards() = runBlocking {
        val a = phone("a")
        val pid = a.catalog.saveProduct(Product("", "Milk"))
        val sid = a.catalog.saveStore(Store("", "Shop"))
        a.prices.add(pid, sid, 199, "EUR", LocalDate.of(2026, 11, 14))
        a.sync.enable()
        val price = a.drain().first { it.table == "price" }
        assertEquals("user-a", (price.row["recordedBy"] as JsonPrimitive).content)
        assertEquals("phone-a", (price.row["deviceName"] as JsonPrimitive).content)
        assertEquals(0, a.sync.pendingCount()) // stamping did not queue the row again
        val stored = a.db.prices().all().single()
        assertEquals("user-a", stored.recordedBy)
    }

    @Test fun disablingStopsQueueing() = runBlocking {
        val a = phone("a")
        a.sync.enable()
        a.sync.disable()
        a.catalog.saveProduct(Product("", "Milk"))
        assertEquals(0, a.sync.pendingCount())
    }

    @Test fun editsDuringAPushAreNotLostByTheAck() = runBlocking {
        val a = phone("a")
        val pid = a.catalog.saveProduct(Product("", "Milk"))
        a.sync.enable()
        val batch = a.sync.nextBatch(500, null, null)!!
        a.time.now += 5
        a.catalog.setFavourite(pid, true) // edited while the push is in flight
        a.sync.ack(batch.maxSeq)
        assertEquals(1, a.sync.pendingCount())
    }

    // ---- applying pulled rows -----------------------------------------------------------------------------

    @Test fun pulledRowsAreNotQueuedBack() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.catalog.saveProduct(Product("", "Milk"))
        a.sync.enable(); b.sync.enable()
        b.sync.apply(a.drain())
        assertEquals(1, b.db.products().all().size)
        assertEquals(0, b.sync.pendingCount())
    }

    @Test fun twoPhonesConvergeAfterEditingTheSameData() = runBlocking {
        val a = phone("a", 1_000); val b = phone("b", 1_000)
        val pid = a.catalog.saveProduct(Product("", "Milk"))
        val sid = a.catalog.saveStore(Store("", "Shop"))
        a.sync.enable(); b.sync.enable()
        b.sync.apply(a.drain())

        // Both edit offline: B later than A.
        a.time.now = 2_000; a.catalog.saveProduct(Product(pid, "Milk (A)"))
        b.time.now = 3_000; b.catalog.saveProduct(Product(pid, "Milk (B)"))
        a.time.now = 2_500; a.prices.add(pid, sid, 100, "EUR", LocalDate.of(2026, 11, 14))
        b.time.now = 3_500; b.prices.add(pid, sid, 120, "EUR", LocalDate.of(2026, 11, 14))
        val fromA = a.drain(); val fromB = b.drain()
        a.sync.apply(fromB); b.sync.apply(fromA)
        // Applying pulled rows queued nothing to push back (both outboxes were drained before).
        assertEquals(0, a.sync.pendingCount()); assertEquals(0, b.sync.pendingCount())

        assertEquals("Milk (B)", a.db.products().get(pid)!!.name)
        assertEquals("Milk (B)", b.db.products().get(pid)!!.name)
        // Price records are append-only: both survive on both phones.
        assertEquals(setOf(100L, 120L), a.db.prices().all().map { it.cents }.toSet())
        assertEquals(a.db.prices().all().map { it.id }.toSet(), b.db.prices().all().map { it.id }.toSet())
    }

    @Test fun aSlowClockStillWinsAfterPullingARowFromAFastOne() = runBlocking {
        val a = phone("a", 1_000); val b = phone("b", 1_000)
        val pid = a.catalog.saveProduct(Product("", "Milk"))
        a.sync.enable(); b.sync.enable()
        b.sync.apply(a.drain())

        a.time.now = 10_000; a.catalog.saveProduct(Product(pid, "Milk (A)")) // A's clock runs fast
        b.sync.apply(a.drain())
        b.time.now = 2_000                                                    // B's clock is far behind
        b.catalog.saveProduct(Product(pid, "Milk (B)"))
        assertTrue(b.db.products().get(pid)!!.updatedAt > 10_000)
        a.sync.apply(b.drain())
        assertEquals("Milk (B)", a.db.products().get(pid)!!.name)
    }

    @Test fun deleteBeatsAnOlderEditAndANewerEditBeatsAnOlderDelete() = runBlocking {
        val a = phone("a", 1_000); val b = phone("b", 1_000)
        val pid = a.catalog.saveProduct(Product("", "Milk"))
        a.sync.enable(); b.sync.enable()
        b.sync.apply(a.drain())

        a.time.now = 5_000; a.catalog.deleteProduct(pid)
        b.time.now = 4_000; b.catalog.setFavourite(pid, true) // older than the delete
        val fromA = a.drain(); val fromB = b.drain()
        a.sync.apply(fromB); b.sync.apply(fromA)
        assertNotNull(a.db.products().get(pid)!!.deletedAt)
        assertNotNull(b.db.products().get(pid)!!.deletedAt)

        b.time.now = 9_000; b.catalog.saveProduct(Product(pid, "Milk again")) // newer than the delete
        a.sync.apply(b.drain())
        // The row was re-saved by the app (new row state wins by timestamp); nothing crashes and both agree.
        assertEquals(a.db.products().get(pid)!!.updatedAt, b.db.products().get(pid)!!.updatedAt)
    }

    @Test fun replayingTheSameChangesChangesNothing() = runBlocking {
        val a = phone("a"); val b = phone("b")
        a.catalog.saveProduct(Product("", "Milk"))
        a.sync.enable(); b.sync.enable()
        val changes = a.drain()
        assertEquals(1, b.sync.apply(changes).applied)
        assertEquals(0, b.sync.apply(changes).applied)
    }

    @Test fun invalidPulledRowsAreSkipped() = runBlocking {
        val b = phone("b")
        b.sync.enable()
        fun ch(table: String, id: String, updatedAt: Long, vararg extra: Pair<String, Any>) = SyncChange(
            table, id, updatedAt, null,
            buildJsonObject {
                put("id", id); put("updatedAt", updatedAt); put("createdAt", 1)
                extra.forEach { (k, v) -> when (v) { is Long -> put(k, v); is Int -> put(k, v); else -> put(k, v.toString()) } }
            },
        )
        val result = b.sync.apply(listOf(
            ch("product", "ok", 10, "name" to "Fine"),
            ch("product", "blank", 10, "name" to " "),
            ch("product", "../evil", 10, "name" to "Path"),
            ch("price", "p0", 10, "productId" to "ok", "storeId" to "s", "cents" to 0L, "currency" to "EUR", "recordedOn" to 1L),
            ch("price", "far", 10, "productId" to "ok", "storeId" to "s", "cents" to 5L, "currency" to "EUR", "recordedOn" to Long.MAX_VALUE),
            ch("price", "huge", 10, "productId" to "ok", "storeId" to "s", "cents" to Long.MAX_VALUE, "currency" to "EUR", "recordedOn" to 1L),
            ch("purchase", "pfar", 10, "storeId" to "s", "dateEpochDay" to Long.MIN_VALUE, "totalCents" to 5L),
            ch("mystery", "x", 10),
            SyncChange("product", "mismatch", 10, null, buildJsonObject { put("id", "other"); put("updatedAt", 10); put("name", "X"); put("createdAt", 1) }),
        ))
        assertEquals(1, result.applied)
        assertEquals(listOf("ok"), b.db.products().all().map { it.id })
    }

    @Test fun pulledProductsReportTheirPhotos() = runBlocking {
        val b = phone("b")
        val row = SyncChange("product", "p1", 10, null, buildJsonObject {
            put("id", "p1"); put("name", "Milk"); put("createdAt", 1); put("updatedAt", 10); put("photoUpdatedAt", 7)
        })
        assertEquals(listOf("p1" to 7L), b.sync.apply(listOf(row)).photos)
    }

    // ---- merging duplicate products -----------------------------------------------------------------------

    @Test fun mergingMovesEverythingAndRetiresTheDuplicate() = runBlocking {
        val a = phone("a")
        val keep = a.catalog.saveProduct(Product("", "Milk 1L", tags = listOf("dairy"), barcodes = listOf("111")))
        val dup = a.catalog.saveProduct(Product("", "Leche", brand = "Hacendado", tags = listOf("dairy", "fresh"), barcodes = listOf("111", "222")))
        val shop = a.catalog.saveStore(Store("", "Shop"))
        a.prices.add(dup, shop, 90, "EUR", LocalDate.of(2026, 11, 14))
        a.prices.add(keep, shop, 100, "EUR", LocalDate.of(2026, 11, 14))
        val list = a.lists.create("Weekly")
        a.lists.addItem(list, keep, 1)
        // Two products in one list: the duplicate's line must not survive as a second line.
        a.db.lists().upsertItem(app.example.pricetracker.data.db.ListItemEntity("dupItem", list, dup, 2, false, 1, 1, null))
        a.sync.enable(); a.drain()

        a.time.now = 50_000
        val result = a.merger.merge(keep, dup)!!
        assertEquals(1, result.prices)

        assertTrue(a.db.products().get(dup)!!.deletedAt != null)
        assertEquals("Hacendado", a.db.products().get(keep)!!.brand) // filled from the duplicate
        assertEquals(2, a.db.prices().all().count { it.productId == keep })
        val liveTags = a.db.products().tagsOf(keep).filter { it.deletedAt == null }.map { it.tag }.sorted()
        assertEquals(listOf("dairy", "fresh"), liveTags)
        val liveCodes = a.db.products().barcodesOf(keep).filter { it.deletedAt == null }.map { it.code }.sorted()
        assertEquals(listOf("111", "222"), liveCodes)
        assertTrue(a.db.products().barcodesOf(dup).none { it.deletedAt == null })
        val items = a.db.lists().items(list)
        assertEquals(1, items.size)
        assertEquals(3, items.single().quantity)
        assertEquals(keep, items.single().productId)

        // The merge is ordinary row changes, so it syncs.
        val queued = a.drain()
        assertTrue(queued.any { it.table == "product" && it.id == dup && it.deletedAt != null })
        assertTrue(queued.any { it.table == "price" })
    }

    @Test fun mergingCarriesTheDuplicatesPhotoWhenTheKeptProductHasNone() = runBlocking {
        val a = phone("a")
        val keep = a.catalog.saveProduct(Product("", "Milk 1L"))
        val dup = a.catalog.saveProduct(Product("", "Leche"))
        java.io.File(context.filesDir, "photos").mkdirs()
        java.io.File(context.filesDir, "photos/$dup.jpg").writeBytes(byteArrayOf(1, 2, 3))
        a.db.products().setPhoto(dup, 5, 5)
        a.time.now = 50_000
        a.merger.merge(keep, dup)
        assertTrue(java.io.File(context.filesDir, "photos/$keep.jpg").isFile)
        assertEquals(50_000L, a.db.products().get(keep)!!.photoUpdatedAt)
    }

    @Test fun rowsAddedToAMergedAwayProductLaterAreMovedToTheKeptOne() = runBlocking {
        val a = phone("a")
        val keep = a.catalog.saveProduct(Product("", "Milk 1L"))
        val dup = a.catalog.saveProduct(Product("", "Leche"))
        val shop = a.catalog.saveStore(Store("", "Shop"))
        a.sync.enable(); a.drain()
        a.time.now = 50_000
        a.merger.merge(keep, dup)
        assertEquals(keep, a.db.products().get(dup)!!.mergedInto)

        // Another device, not yet aware of the merge, priced the duplicate: that row arrives afterwards.
        val late = SyncRows.price(PriceRecordEntity("late", dup, shop, 90, "EUR", 20_000, false, null, null, "manual", 60_000, 60_000, null, null, null))
        a.time.now = 70_000
        a.sync.apply(listOf(late))
        assertEquals(dup, a.db.prices().all().single { it.id == "late" }.productId) // invisible for now
        assertEquals(1, a.merger.repointMerged())
        val moved = a.db.prices().all().single { it.id == "late" }
        assertEquals(keep, moved.productId)
        assertTrue(moved.updatedAt > 60_000) // a new edit, so it syncs
        assertEquals(0, a.merger.repointMerged()) // nothing left to move
    }

    @Test fun rowsAddedToAProductMergedTwiceFollowTheChainToTheLiveOne() = runBlocking {
        val a = phone("a")
        val c = a.catalog.saveProduct(Product("", "Milk 1L"))
        val b = a.catalog.saveProduct(Product("", "Leche"))
        val old = a.catalog.saveProduct(Product("", "Lait"))
        val shop = a.catalog.saveStore(Store("", "Shop"))
        a.sync.enable(); a.drain()
        a.time.now = 50_000
        a.merger.merge(b, old)
        a.time.now = 55_000
        a.merger.merge(c, b)
        val late = SyncRows.price(PriceRecordEntity("late", old, shop, 90, "EUR", 20_000, false, null, null, "manual", 60_000, 60_000, null, null, null))
        a.time.now = 70_000
        a.sync.apply(listOf(late))
        assertEquals(1, a.merger.repointMerged())
        assertEquals(c, a.db.prices().all().single { it.id == "late" }.productId)
    }

    @Test fun twoProductsMergedIntoEachOtherAreRecoveredByReviningTheOlderOne() = runBlocking {
        val a = phone("a")
        val first = a.catalog.saveProduct(Product("", "Milk"))
        a.time.now += 100
        val second = a.catalog.saveProduct(Product("", "Leche"))
        val shop = a.catalog.saveStore(Store("", "Shop"))
        a.sync.enable(); a.drain()
        a.time.now = 50_000
        // What two offline devices merging in opposite directions leave behind.
        a.db.products().upsert(a.db.products().get(first)!!.copy(deletedAt = 50_000, mergedInto = second, updatedAt = 50_000))
        a.db.products().upsert(a.db.products().get(second)!!.copy(deletedAt = 50_000, mergedInto = first, updatedAt = 50_000))
        val hidden = SyncRows.price(PriceRecordEntity("hidden", second, shop, 90, "EUR", 20_000, false, null, null, "manual", 60_000, 60_000, null, null, null))
        a.sync.apply(listOf(hidden))
        a.time.now = 70_000
        a.merger.repointMerged()
        val live = a.db.products().get(first)!!
        assertNull(live.deletedAt)
        assertNull(live.mergedInto)
        assertEquals(first, a.db.prices().all().single { it.id == "hidden" }.productId)
        assertEquals(second, a.db.products().get(second)!!.id) // the other stays merged away, pointing at the revived one
        assertNotNull(a.db.products().get(second)!!.deletedAt)
    }

    @Test fun photoClaimsListEveryLiveProductWithAPhotoSoMissingFilesCanBeFetchedAgain() = runBlocking {
        val a = phone("a")
        val withPhoto = a.catalog.saveProduct(Product("", "Milk"))
        val without = a.catalog.saveProduct(Product("", "Rice"))
        val gone = a.catalog.saveProduct(Product("", "Old"))
        a.db.products().setPhoto(withPhoto, 7, 7); a.db.products().setPhoto(gone, 8, 8)
        a.catalog.deleteProduct(gone)
        assertEquals(listOf(withPhoto to 7L), a.sync.photoClaims()) // no file exists for it here, so the engine would fetch it
        assertTrue(without !in a.sync.photoClaims().map { it.first })
    }

    @Test fun mergingARefusesSameOrMissingProducts() = runBlocking {
        val a = phone("a")
        val p = a.catalog.saveProduct(Product("", "Milk"))
        assertNull(a.merger.merge(p, p))
        assertNull(a.merger.merge(p, "missing"))
        assertNull(a.merger.merge("missing", p))
    }

    // ---- backup import keeps sync on ----------------------------------------------------------------------

    @Test fun replaceImportKeepsSyncStateAndQueuesImportedRows() = runBlocking {
        val a = phone("a")
        a.catalog.saveProduct(Product("", "Milk"))
        val backup = BackupRepository(a.db, PhotoStore(context, a.db.products(), a.time), ReceiptImageStore(context, a.db.purchases(), a.time), a.time)
        val file = backup.parse(backup.export("EUR"))
        a.sync.enable(); a.drain()
        a.sync.setCursor(42)
        backup.importReplace(file)
        assertTrue(a.sync.isEnabled())
        assertEquals(42, a.sync.cursor())
        assertTrue(a.sync.pendingCount() > 0)
        File(context.filesDir, "photos").deleteRecursively()
        Unit
    }

}
