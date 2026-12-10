package app.example.pricetracker.server

import dev.synckit.protocol.model.AddMemberRequest
import dev.synckit.protocol.model.CreateSpaceRequest
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Role
import dev.synckit.protocol.model.Space
import dev.synckit.protocol.model.SyncRecord
import dev.synckit.protocol.model.UpdateSpaceRequest
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Household spaces (references follow) and price feeds (server-side copies). */
class SharingFeedsTest {

    private suspend fun Device.createSpace(name: String): Space = ok(HttpMethod.Post, "/api/spaces", CreateSpaceRequest(name = name))

    private suspend fun Device.catalogue(product: String, store: String, barcode: String? = null) {
        push(
            change("product", product) { put("name", "Milk $product"); put("createdAt", 1L); put("updatedAt", 1L) },
            change("store", store) { put("name", "Store $store"); put("createdAt", 1L); put("updatedAt", 1L) },
        ).also { assertTrue(it.rejected.isEmpty(), it.rejected.toString()) }
        if (barcode != null) push(change("barcode", "b-$product") { put("productId", product); put("code", barcode); put("createdAt", 1L); put("updatedAt", 1L) })
    }

    private suspend fun Device.live(): Map<String, SyncRecord> = pullAll().filter { !it.deleted }.associateBy { it.id }

    @Test
    fun sharingAListBringsItsItemsProductsPricesStoresAndBarcodes() = withServer {
        val alice = register("alice")
        alice.catalogue("p1", "s1", barcode = "841")
        val listSeq = alice.push(
            alice.change("price", "r1") { price("p1", "s1", 150) },
            alice.change("list", "l1") { put("name", "Weekly") },
            alice.change("item", "i1") { put("listId", "l1"); put("productId", "p1") },
        ).accepted.first { it.id == "l1" }.serverSeq
        alice.catalogue("p2", "s2") // not on the list: stays personal
        val home = alice.createSpace("Home")
        alice.push(alice.change("list", "l1", space = home.id, baseSeq = listSeq) {})

        val records = alice.live()
        for (id in listOf("l1", "i1", "p1", "r1", "s1", "b-p1")) assertEquals(home.id, records.getValue(id).spaceId, id)
        assertEquals(alice.personal, records.getValue("p2").spaceId)
        assertEquals(alice.personal, records.getValue("s2").spaceId)
    }

    @Test
    fun aNewItemInAHouseholdPullsInItsProductButNeverSomeoneElses() = withServer {
        val alice = register("alice")
        val bob = register("bob")
        val home = alice.createSpace("Home")
        alice.ok<dev.synckit.protocol.model.Member>(HttpMethod.Post, "/api/spaces/${home.id}/members", AddMemberRequest("bob", Role.EDITOR))
        alice.push(alice.change("list", "l1", space = home.id) { put("name", "Weekly") })
        bob.catalogue("bp", "bs")
        alice.catalogue("ap", "as")
        // Bob adds his own product to the shared list: it moves in. An item pointing at Alice's personal product
        // pushed by Bob does not move Alice's product.
        bob.push(
            bob.change("item", "i1", space = home.id) { put("listId", "l1"); put("productId", "bp") },
            bob.change("item", "i2", space = home.id) { put("listId", "l1"); put("productId", "ap") },
        )
        val seen = bob.live()
        assertEquals(home.id, seen.getValue("bp").spaceId)
        assertNull(seen["ap"]) // still in Alice's personal space, invisible to Bob
        assertEquals(alice.personal, alice.live().getValue("ap").spaceId)
    }

