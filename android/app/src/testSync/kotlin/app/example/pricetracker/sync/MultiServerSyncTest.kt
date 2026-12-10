package app.example.pricetracker.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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
import dev.synckit.android.ConnectionMode
import dev.synckit.android.Outbox
import dev.synckit.android.RemoteRecord
import dev.synckit.android.ServerRef
import dev.synckit.protocol.model.AttachmentRef
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Space
import dev.synckit.protocol.model.SpaceKind
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class Clock(var now: Long = 1_000) : TimeSource {
    override fun nowMillis() = now++
    override fun today(): LocalDate = LocalDate.of(2026, 12, 5)
}

/** A phone connected to the default server (A) and a second one (B); [home] is where its own data goes. */
private class Host(var home: String? = ServerRef.DEFAULT_ID, var personal: String? = "personal-a") : SyncHost {
    override val personalSpaceId get() = if (home == null) null else personal
    override val homeServer get() = home
    override val anyAccount = true
    override val deviceName = "Pixel Test"
    override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String) = AttachmentRef("%064x".format(1), name, bytes.size.toLong(), mimeType)
    override fun notifyChanged() = Unit
}

/** Several servers on one phone: each record syncs with one server, and one server's sync never touches another's rows. */
@RunWith(RobolectricTestRunner::class)
class MultiServerSyncTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = Clock()
    private val host = Host()
    private lateinit var repo: SyncRepository
    private lateinit var drain: OutboxDrain
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private val sdb get() = db.openHelper.writableDatabase
    private val a = ServerRef.DEFAULT
    private val b = ServerRef("server-b")

    @Before fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        SyncMeta.create(sdb)
        repo = SyncRepository(db, time)
        drain = OutboxDrain(db, repo, PhotoStore(context, db.products(), time), host)
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        repo.enable()
    }

    @After fun tearDown() {
        db.close()
        File(context.filesDir, "photos").deleteRecursively()
    }

    private fun adapter(type: String) = TableAdapter(SyncCodec.byType.getValue(type), time)

    private fun product(id: String, name: String) =
        SyncCodec.product.encode(ProductEntity(id, name, null, null, null, null, null, false, null, 1, 500, null))

    private fun remote(type: String, id: String, space: String, seq: Long, fields: JsonObject) =
        RemoteRecord(type, id, space, seq, fields, emptyList(), "alice")

    @Test fun eachChangeGoesToTheServerOfItsSpaceElseHome() = runBlocking {
        // A household on server B, with a product.
        adapter("product").applyRemote(sdb, b, remote("product", "pb", "home-b", 3, product("pb", "Bread")))
        assertEquals(b.id, SyncMeta.get(sdb, "product", "pb")!!.serverId)
        val shop = catalog.saveStore(Store("", "Shop"))
        prices.add("pb", shop, 120, "EUR", LocalDate.of(2026, 12, 5)) // goes with its product: B
        catalog.setFavourite("pb", true)                                 // B
        catalog.saveProduct(Product("", "Rice"))                         // no space: home (A)
        drain.drain()

        val onA = Outbox.pending(sdb, server = a.id).map { it.type }.toSet()
        val onB = Outbox.pending(sdb, server = b.id)
        assertEquals(setOf("product", "store"), onA)
        assertEquals(setOf("product", "price"), onB.map { it.type }.toSet())
        assertTrue(onB.all { it.spaceId == "home-b" })
        assertEquals("personal-a", Outbox.pending(sdb, server = a.id).first().spaceId)
    }

    @Test fun withoutAHomeOwnDataStaysOnThePhoneUntilOneIsChosen() = runBlocking {
        host.home = null
        val rice = catalog.saveProduct(Product("", "Rice"))
        drain.drain()
        assertEquals(0, Outbox.count(sdb, null))
        assertNull(SyncMeta.get(sdb, "product", rice))

        host.home = b.id; host.personal = "personal-b"
        drain.backfill(); drain.drain()
        assertEquals("personal-b", Outbox.get(sdb, "product", rice, b.id)!!.spaceId)
        assertEquals(b.id, SyncMeta.get(sdb, "product", rice)!!.serverId)
    }

    @Test fun aServerOnlySeesAndDeletesItsOwnRows() = runBlocking {
        adapter("product").applyRemote(sdb, a, remote("product", "pa", "shared", 5, product("pa", "Milk")))
        adapter("product").applyRemote(sdb, b, remote("product", "pb", "shared", 6, product("pb", "Eggs")))
        assertNull(adapter("product").meta(sdb, b, "pa")) // A's row is not B's business
        assertEquals(6L to "shared", adapter("product").meta(sdb, b, "pb"))

        adapter("product").applyDelete(sdb, b, "pa")       // ignored: B does not sync it
        assertNotNull(db.products().get("pa"))
        adapter("product").deleteSpace(sdb, b, "shared")   // same space id on two servers: only B's rows go
        assertNotNull(db.products().get("pa"))
        assertNull(db.products().get("pb"))
    }

    @Test fun publicConnectionsOnlyFillFeedCopies() = runBlocking {
        val pub = ServerRef("server-c", ConnectionMode.PUBLIC)
        Spaces.markFeed(sdb, Space(id = "feed-c", kind = SpaceKind.SHARED, name = "Shop prices", feedVisibility = FeedVisibility.PUBLIC, owner = "shop", subscribed = true), pub.id)
        adapter("product").applyRemote(sdb, pub, remote("product", "fc1", "feed-c", 2, product("fc1", "Coffee")))
        assertNull(db.products().get("fc1"))
        assertEquals(2L to "feed-c", adapter("product").meta(sdb, pub, "fc1"))
        val state = SyncRemoteCatalog.read(sdb, mapOf(a.id to "me", pub.id to null))
        assertEquals(listOf("Coffee"), state.products.map { it.name })
        // Its owner's own phone does not see it as followed (same username on that server).
        assertTrue(SyncRemoteCatalog.read(sdb, mapOf(pub.id to "shop")).products.isEmpty())
        assertEquals(listOf("Coffee"), SyncRemoteCatalog.read(sdb, mapOf(a.id to "shop", pub.id to null)).products.map { it.name })
    }

    @Test fun sharingWithAHouseholdOnAnotherServerDeletesHereAndSendsThere() = runBlocking {
        val rice = catalog.saveProduct(Product("", "Rice"))
        drain.drain()
        // As if A accepted it.
        val m = SyncMeta.get(sdb, "product", rice)!!
        SyncMeta.put(sdb, "product", rice, SyncMeta.Meta(9, m.spaceId, m.shadow, null, null, a.id))
        Outbox.drop(sdb, "product", rice, a.id)

        val moved = Sharing.move(sdb, listOf("product" to rice), "personal-a", "home-b", a.id, b.id)
        assertEquals(1, moved)
        assertTrue(Outbox.get(sdb, "product", rice, a.id)!!.deleted)        // gone from A
        val meta = SyncMeta.get(sdb, "product", rice)!!
        assertEquals(b.id, meta.serverId); assertEquals("home-b", meta.spaceId); assertEquals(0L, meta.serverSeq)
        drain.drain()
        val sent = Outbox.get(sdb, "product", rice, b.id)!!
        assertEquals("home-b", sent.spaceId)
        assertEquals("Rice", sent.fields["name"].toString().trim('"'))       // the whole record
    }

    @Test fun theFirstConnectionIsHomeByDefault() {
        val raw = sdb
        raw.execSQL("DROP TABLE pt_server")
        raw.execSQL("INSERT INTO pt_sync_meta (type, id, server_seq, space_id) VALUES ('product', 'p1', 4, 'personal')")
        SyncMeta.create(raw)
        SyncMeta.create(raw) // idempotent
        assertEquals(ServerRef.DEFAULT_ID, SyncMeta.get(raw, "product", "p1")!!.serverId)
        assertEquals(ServerRef.DEFAULT_ID, SyncMeta.home(raw))
        SyncMeta.setHome(raw, null)
        SyncMeta.create(raw)
        assertNull(SyncMeta.home(raw)) // a choice of "no home" survives restarts
    }
}
