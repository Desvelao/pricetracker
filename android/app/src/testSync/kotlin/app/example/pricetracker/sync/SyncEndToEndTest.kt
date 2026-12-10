package app.example.pricetracker.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import dev.synckit.android.AttachmentStore
import dev.synckit.android.InMemorySessionStore
import dev.synckit.android.SyncEngine
import dev.synckit.android.SynckitApi
import dev.synckit.protocol.model.AttachmentRef
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Two simulated phones (Room, the real adapters and drain, synckit's engine) against a real server. Skipped unless
 * SYNC_E2E_URL is set, e.g. `make server-dev`, then
 * `docker compose run --rm -e SYNC_E2E_URL=http://localhost:8080 dev ./gradlew testSyncDebugUnitTest --tests '*SyncEndToEndTest'`.
 * The server needs open sign-up.
 */
@RunWith(RobolectricTestRunner::class)
class SyncEndToEndTest {
    private val url: String? = System.getenv("SYNC_E2E_URL")?.takeIf { it.isNotBlank() }
    private lateinit var context: Context
    private val phones = mutableListOf<Phone>()

    private class Clock : TimeSource {
        override fun nowMillis() = System.currentTimeMillis()
        override fun today(): LocalDate = LocalDate.now()
    }

    private inner class Phone(name: String) {
        val time = Clock()
        val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        val sdb get() = db.openHelper.writableDatabase
        val sessions = InMemorySessionStore().also { it.serverUrl = url }
        val api = SynckitApi(sessions, appSchema = 1)
        val files = File(context.cacheDir, "e2e-$name-${UUID.randomUUID()}")
        val attachments = AttachmentStore(files, { sdb }, api)
        val engine = SyncEngine({ sdb }, api, TableAdapter.all(time), sessions, attachments)
        val repo = SyncRepository(db, time)
        // Each simulated phone keeps its photos apart (one Robolectric app has one filesDir): only phone B reads them.
        val photos = PhotoStore(context, db.products(), time)
        val host = object : SyncHost {
            override val personalSpaceId get() = sessions.session?.personalSpaceId
            override val deviceName = "phone-$name"
            override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String): AttachmentRef =
                attachments.save(bytes.inputStream(), mimeType, name)
            override fun notifyChanged() = Unit
        }
        val drain = OutboxDrain(db, repo, photos, host)
        val catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        val prices = PriceRepository(db.prices(), time)
        val lists = ListRepository(db.lists(), time, db)

        init { SyncMeta.create(sdb); runBlocking { repo.enable() } }

        suspend fun sync() {
            Spaces.refresh(sdb, api.spaces().spaces, sessions.session?.username)
            drain.backfill(); drain.drain(); engine.sync()
        }
    }

    @Before fun setUp() {
        assumeTrue("SYNC_E2E_URL not set", url != null)
        context = ApplicationProvider.getApplicationContext()
    }

    @After fun tearDown() { phones.forEach { it.db.close(); it.files.deleteRecursively() } }

    private fun phone(name: String) = Phone(name).also { phones += it }

    @Test fun twoPhonesOfOneAccountConverge() = runBlocking {
        val user = "e2e" + UUID.randomUUID().toString().take(8)
        val a = phone("a"); val b = phone("b")
        a.api.register(user, "password-$user", "phone-a", null)
        b.api.login(user, "password-$user", "phone-b")

        // A has data from before sync was set up, and a product photo.
        val pid = a.catalog.saveProduct(Product("", "Milk", barcodes = listOf("8410000000001")))
        val sid = a.catalog.saveStore(Store("", "Shop"))
        a.prices.add(pid, sid, 199, "EUR", LocalDate.now())
        val list = a.lists.create("Weekly")
        a.lists.addItem(list, pid, 1)
        val jpeg = File(context.filesDir, "photos/$pid.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(-1, -40, -1, 1, 2, 3)) }.readBytes()
        a.db.products().setPhoto(pid, a.time.nowMillis(), a.time.nowMillis())
        a.sync()
        b.sync()

        assertEquals("Milk", b.db.products().get(pid)!!.name)
        assertEquals(listOf(199L), b.db.prices().all().map { it.cents })
        assertEquals(user, b.db.prices().all().single().recordedBy)     // stamped by the server
        assertEquals("phone-a", b.db.prices().all().single().deviceName)
        val pending = b.sdb.query("SELECT sha256, size, mime_type FROM pt_photo_pending WHERE product_id = ?", arrayOf(pid)).use { c ->
            assertTrue(c.moveToFirst()); AttachmentRef(c.getString(0), TableAdapter.PHOTO, c.getLong(1), c.getString(2))
        }
        assertArrayEquals(jpeg, b.attachments.file(pending).readBytes())

        // Both edit different fields of the same rows offline: both edits survive (per-field merge).
        val item = a.db.lists().items(list).single().id
        a.catalog.setFavourite(pid, true)
        b.catalog.saveProduct(Product(pid, "Milk 1L", barcodes = listOf("8410000000001")))
        a.lists.setTicked(item, true)
        b.lists.setQuantity(item, 3)
        a.sync(); b.sync(); a.sync()
        for (p in listOf(a, b)) {
            val product = p.db.products().get(pid)!!
            assertEquals("Milk 1L", product.name)
            assertTrue(product.favourite)
            val row = p.db.lists().items(list).single()
            assertTrue(row.ticked)
            assertEquals(3, row.quantity)
        }
        // Nothing is left to send on either phone, and nothing was echoed back as a change.
        assertEquals(0, a.repo.pendingCount()); assertEquals(0, b.repo.pendingCount())
    }

    @Test fun aHouseholdSharesAListAndAFeedReachesAFollower() = runBlocking {
        val tag = UUID.randomUUID().toString().take(6)
        val alice = phone("alice"); val bob = phone("bob"); val carol = phone("carol")
        alice.api.register("alice$tag", "password-a", "phone-a", null)
        bob.api.register("bob$tag", "password-b", "phone-b", null)
        carol.api.register("carol$tag", "password-c", "phone-c", null)
        val alicePersonal = alice.sessions.session!!.personalSpaceId

        // Alice's data, then a household that Bob joins with an invite code.
        val pid = alice.catalog.saveProduct(Product("", "Milk", barcodes = listOf("8410000000$tag")))
        val sid = alice.catalog.saveStore(Store("", "Shop"))
        alice.prices.add(pid, sid, 199, "EUR", LocalDate.now())
        val list = alice.lists.create("Weekly")
        alice.lists.addItem(list, pid, 1)
        alice.sync()
        val home = alice.api.createSpace("Home")
        bob.api.acceptInvite(alice.api.createInvite(home.id).code)

        // Alice shares the list: it moves to the household with what it needs.
        val closure = Sharing.closure(alice.sdb, listOf("list" to list))
        Sharing.move(alice.sdb, closure, alicePersonal, home.id)
        alice.sync()
        bob.sync()
        assertEquals("Weekly", bob.db.lists().allLists().single().name)
        assertEquals("Milk", bob.db.products().get(pid)!!.name)
        assertEquals(listOf(199L), bob.db.prices().all().map { it.cents })

        // Both edit offline; both converge.
        val item = alice.db.lists().items(list).single().id
        alice.lists.setTicked(item, true)
        bob.catalog.saveProduct(Product(pid, "Whole milk", barcodes = listOf("8410000000$tag")))
        alice.sync(); bob.sync(); alice.sync()
        for (p in listOf(alice, bob)) {
            assertEquals("Whole milk", p.db.products().get(pid)!!.name)
            assertTrue(p.db.lists().items(list).single().ticked)
        }

        // Alice publishes her prices at Shop; Carol follows and sees them on her own product with the same barcode.
        val feed = alice.api.createSpace("Alice's prices")
        val rule = FeedRule(UUID.randomUUID().toString(), feed.id, "store", sid)
        alice.sdb.inTransactionCompat {
            FeedRules.write(this, rule, false, null, alicePersonal)
            dev.synckit.android.Outbox.record(this, "feed_rule", rule.id, alicePersonal, FeedRuleAdapter.payload(rule, System.currentTimeMillis(), false), 0)
        }
        alice.api.updateSpace(feed.id, feedVisibility = dev.synckit.protocol.model.FeedVisibility.PUBLIC)
        alice.sync()
        assertTrue(alice.db.products().all().none { it.id.startsWith("fc_") }) // her own feed's copies stay out of her tables

        val carolsMilk = carol.catalog.saveProduct(Product("", "Leche", barcodes = listOf("8410000000$tag")))
        val published = carol.api.feeds().feeds.single { it.spaceId == feed.id }
        Spaces.markFeed(carol.sdb, dev.synckit.protocol.model.Space(
            id = published.spaceId, kind = dev.synckit.protocol.model.SpaceKind.SHARED, name = published.name,
            feedVisibility = published.visibility, owner = published.owner, subscribed = true,
        ))
        carol.api.subscribe(feed.id)
        carol.sync()
        val remote = SyncRemoteCatalog.read(carol.sdb, "carol$tag")
        assertEquals(listOf(199L), remote.prices.map { it.cents })
        assertTrue(carol.db.products().all().none { it.id.startsWith("fc_") })
        val snapshot = app.example.pricetracker.Snapshot(
            listOf(Product(carolsMilk, "Leche", barcodes = listOf("8410000000$tag"))), emptyList(), emptyList(),
            app.example.pricetracker.data.repo.Settings(), LocalDate.now(), remote,
        )
        assertEquals(199L, snapshot.headline(carolsMilk)?.cents)
        assertEquals("Shop (alice$tag)", snapshot.storeName(snapshot.headline(carolsMilk)?.storeId))
        val totals = app.example.pricetracker.domain.ListCalculator.calculate(
            listOf(app.example.pricetracker.domain.ListItem(carolsMilk, 2)), snapshot.currentByProduct,
        )
        assertEquals(398L, totals.bestSplitCents)

        // Unfollowing removes them.
        carol.api.unsubscribe(feed.id)
        carol.sync()
        assertTrue(SyncRemoteCatalog.read(carol.sdb, "carol$tag").prices.isEmpty())

        // Unpublishing alone (rules untouched) makes the server drop the copies; the rule stays for next time.
        fun copies(p: Phone) = p.sdb.query("SELECT COUNT(*) FROM pt_feed_record WHERE space_id = ?", arrayOf(feed.id)).use { it.moveToFirst(); it.getInt(0) }
        alice.sync()
        assertTrue(copies(alice) > 0)
        alice.api.updateSpace(feed.id, feedVisibility = dev.synckit.protocol.model.FeedVisibility.NONE)
        alice.sync()
        assertEquals(0, copies(alice))
        assertEquals(listOf(rule.id), FeedRules.all(alice.sdb).map { it.id })
    }

    private inline fun androidx.sqlite.db.SupportSQLiteDatabase.inTransactionCompat(block: androidx.sqlite.db.SupportSQLiteDatabase.() -> Unit) {
        beginTransaction()
        try { block(); setTransactionSuccessful() } finally { endTransaction() }
    }
}
