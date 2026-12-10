package app.example.pricetracker.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.R
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.ProductEntity
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import dev.synckit.android.Outbox
import dev.synckit.android.RemoteRecord
import dev.synckit.protocol.model.AttachmentRef
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class TestTime(var now: Long = 1_000) : TimeSource {
    override fun nowMillis() = now++
    override fun today(): LocalDate = LocalDate.of(2026, 12, 4)
}

private class FakeHost(var personal: String? = "personal") : SyncHost {
    val saved = mutableListOf<ByteArray>()
    var notified = 0
    override val personalSpaceId get() = personal
    override val deviceName = "Pixel Test"
    override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String): AttachmentRef {
        saved += bytes
        return AttachmentRef("%064x".format(saved.size), name, bytes.size.toLong(), mimeType)
    }
    override fun notifyChanged() { notified++ }
}

/** The sync flavour's glue to synckit, on an in-memory database: no server, no WorkManager. */
@RunWith(RobolectricTestRunner::class)
class SyncAdapterTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = TestTime()
    private val host = FakeHost()
    private lateinit var repo: SyncRepository
    private lateinit var photos: PhotoStore
    private lateinit var drain: OutboxDrain
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private val sdb get() = db.openHelper.writableDatabase

    @Before fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        SyncMeta.create(sdb)
        repo = SyncRepository(db, time)
        photos = PhotoStore(context, db.products(), time)
        drain = OutboxDrain(db, repo, photos, host)
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        repo.enable()
    }

    @After fun tearDown() {
        db.close()
        File(context.filesDir, "photos").deleteRecursively()
    }

    private fun adapter(type: String) = TableAdapter(SyncCodec.byType.getValue(type), time)

    /** A full payload, as another phone's drain sends it. */
    private fun productFields(id: String, name: String, updated: Long = 500, photo: Long? = null): JsonObject =
        SyncCodec.product.encode(ProductEntity(id, name, null, null, null, null, null, false, photo, 1, updated, null))

    private fun remote(type: String, id: String, space: String, seq: Long, fields: JsonObject, attachments: List<AttachmentRef> = emptyList()) =
        RemoteRecord(type, id, space, seq, fields, attachments, "alice")

    private fun outbox() = Outbox.pending(sdb).associateBy { it.type to it.id }

    @Test fun pulledRowsAreWrittenWithTheirMetaAndNotQueuedBack() = runBlocking {
        adapter("product").applyRemote(sdb, remote("product", "p1", "household", 7, productFields("p1", "Milk")))
        assertEquals("Milk", db.products().get("p1")!!.name)
        assertEquals(7L to "household", adapter("product").meta(sdb, "p1"))
        assertEquals(0, repo.pendingCount())
        // An unusable payload is skipped.
        adapter("product").applyRemote(sdb, remote("product", "p2", "household", 8, productFields("p2", " ")))
        assertNull(db.products().get("p2"))
    }

    @Test fun drainSendsOnlyChangedFieldsInTheRightSpace() = runBlocking {
        adapter("product").applyRemote(sdb, remote("product", "p1", "household", 7, productFields("p1", "Milk")))
        val shop = catalog.saveStore(Store("", "Shop"))
        prices.add("p1", shop, 199, "EUR", LocalDate.of(2026, 12, 4))
        catalog.setFavourite("p1", true)
        assertTrue(drain.drain() >= 3)
        val out = outbox()

        val product = out.getValue("product" to "p1")
        assertEquals("household", product.spaceId)        // its own space
        assertEquals(7L, product.baseSeq)
        assertEquals(setOf("favourite", "updatedAt"), product.fields.keys) // only what changed
        val price = out.values.single { it.type == "price" }
        assertEquals("household", price.spaceId)          // its product's space
        assertEquals("Pixel Test", (price.fields["deviceName"] as JsonPrimitive).content)
        assertEquals("personal", out.getValue("store" to shop).spaceId) // no parent: personal
        assertEquals(0, repo.pendingCount())
        assertTrue(host.notified > 0)
    }

    @Test fun nothingIsDrainedWhileSignedOutAndBackfillSendsRowsNeverSent() = runBlocking {
        repo.disable()
        val old = catalog.saveProduct(Product("", "Rice")) // made before sync was on: never queued
        repo.enable()
        host.personal = null
        catalog.saveProduct(Product("", "Milk"))
        assertEquals(0, drain.drain())
        assertEquals(1, repo.pendingCount())

        host.personal = "personal"
        drain.backfill()
        drain.drain()
        assertEquals("personal", outbox().getValue("product" to old).spaceId)
        assertEquals(2, outbox().size)
        // Sent once: a second backfill finds nothing new.
        drain.backfill()
        assertEquals(0, drain.drain())
    }

    @Test fun leavingASpaceRemovesItsRows() = runBlocking {
        adapter("product").applyRemote(sdb, remote("product", "p1", "household", 7, productFields("p1", "Milk")))
        adapter("product").applyRemote(sdb, remote("product", "p2", "personal", 8, productFields("p2", "Rice")))
        adapter("product").deleteSpace(sdb, "household")
        assertNull(db.products().get("p1"))
        assertEquals("Rice", db.products().get("p2")!!.name)
        assertNull(adapter("product").meta(sdb, "p1"))
        adapter("product").applyDelete(sdb, "p2")
        assertNull(db.products().get("p2"))
    }

    @Test fun productPhotosTravelAsAttachments() = runBlocking {
        val pid = catalog.saveProduct(Product("", "Milk"))
        File(context.filesDir, "photos").mkdirs()
        File(context.filesDir, "photos/$pid.jpg").writeBytes(byteArrayOf(1, 2, 3))
        db.products().setPhoto(pid, 42, 42)
        drain.drain()
        assertEquals(listOf(AttachmentRef("%064x".format(1), "photo", 3, "image/jpeg")), outbox().getValue("product" to pid).attachments)
        // Unchanged photo: not sent again.
        catalog.setFavourite(pid, true)
        drain.drain()
        assertEquals(1, host.saved.size)
        // Photo removed: the attachment list is emptied.
        db.products().setPhoto(pid, null, 50)
        drain.drain()
        assertEquals(emptyList<AttachmentRef>(), outbox().getValue("product" to pid).attachments)

        // A pulled product with a photo is noted for download.
        val ref = AttachmentRef("a".repeat(64), "photo", 10, "image/jpeg")
        adapter("product").applyRemote(sdb, remote("product", "p9", "personal", 3, productFields("p9", "Tea", photo = 9), listOf(ref)))
        val pending = sdb.query("SELECT product_id, sha256 FROM pt_photo_pending").use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
        assertEquals(listOf("p9" to "a".repeat(64)), pending)
    }

    @Test fun releaseBuildsAcceptHttpsServersOnly() {
        assertEquals("https://prices.example.org", ServerAddress.normalise(" https://prices.example.org/ ", allowHttp = false))
        assertEquals("http://10.0.2.2:8080", ServerAddress.normalise("http://10.0.2.2:8080", allowHttp = true))
        fun refused(input: String, allowHttp: Boolean, res: Int) = try {
            ServerAddress.normalise(input, allowHttp); fail("accepted $input")
        } catch (e: SyncInputException) { assertEquals(res, e.resId) }
        refused("http://prices.example.org", false, R.string.sync_err_https)
        refused("ftp://prices.example.org", true, R.string.sync_err_https)
        refused("https://user@prices.example.org", false, R.string.sync_err_address)
        refused("https://prices.example.org/?x=1", false, R.string.sync_err_address)
    }
}
