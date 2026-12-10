package app.example.pricetracker.server

import dev.synckit.protocol.model.CreateSpaceRequest
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Space
import dev.synckit.protocol.model.UpdateSpaceRequest
import dev.synckit.server.db.queryOne
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The app's own rules on top of synckit (synckit's core behaviour has its own tests in ../synckit). */
class PriceTrackerServerTest {

    private fun Harness.indexed(): Long = kit.db.read { c -> c.queryOne("SELECT COUNT(*) FROM price_index") { it.getLong(1) } } ?: 0

    private suspend fun Device.catalogue(space: String = personal, product: String = "p1", store: String = "s1", barcode: String? = null) {
        push(
            change("product", product, space) { put("name", "Milk $product"); put("createdAt", 1L); put("updatedAt", 1L) },
            change("store", store, space) { put("name", "Store $store"); put("createdAt", 1L); put("updatedAt", 1L) },
        ).also { assertTrue(it.rejected.isEmpty(), it.rejected.toString()) }
        if (barcode != null) push(change("barcode", "b-$product", space) { put("productId", product); put("code", barcode) })
    }

    private suspend fun Device.createSpace(name: String): Space = ok(HttpMethod.Post, "/api/spaces", CreateSpaceRequest(name = name))

    @Test
    fun invalidRowsAreRejectedAndValidOnesAccepted() = withServer {
        val alice = register("alice")
        val res = alice.push(
            alice.change("price", "ok") { price("p1", "s1", 199) },
            alice.change("price", "zero") { price("p1", "s1", 0) },
            alice.change("price", "currency") { price("p1", "s1", 100); put("currency", "EURO") },
            alice.change("price", "day") { price("p1", "s1", 100); put("recordedOn", 5_000_000L) },
            alice.change("purchase", "total") { put("storeId", "s1"); put("totalCents", -1L); put("dateEpochDay", 1L) },
            alice.change("purchase_line", "line") { put("purchaseId", "x"); put("lineCents", Validation.MAX_CENTS + 1) },
            alice.change("product", "future") { put("name", "x"); put("updatedAt", System.currentTimeMillis() + 3 * 86_400_000L) },
            alice.change("product", "deleted") { put("name", "x"); put("deletedAt", 0L) },
            alice.change("tag", "huge") { put("tag", "x".repeat(Validation.MAX_PAYLOAD_CHARS)) },
            alice.change("list", "generic") { put("title", "no app fields") },
        )
        assertEquals(setOf("ok", "generic"), res.accepted.map { it.id }.toSet())
        assertEquals(setOf("zero", "currency", "day", "total", "line", "future", "deleted", "huge"), res.rejected.map { it.id }.toSet())
    }

    @Test
    fun sharedSettingsAreValidatedAndStayInThePersonalSpace() = withServer {
        val alice = register("alice")
        val res = alice.push(
            alice.change("prefs", "prefs_ok") { put("currency", "USD"); put("staleDays", 30); put("defaultAfterTrip", "KEEP") },
            alice.change("prefs", "prefs_partial") { put("staleDays", 7) },
            alice.change("prefs", "prefs_currency") { put("currency", "usd") },
            alice.change("prefs", "prefs_days") { put("staleDays", 0) },
            alice.change("prefs", "prefs_trip") { put("defaultAfterTrip", "LATER") },
        )
        assertEquals(setOf("prefs_ok", "prefs_partial"), res.accepted.map { it.id }.toSet())
        assertEquals(setOf("prefs_currency", "prefs_days", "prefs_trip"), res.rejected.map { it.id }.toSet())
        // Not shareable: a household cannot hold it.
        val home = alice.createSpace("Home")
        assertEquals(listOf("prefs_shared"), alice.push(alice.change("prefs", "prefs_shared", home.id) { put("staleDays", 5) }).rejected.map { it.id })
    }