    @Test
    fun feedRulesCopyMatchingPricesAndFollowersSeeOnlyTheCopies() = withServer {
        val alice = register("alice")
        val feed = alice.createSpace("Alice's prices")
        alice.catalogue("p1", "s1", barcode = "841")
        alice.catalogue("p2", "s2")
        alice.push(
            alice.change("price", "r1") { price("p1", "s1", 150) },
            alice.change("price", "r2") { price("p2", "s2", 90) },
        )
        alice.push(alice.change("feed_rule", "rule1") { put("feedSpaceId", feed.id); put("kind", "store"); put("targetId", "s1") })
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.PUBLIC))

        val bob = register("bob")
        bob.noContent(HttpMethod.Post, "/api/feeds/${feed.id}/subscribe")
        val copies = bob.live().values.filter { it.spaceId == feed.id }
        val r1 = Feeds.copyId(feed.id, "r1")
        val p1 = Feeds.copyId(feed.id, "p1")
        assertEquals(setOf(r1, p1, Feeds.copyId(feed.id, "s1"), Feeds.copyId(feed.id, "b-p1")), copies.map { it.id }.toSet())
        val price = copies.single { it.id == r1 }
        assertEquals(p1, price.fields["productId"]!!.jsonPrimitive.content)
        assertEquals("r1", price.fields["sourceId"]!!.jsonPrimitive.content)
        assertEquals("841", copies.single { it.type == "barcode" }.fields["code"]!!.jsonPrimitive.content)

        // A new price at the store is copied; editing the product updates its copy.
        alice.push(alice.change("price", "r3") { price("p1", "s1", 140) })
        val productSeq = alice.live().getValue("p1").serverSeq
        alice.push(alice.change("product", "p1", baseSeq = productSeq) { put("name", "Oat milk") })
        val after = bob.live()
        assertTrue(Feeds.copyId(feed.id, "r3") in after)
        assertEquals("Oat milk", after.getValue(p1).fields["name"]!!.jsonPrimitive.content)

        // Deleting the rule removes the copies.
        val ruleSeq = alice.live().getValue("rule1").serverSeq
        alice.push(alice.change("feed_rule", "rule1", baseSeq = ruleSeq) { put("deletedAt", 1_700_000_000_005L) })
        assertTrue(bob.live().values.none { it.spaceId == feed.id })
    }

    @Test
    fun aSoftDeletedPriceLeavesTheFeedAndAnAllRuleTakesEverything() = withServer {
        val alice = register("alice")
        val feed = alice.createSpace("Feed")
        alice.catalogue("p1", "s1")
        val seq = alice.push(alice.change("price", "r1") { price("p1", "s1", 150) }).accepted.single().serverSeq
        alice.push(alice.change("feed_rule", "all") { put("feedSpaceId", feed.id); put("kind", "all") })
        assertTrue(Feeds.copyId(feed.id, "r1") !in alice.live()) // not published yet: no copies
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.MEMBERS))
        assertTrue(Feeds.copyId(feed.id, "r1") in alice.live())
        alice.push(alice.change("price", "r1", baseSeq = seq) { put("deletedAt", 1_700_000_000_009L) })
        val copy = alice.live().getValue(Feeds.copyId(feed.id, "r1"))
        assertTrue(copy.fields["deletedAt"] != null && copy.fields["deletedAt"] !is JsonNull)
    }

    @Test
    fun rulesMustLiveInThePersonalSpaceAndPointAtYourOwnSharedSpace() = withServer {
        val alice = register("alice")
        val bob = register("bob")
        val bobs = bob.createSpace("Bob's")
        val mine = alice.createSpace("Mine")
        val res = alice.push(
            alice.change("feed_rule", "foreign") { put("feedSpaceId", bobs.id); put("kind", "all") },
            alice.change("feed_rule", "personal") { put("feedSpaceId", alice.personal); put("kind", "all") },
            alice.change("feed_rule", "kind") { put("feedSpaceId", mine.id); put("kind", "everything") },
            alice.change("feed_rule", "target") { put("feedSpaceId", mine.id); put("kind", "store") },
            alice.change("feed_rule", "ok") { put("feedSpaceId", mine.id); put("kind", "all") },
        )
        assertEquals(listOf("ok"), res.accepted.map { it.id })
        assertEquals(4, res.rejected.size)
    }

    @Test
    fun unpublishingDropsTheCopiesKeepsTheRulesAndRepublishingRestoresThem() = withServer {
        val alice = register("alice")
        val feed = alice.createSpace("Feed")
        alice.catalogue("p1", "s1")
        alice.push(alice.change("price", "r1") { price("p1", "s1", 150) })
        alice.push(alice.change("feed_rule", "all") { put("feedSpaceId", feed.id); put("kind", "all") })
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.PUBLIC))
        val copy = Feeds.copyId(feed.id, "r1")
        assertTrue(copy in alice.live())

        // Unpublished by any client (here without touching the rules): the server drops the copies.
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.NONE))
        val off = alice.live()
        assertTrue(copy !in off)
        assertTrue("all" in off) // the rule (the owner's choice) stays
        // A new price while unpublished is not copied.
        alice.push(alice.change("price", "r2") { price("p1", "s1", 140) })
        assertTrue(Feeds.copyId(feed.id, "r2") !in alice.live())

        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${feed.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.PUBLIC))
        val on = alice.live()
        assertTrue(copy in on && Feeds.copyId(feed.id, "r2") in on)
    }

    @Test
    fun aUserCanKeepSeveralFeedsEachWithItsOwnRulesAndCopies() = withServer {
        val alice = register("alice")
        val one = alice.createSpace("Dairy")
        val two = alice.createSpace("Bakery")
        alice.catalogue("p1", "s1")
        alice.catalogue("p2", "s2")
        alice.push(
            alice.change("price", "r1") { price("p1", "s1", 150) },
            alice.change("price", "r2") { price("p2", "s2", 90) },
        )
        alice.push(
            alice.change("feed_rule", "ruleOne") { put("feedSpaceId", one.id); put("kind", "product"); put("targetId", "p1") },
            alice.change("feed_rule", "ruleTwo") { put("feedSpaceId", two.id); put("kind", "product"); put("targetId", "p2") },
        )
        for (f in listOf(one, two)) alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${f.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.PUBLIC))
        val live = alice.live()
        assertTrue(Feeds.copyId(one.id, "r1") in live && Feeds.copyId(two.id, "r1") !in live)
        assertTrue(Feeds.copyId(two.id, "r2") in live && Feeds.copyId(one.id, "r2") !in live)

        // Unpublishing one feed leaves the other untouched.
        alice.ok<Space>(HttpMethod.Patch, "/api/spaces/${one.id}", UpdateSpaceRequest(feedVisibility = FeedVisibility.NONE))
        val after = alice.live()
        assertTrue(Feeds.copyId(one.id, "r1") !in after && Feeds.copyId(two.id, "r2") in after)

        // Deleting one feed switches off only its rules.
        alice.call(HttpMethod.Delete, "/api/spaces/${two.id}")
        val rules = alice.pullAll().filter { it.type == "feed_rule" }.associateBy { it.id }
        fun SyncRecord.off() = fields["deletedAt"].let { it != null && it !is JsonNull }
        assertTrue(rules.getValue("ruleTwo").off() && !rules.getValue("ruleOne").off())
    }

    @Test
    fun aRuleCannotBeMovedToAnotherFeed() = withServer {
        val alice = register("alice")
        val one = alice.createSpace("One")
        val two = alice.createSpace("Two")
        val seq = alice.push(alice.change("feed_rule", "r") { put("feedSpaceId", one.id); put("kind", "all") }).accepted.single().serverSeq
        val res = alice.push(alice.change("feed_rule", "r", baseSeq = seq) { put("feedSpaceId", two.id); put("kind", "all") })
        assertEquals(1, res.rejected.size)
    }

    @Test
    fun deletingTheFeedSpaceSwitchesItsRulesOff() = withServer {
        val alice = register("alice")
        val feed = alice.createSpace("Feed")
        alice.push(alice.change("feed_rule", "all") { put("feedSpaceId", feed.id); put("kind", "all") })
        alice.call(HttpMethod.Delete, "/api/spaces/${feed.id}")
        val rule = alice.pullAll().single { it.id == "all" }
        assertTrue(rule.fields["deletedAt"].let { it != null && it !is JsonNull })
    }
}
