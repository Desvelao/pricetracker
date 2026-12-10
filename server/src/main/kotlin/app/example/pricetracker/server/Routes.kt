package app.example.pricetracker.server

import dev.synckit.server.db.query
import dev.synckit.server.http.syncUser
import dev.synckit.server.http.synckit
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable
import java.sql.Connection

@Serializable
data class CheapestPrice(
    val spaceId: String, val productId: String, val productName: String?, val storeId: String, val storeName: String?,
    val cents: Long, val currency: String?, val recordedOn: Long, val isOffer: Boolean,
)

@Serializable
data class CheapestStoreResponse(val today: Long, val prices: List<CheapestPrice>)

@Serializable
data class FeedPrice(
    val spaceId: String, val productId: String, val productName: String?, val barcodes: List<String>,
    val storeId: String, val storeName: String?, val cents: Long, val currency: String?, val recordedOn: Long,
    val isOffer: Boolean, val recordedBy: String?,
)

@Serializable
data class FeedPricesResponse(val today: Long, val prices: List<FeedPrice>)

@Serializable
private data class RouteError(val error: String)

private const val DAY_MILLIS = 86_400_000L

/** Spaces the user is a member of (personal and shared). */
private fun memberSpaces(c: Connection, userId: String): List<String> =
    c.query("SELECT space_id FROM space_members WHERE user_id = ?", userId) { it.getString(1) }

/** Feeds the user follows that are still published. */
private fun followedFeeds(c: Connection, userId: String): List<String> =
    c.query(
        """SELECT f.space_id FROM feed_subscriptions f JOIN spaces s ON s.id = f.space_id
           WHERE f.user_id = ? AND s.feed_visibility <> 'none'""",
        userId,
    ) { it.getString(1) }

/** Live barcodes per product id, in [spaceIds]. */
private fun barcodes(c: Connection, spaceIds: List<String>): Map<String, List<String>> =
    if (spaceIds.isEmpty()) emptyMap() else c.query(
        """SELECT payload ->> 'productId', payload ->> 'code' FROM records
           WHERE type = 'barcode' AND NOT deleted AND space_id = ANY(?)
             AND COALESCE(jsonb_typeof(payload -> 'deletedAt'), 'null') = 'null'
             AND jsonb_typeof(payload -> 'code') = 'string'
           ORDER BY 2""",
        spaceIds,
    ) { it.getString(1) to it.getString(2) }.filter { it.first != null }.groupBy({ it.first }, { it.second })

/** The app's own routes, outside /api. Authenticated with a synckit access token. */
fun Route.priceTrackerRoutes() {
    /**
     * The cheapest store for every product in the caller's spaces and followed feeds (optionally one space): the
     * lowest current price, ties broken by the newer record, then the store id.
     */
    get("/stats/cheapest-store") {
        val user = call.syncUser()
        val kit = call.synckit
        val today = Math.floorDiv(kit.now(), DAY_MILLIS)
        val only = call.request.queryParameters["spaceId"]
        val result = kit.db.read { c ->
            val visible = (memberSpaces(c, user.userId) + followedFeeds(c, user.userId)).distinct()
            val spaces = if (only == null) visible else visible.filter { it == only }
            if (only != null && spaces.isEmpty()) return@read null
            PriceIndex.current(c, spaces, today)
                .groupBy { it.spaceId to it.productId }
                .values.map { it.first() } // current() orders each product's rows by price
                .map { CheapestPrice(it.spaceId, it.productId, it.productName, it.storeId, it.storeName, it.cents, it.currency, it.recordedOn, it.isOffer) }
        }
        if (result == null) call.respond(HttpStatusCode.NotFound, RouteError("Space not found"))
        else call.respond(CheapestStoreResponse(today, result))
    }

    /** Current prices in the feeds the caller follows, with barcodes so the app can match its own products. */
    get("/feeds/prices") {
        val user = call.syncUser()
        val kit = call.synckit
        val today = Math.floorDiv(kit.now(), DAY_MILLIS)
        val prices = kit.db.read { c ->
            val feeds = followedFeeds(c, user.userId)
            val codes = barcodes(c, feeds)
            PriceIndex.current(c, feeds, today).map {
                FeedPrice(
                    it.spaceId, it.productId, it.productName, codes[it.productId].orEmpty(), it.storeId, it.storeName,
                    it.cents, it.currency, it.recordedOn, it.isOffer, it.recordedBy,
                )
            }
        }
        call.respond(FeedPricesResponse(today, prices))
    }
}