    @Test
    fun aTickWinsOverAConcurrentUntickButAPlainUntickSyncs() = withServer {
        val alice = register("alice")
        val base = alice.push(alice.change("item", "i1") { put("listId", "l1"); put("productId", "p1"); put("ticked", false); put("quantity", 1) })
            .accepted.single().serverSeq
        alice.push(alice.change("item", "i1", baseSeq = base) { put("ticked", true) })
        // Another phone, still on the first copy, unticks and changes the quantity.
        val merged = alice.push(alice.change("item", "i1", baseSeq = base) { put("ticked", false); put("quantity", 3) }).accepted.single()
        val item = alice.pullAll().single { it.id == "i1" }
        assertTrue(item.fields["ticked"]!!.jsonPrimitive.boolean)
        assertEquals("3", item.fields["quantity"]!!.jsonPrimitive.content)
        // Unticking on the latest copy is not a conflict.
        alice.push(alice.change("item", "i1", baseSeq = merged.serverSeq.coerceAtLeast(item.serverSeq)) { put("ticked", false) })
        assertEquals(false, alice.pullAll().single { it.id == "i1" }.fields["ticked"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun recordedByIsStampedByTheServerOnCreateOnly() = withServer {
        val alice = register("alice")
        val seq = alice.push(alice.change("price", "r1") { price("p1", "s1", 150); put("recordedBy", "mallory"); put("deviceName", "Pixel") })
            .accepted.single().serverSeq
        var rec = alice.pullAll().single { it.id == "r1" }
        assertEquals("alice", rec.fields["recordedBy"]!!.jsonPrimitive.content)
        assertEquals("Pixel", rec.fields["deviceName"]!!.jsonPrimitive.content)
        alice.push(alice.change("price", "r1", baseSeq = seq) { put("cents", 160L) })
        rec = alice.pullAll().single { it.id == "r1" }
        assertEquals("alice", rec.fields["recordedBy"]!!.jsonPrimitive.content)
        assertEquals("160", rec.fields["cents"]!!.jsonPrimitive.content)
    }

    @Test
    fun thePriceIndexFollowsCreatesSoftDeletesDeletesAndSpaceDeletion() = withServer {
        val alice = register("alice")
        val s1 = alice.push(alice.change("price", "r1") { price("p1", "s1", 100) }).accepted.single().serverSeq
        alice.push(alice.change("price", "r2") { price("p1", "s2", 120) })
        assertEquals(2, indexed())
        // The app's soft delete is a deletedAt field.
        alice.push(alice.change("price", "r1", baseSeq = s1) { put("deletedAt", 1_700_000_000_001L) })
        assertEquals(1, indexed())
        // Reviving it (deletedAt back to null) indexes it again.
        val s1b = alice.pullAll().single { it.id == "r1" }.serverSeq
        alice.push(alice.change("price", "r1", baseSeq = s1b) { put("deletedAt", JsonNull) })
        assertEquals(2, indexed())
        // A synckit delete.
        val s2 = alice.pullAll().single { it.id == "r2" }.serverSeq
        alice.push(alice.change("price", "r2", baseSeq = s2, deleted = true))
        assertEquals(1, indexed())
        // Deleting a shared space drops its prices from the index.
        val shared = alice.createSpace("Household")
        alice.push(alice.change("price", "r3", space = shared.id) { price("p1", "s1", 90) })
        assertEquals(2, indexed())
        alice.noContent(HttpMethod.Delete, "/api/spaces/${shared.id}")
        assertEquals(1, indexed())
        // Reindex rebuilds the same rows.
        kit.db.tx { c -> c.createStatement().use { it.execute("DELETE FROM price_index") } }
        assertEquals(1, PriceIndex.rebuild(kit.db))
        assertEquals(1, indexed())
    }

    @Test
    fun sharingAListMovesItsItems() = withServer {
        val alice = register("alice")
        val listSeq = alice.push(
            alice.change("list", "l1") { put("name", "Weekly") },
            alice.change("item", "i1") { put("listId", "l1"); put("productId", "p1") },
            alice.change("item", "i2") { put("listId", "l1"); put("productId", "p2") },
            alice.change("item", "other") { put("listId", "l2"); put("productId", "p3") },
        ).accepted.first { it.id == "l1" }.serverSeq
        val shared = alice.createSpace("Family")
        alice.push(alice.change("list", "l1", space = shared.id, baseSeq = listSeq) {})
        val records = alice.pullAll().filter { !it.deleted }.associateBy { it.id }
        assertEquals(shared.id, records.getValue("l1").spaceId)
        assertEquals(shared.id, records.getValue("i1").spaceId)
        assertEquals(shared.id, records.getValue("i2").spaceId)
        assertEquals(alice.personal, records.getValue("other").spaceId)
    }

    @Test
    fun cheapestStoreSkipsExpiredOffersAndDeletedStores() = withServer {
        val alice = register("alice")
        alice.catalogue(product = "p1", store = "s1")
        alice.catalogue(product = "p1", store = "s2")
        alice.catalogue(product = "p1", store = "s3")
        alice.push(
            alice.change("price", "a") { price("p1", "s1", 150, TODAY.minusDays(10)) },
            // An offer at s1 that ended yesterday: the regular 150 applies again.
            alice.change("price", "b") { price("p1", "s1", 80, TODAY.minusDays(3), offerEnd = TODAY.minusDays(1)) },
            alice.change("price", "c") { price("p1", "s2", 140, TODAY.minusDays(20)) },
            alice.change("price", "d") { price("p1", "s2", 130, TODAY.minusDays(2)) },
        )
        var res: CheapestStoreResponse = alice.ok(HttpMethod.Get, "/stats/cheapest-store")
        assertEquals(TODAY.toEpochDay(), res.today)
        val best = res.prices.single()
        assertEquals("s2", best.storeId)
        assertEquals(130, best.cents)
        assertEquals("Store s2", best.storeName)
        assertEquals("Milk p1", best.productName)
        // A cheaper price at a deleted store does not count.
        alice.push(alice.change("price", "e") { price("p1", "s3", 50) })
        val storeSeq = alice.pullAll().single { it.id == "s3" }.serverSeq
        alice.push(alice.change("store", "s3", baseSeq = storeSeq) { put("deletedAt", 1_700_000_000_002L) })
        res = alice.ok(HttpMethod.Get, "/stats/cheapest-store")
        assertEquals("s2", res.prices.single().storeId)
        // Another user sees none of it.
        val bob = register("bob")
        assertTrue(bob.ok<CheapestStoreResponse>(HttpMethod.Get, "/stats/cheapest-store").prices.isEmpty())
    }

    @Test
    fun followersSeeFeedPricesWithBarcodesUntilTheyUnfollow() = withServer {
        val alice = register("alice")
        val feed = alice.createSpace("Alice's prices")
        alice.catalogue(space = feed.id, product = "p1", store = "s1", barcode = "8410000000001")
        alice.push(alice.change("price", "f1", space = feed.id) { price("p1", "s1", 99) })
        // A private price stays private.
        alice.catalogue(product = "p2", store = "s2")
        alice.push(alice.change("price", "priv") { price("p2", "s2", 10) })
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.PUBLIC))

        val bob = register("bob")
        assertTrue(bob.ok<FeedPricesResponse>(HttpMethod.Get, "/feeds/prices").prices.isEmpty())
        bob.noContent(HttpMethod.Post, "/api/feeds/${feed.id}/subscribe")
        val prices = bob.ok<FeedPricesResponse>(HttpMethod.Get, "/feeds/prices").prices
        val p = prices.single()
        assertEquals(99L, p.cents)
        assertEquals(listOf("8410000000001"), p.barcodes)
        assertEquals("alice", p.recordedBy)
        assertEquals("Milk p1", p.productName)
        // Followed feeds count for the follower's cheapest-store stats too.
        assertEquals(feed.id, bob.ok<CheapestStoreResponse>(HttpMethod.Get, "/stats/cheapest-store").prices.single().spaceId)

        bob.noContent(HttpMethod.Delete, "/api/feeds/${feed.id}/subscribe")
        assertTrue(bob.ok<FeedPricesResponse>(HttpMethod.Get, "/feeds/prices").prices.isEmpty())
        // Unpublishing hides it even from a lingering subscription.
        bob.noContent(HttpMethod.Post, "/api/feeds/${feed.id}/subscribe")
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.NONE))
        assertTrue(bob.ok<FeedPricesResponse>(HttpMethod.Get, "/feeds/prices").prices.isEmpty())
    }

    @Test
    fun cheapestStoreForAnUnknownSpaceIs404() = withServer {
        val alice = register("alice")
        val res = alice.call(HttpMethod.Get, "/stats/cheapest-store?spaceId=nope")
        assertEquals(404, res.status.value)
    }
}
