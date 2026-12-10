package app.example.pricetracker.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.ProductEntity
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.domain.Product
import dev.synckit.android.Outbox
import dev.synckit.android.RemoteRecord
import dev.synckit.protocol.model.AttachmentRef
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class ScopeTime(var now: Long = 1_000) : TimeSource {
    override fun nowMillis() = now++
    override fun today(): LocalDate = LocalDate.of(2026, 12, 5)
}

private class ScopeHost(private val store: SyncScopeStore) : SyncHost {
    val saved = mutableListOf<ByteArray>()
    override val personalSpaceId get() = "personal"
    override val deviceName = "Pixel Test"
    override val scope get() = store.current
    override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String): AttachmentRef {
        saved += bytes
        return AttachmentRef("%064x".format(saved.size), name, bytes.size.toLong(), mimeType)
    }
    override fun notifyChanged() = Unit
}

/** "What this phone syncs": paused kinds of data are neither sent nor applied, and catch up when turned back on. */
@RunWith(RobolectricTestRunner::class)
class SyncScopeTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = ScopeTime()
    private lateinit var store: SyncScopeStore
    private lateinit var host: ScopeHost
    private lateinit var repo: SyncRepository
    private lateinit var drain: OutboxDrain
    private lateinit var catalog: CatalogRepository
    private val sdb get() = db.openHelper.writableDatabase

    @Before fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        SyncMeta.create(sdb)
        store = SyncScopeStore(db)
        host = ScopeHost(store)
        repo = SyncRepository(db, time)
        drain = OutboxDrain(db, repo, PhotoStore(context, db.products(), time), host)
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        repo.enable()
    }

    @After fun tearDown() {
        db.close()
        File(context.filesDir, "photos").deleteRecursively()
    }

    private val products get() = TableAdapter(SyncCodec.product, time) { store.current }
    private fun fields(id: String, name: String, updated: Long = 500): JsonObject =
        SyncCodec.product.encode(ProductEntity(id, name, null, null, null, null, null, false, null, 1, updated, null))
    private fun remote(id: String, name: String, seq: Long, space: String = "personal", updated: Long = 500) =
        RemoteRecord("product", id, space, seq, fields(id, name, updated), emptyList(), "bob")
    private fun outbox() = Outbox.pending(sdb).associateBy { it.type to it.id }

    @Test fun dependentDataFollowsItsParents() {
        val noStores = SyncScope.DEFAULT.with(SyncGroup.STORES, false)
        assertTrue(noStores.syncs("product"))
        assertFalse(noStores.syncs("price"))
        assertFalse(noStores.syncs("alias"))
        val noProducts = SyncScope.DEFAULT.with(SyncGroup.PRODUCTS, false)
        assertTrue(noProducts.syncs("list"))
        assertFalse(noProducts.syncs("item"))
        assertFalse(noProducts.productPhotos)
        assertFalse(SyncScope.DEFAULT.with(SyncGroup.RECEIPT_PHOTOS, true).with(SyncGroup.PURCHASES, false).receiptPhotos)
        assertFalse(SyncScope.DEFAULT.receiptPhotos) // opt-in
        assertTrue(noProducts.syncs("feed_rule") && noProducts.syncs("prefs"))
        assertEquals(noStores, SyncScope.decode(SyncScope.encode(noStores)))
    }

    @Test fun aPausedTypeIsHeldBothWaysAndCatchesUpWithThisPhonesEditsWinning() = runBlocking {
        products.applyRemote(sdb, remote("p1", "Milk", 5))
        assertFalse(store.set(time, SyncGroup.PRODUCTS, false))

        // Edited here while paused: not sent, and the server's copy (the shadow) is left as it was.
        catalog.setFavourite("p1", true)
        drain.drain()
        assertTrue(outbox().isEmpty())
        assertEquals(0, repo.pendingCount())
        // Renamed on another phone while paused: parked, not applied.
        products.applyRemote(sdb, remote("p1", "Oat milk", 6))
        assertEquals("Milk", db.products().get("p1")!!.name)
        assertEquals(5L to "personal", products.meta(sdb, "p1"))
        assertEquals(1, Paused.count(sdb))

        // Back on: the server's rename arrives, this phone's favourite stays and is sent.
        assertTrue(store.set(time, SyncGroup.PRODUCTS, true))
        val p = db.products().get("p1")!!
        assertEquals("Oat milk", p.name)
        assertTrue(p.favourite)
        assertEquals(6L to "personal", products.meta(sdb, "p1"))
        assertEquals(0, Paused.count(sdb))
        drain.drain()
        assertEquals(setOf("favourite", "updatedAt"), outbox().getValue("product" to "p1").fields.keys)
    }

    @Test fun rowsMadeWhilePausedAreSentWhenTurnedBackOn() = runBlocking {
        store.set(time, SyncGroup.PRODUCTS, false)
        val id = catalog.saveProduct(Product("", "Rice"))
        drain.drain()
        assertTrue(outbox().isEmpty())
        store.set(time, SyncGroup.PRODUCTS, true)
        drain.drain()
        assertEquals("personal", outbox().getValue("product" to id).spaceId)
    }

    @Test fun parkedDeletesApplyOnResumeAndLeavingASpaceDropsWhatWasParked() = runBlocking {
        products.applyRemote(sdb, remote("p2", "Tea", 3))
        products.applyRemote(sdb, remote("p3", "Rice", 4, space = "household"))
        store.set(time, SyncGroup.PRODUCTS, false)
        products.applyDelete(sdb, "p2")
        assertEquals("Tea", db.products().get("p2")!!.name)
        products.applyRemote(sdb, remote("p3", "Brown rice", 5, space = "household"))
        assertEquals(2, Paused.count(sdb))

        products.deleteSpace(sdb, "household") // leaving is explicit: it happens even while paused
        assertNull(db.products().get("p3"))
        assertEquals(1, Paused.count(sdb))

        store.set(time, SyncGroup.PRODUCTS, true)
        assertNull(db.products().get("p2"))
        assertEquals(0, Paused.count(sdb))
    }

    @Test fun productPhotosWaitWhileTheirSyncIsOff() = runBlocking {
        store.set(time, SyncGroup.PRODUCT_PHOTOS, false)
        val pid = catalog.saveProduct(Product("", "Milk"))
        File(context.filesDir, "photos").mkdirs()
        File(context.filesDir, "photos/$pid.jpg").writeBytes(byteArrayOf(1, 2, 3))
        db.products().setPhoto(pid, 42, 42)
        drain.drain()
        assertNull(outbox().getValue("product" to pid).attachments) // the product goes, its photo does not
        assertTrue(host.saved.isEmpty())

        assertTrue(store.set(time, SyncGroup.PRODUCT_PHOTOS, true))
        drain.drain()
        assertEquals(1, host.saved.size)
        assertEquals("photo", outbox().getValue("product" to pid).attachments!!.single().name)
    }

    @Test fun theOldReceiptPhotosSwitchCarriesOver() {
        SyncMeta.setFlag(sdb, "sync_receipt_photos")
        val old = SyncScopeStore(db)
        assertTrue(old.current.receiptPhotos)
        old.save(old.current.with(SyncGroup.LISTS, false))
        assertFalse(SyncMeta.flag(sdb, "sync_receipt_photos"))
        val reopened = SyncScopeStore(db).current
        assertTrue(reopened.receiptPhotos)
        assertFalse(SyncGroup.LISTS in reopened)
    }
}
