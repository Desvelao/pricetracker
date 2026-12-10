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
import dev.synckit.android.Outbox
import dev.synckit.android.RemoteRecord
import dev.synckit.protocol.model.AttachmentRef
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Role
import dev.synckit.protocol.model.Space
import dev.synckit.protocol.model.SpaceKind
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Household moves, feed routing and feed rules, on an in-memory database. */
@RunWith(RobolectricTestRunner::class)
class SharingSyncTest {
    private class Time : TimeSource {
        var now = 1_000L
        override fun nowMillis() = now++
        override fun today(): LocalDate = LocalDate.of(2026, 12, 4)
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = Time()
    private val sdb get() = db.openHelper.writableDatabase
    private lateinit var drain: OutboxDrain
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private lateinit var lists: ListRepository
    private val host = object : SyncHost {
        override val personalSpaceId = "personal"
        override val deviceName = "test"
        override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String) = AttachmentRef("0".repeat(64), name)
        override fun notifyChanged() = Unit
    }

    @Before fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        SyncMeta.create(sdb)
        val repo = SyncRepository(db, time)
        repo.enable()
        drain = OutboxDrain(db, repo, PhotoStore(context, db.products(), time), host)
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        lists = ListRepository(db.lists(), time, db)
    }

    @After fun tearDown() = db.close()

    private fun space(id: String, owner: String, feed: Boolean) = Space(
        id = id, kind = SpaceKind.SHARED, name = id, feedVisibility = if (feed) FeedVisibility.PUBLIC else FeedVisibility.NONE,
        owner = owner, subscribed = feed, role = if (feed) null else Role.EDITOR,
    )

    private fun remote(type: String, id: String, space: String, fields: Map<String, Any?>) = RemoteRecord(
        type, id, space, 5,
        JsonObject(fields.mapValues { (_, v) -> when (v) { is Number -> JsonPrimitive(v); is String -> JsonPrimitive(v); else -> JsonPrimitive(v as Boolean?) } }),
        emptyList(), "alice",
    )

    @Test fun feedRecordsStayOutOfTheAppTablesAndBecomeRemotePrices() {
        Spaces.refresh(sdb, listOf(space("feed", "alice", feed = true), space("home", "me", feed = false)), me = "me")
        val adapters = TableAdapter.all(time).associateBy { it.type }
        adapters.getValue("product").applyRemote(sdb, remote("product", "fc_m", "feed", mapOf("id" to "fc_m", "name" to "Leche", "createdAt" to 1, "updatedAt" to 1)))
        adapters.getValue("store").applyRemote(sdb, remote("store", "fc_s", "feed", mapOf("id" to "fc_s", "name" to "Mercadona", "createdAt" to 1, "updatedAt" to 1)))
        adapters.getValue("barcode").applyRemote(sdb, remote("barcode", "fc_b", "feed", mapOf("id" to "fc_b", "productId" to "fc_m", "code" to "841", "createdAt" to 1, "updatedAt" to 1)))
        adapters.getValue("price").applyRemote(sdb, remote("price", "fc_p", "feed", mapOf(
            "id" to "fc_p", "productId" to "fc_m", "storeId" to "fc_s", "cents" to 79, "currency" to "EUR", "recordedOn" to 20_000,
            "createdAt" to 1, "updatedAt" to 1, "recordedBy" to "alice",
        )))
        runBlocking { assertNull(db.products().get("fc_m")) }
        assertEquals(5L to "feed", adapters.getValue("price").meta(sdb, "fc_p"))

        val state = SyncRemoteCatalog.read(sdb, me = "me")
        assertEquals(listOf("841"), state.products.single().barcodes)
        assertEquals("alice", state.prices.single().author)
        assertEquals("Mercadona", state.stores.single().name)
        // This account's own feed is not "remote" to it.
        assertTrue(SyncRemoteCatalog.read(sdb, me = "alice").prices.isEmpty())

        // Unfollowing (the space disappears) clears it.
        adapters.values.forEach { it.deleteSpace(sdb, "feed") }
        assertTrue(SyncRemoteCatalog.read(sdb, me = "me").products.isEmpty())
    }

    @Test fun onlyListsInAHouseholdAreLabelledWithItsName() {
        Spaces.refresh(sdb, listOf(space("feed", "alice", feed = true), space("Home", "alice", feed = false)), me = "me")
        val adapter = TableAdapter.all(time).single { it.type == "list" }
        fun list(id: String, space: String) =
            adapter.applyRemote(sdb, remote("list", id, space, mapOf("id" to id, "name" to id, "createdAt" to 1, "updatedAt" to 1)))
        list("shared", "Home")
        list("mine", "personal")
        list("fromFeed", "feed")
        assertEquals(mapOf("shared" to "Home"), Spaces.listHouseholds(sdb))
    }

    @Test fun sharingAListMovesItsClosureFromThePersonalSpace() = runBlocking {
        val pid = catalog.saveProduct(Product("", "Milk", barcodes = listOf("841")))
        val sid = catalog.saveStore(Store("", "Shop"))
        prices.add(pid, sid, 150, "EUR", LocalDate.of(2026, 12, 4))
        val other = catalog.saveProduct(Product("", "Rice"))
        val list = lists.create("Weekly")
        lists.addItem(list, pid, 1)
        drain.drain()

        val closure = Sharing.closure(sdb, listOf("list" to list))
        val types = closure.groupBy({ it.first }, { it.second })
        assertEquals(setOf("list", "item", "product", "price", "barcode", "store"), types.keys)
        assertTrue(other !in types.getValue("product"))

        assertEquals(closure.size, Sharing.move(sdb, closure, "personal", "home"))
        val out = Outbox.pending(sdb).associateBy { it.type to it.id }
        assertEquals("home", out.getValue("list" to list).spaceId)
        assertEquals("home", out.getValue("product" to pid).spaceId)
        assertEquals("personal", out.getValue("product" to other).spaceId)
        // A later edit is filed under the new space.
        catalog.setFavourite(pid, true)
        drain.drain()
        assertEquals("home", Outbox.pending(sdb).first { it.type == "product" && it.id == pid }.spaceId)
        // Moving again changes nothing (already there).
        assertEquals(0, Sharing.move(sdb, closure, "personal", "home"))
    }

    @Test fun feedRulesArriveAndTheirFeedSpaceCountsAsAFeed() {
        val adapter = FeedRuleAdapter()
        val rule = FeedRule("r1", "myfeed", "store", "s1")
        adapter.applyRemote(sdb, RemoteRecord("feed_rule", "r1", "personal", 3, FeedRuleAdapter.payload(rule, 1, deleted = false), emptyList(), "me"))
        assertEquals(listOf(rule), FeedRules.all(sdb))
        // My own feed space (named by a rule) is a feed: its copies never land in my tables.
        Spaces.refresh(sdb, listOf(space("myfeed", "me", feed = false)), me = "me")
        assertTrue(Spaces.isFeed(sdb, "myfeed"))
        adapter.applyRemote(sdb, RemoteRecord("feed_rule", "r1", "personal", 4, FeedRuleAdapter.payload(rule, 2, deleted = true), emptyList(), "me"))
        assertTrue(FeedRules.all(sdb).isEmpty())
    }

    @Test fun severalOwnFeedsAreRememberedEvenWhenNewEmptyAndUnpublished() {
        // A feed just created has no rule and is not published: without a note it would look like a household.
        Feeds.addOwn(sdb, "f1"); Feeds.addOwn(sdb, "f2")
        Spaces.refresh(sdb, listOf(space("f1", "me", feed = false), space("f2", "me", feed = false), space("home", "me", feed = false)), me = "me")
        assertTrue(Spaces.isFeed(sdb, "f1") && Spaces.isFeed(sdb, "f2"))
        assertTrue(!Spaces.isFeed(sdb, "home"))

        FeedRules.write(sdb, FeedRule("r1", "f1", "product", "p1"), deleted = false, serverSeq = 1, spaceId = "personal")
        FeedRules.write(sdb, FeedRule("r2", "f2", "all", null), deleted = false, serverSeq = 1, spaceId = "personal")
        FeedRules.write(sdb, FeedRule("r3", "gone", "all", null), deleted = false, serverSeq = 1, spaceId = "personal")
        val setup = Feeds.setup(sdb)
        assertEquals(setOf("f1", "f2"), setup.feeds.map { it.id }.toSet())
        assertEquals(setOf("r1", "r2"), setup.rules.map { FeedRules.all(sdb).first { r -> r.feedSpaceId == it.feedId && r.kind == it.kind }.id }.toSet())

        // Deleting one feed forgets it only.
        Feeds.removeOwn(sdb, "f1")
        assertTrue("f1" in Feeds.ownIds(sdb)) // still named by its rule until the server switches the rule off
        FeedRules.write(sdb, FeedRule("r1", "f1", "product", "p1"), deleted = true, serverSeq = 2, spaceId = "personal")
        assertEquals(setOf("f2", "gone"), Feeds.ownIds(sdb))
    }

    @Test fun theSingleFeedOfOlderVersionsIsStillOwned() {
        SyncMeta.setState(sdb, "my_feed_space", "old")
        assertEquals(setOf("old"), Feeds.ownIds(sdb))
        Feeds.removeOwn(sdb, "old")
        assertTrue(Feeds.ownIds(sdb).isEmpty())
    }
}
