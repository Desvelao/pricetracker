package app.example.pricetracker.server

import dev.synckit.server.db.query
import dev.synckit.server.db.queryOne
import dev.synckit.server.dsl.PendingWrite
import dev.synckit.server.dsl.RecordData
import dev.synckit.server.records.HookScope
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.sql.Connection

/**
 * Price feeds. A user's `feed_rule` records (in their personal space) say which of their prices go to their feed
 * space: `all`, or those of one `store`, or of one `product`. The server keeps copies of the matching prices, with
 * their product, store and barcodes, in the feed space; followers only ever read that space. Copies have
 * deterministic ids ([copyId]) so edits and deletes reach them, and they carry `sourceId`.
 */
object Feeds {
    private val json = Json

    /** One rule, as stored. */
    data class Rule(val id: String, val owner: String, val feedSpaceId: String, val kind: String, val targetId: String?)

    /** `fc_<first 8 hex of sha256(feed space)>_<original id>`: at most 48 characters for a UUID. */
    fun copyId(feedSpaceId: String, id: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(feedSpaceId.toByteArray()).joinToString("") { "%02x".format(it) }
        return "fc_${hash.take(8)}_$id"
    }

    private const val LIVE = "NOT r.deleted AND COALESCE(jsonb_typeof(r.payload -> 'deletedAt'), 'null') = 'null'"

    /** True when [spaceId] is some live rule's feed space (its records are copies: never copied again). */
    fun isFeed(c: Connection, spaceId: String): Boolean =
        c.queryOne("SELECT 1 FROM records r WHERE r.type = 'feed_rule' AND $LIVE AND r.payload ->> 'feedSpaceId' = ?", spaceId) { 1 } != null

    private fun rules(c: Connection, where: String, vararg args: Any?): List<Rule> = c.query(
        """SELECT r.id, s.owner_id, r.payload ->> 'feedSpaceId', r.payload ->> 'kind', r.payload ->> 'targetId'
           FROM records r JOIN spaces s ON s.id = r.space_id AND s.kind = 'personal'
           JOIN spaces f ON f.id = r.payload ->> 'feedSpaceId' AND f.owner_id = s.owner_id AND f.kind = 'shared'
           WHERE r.type = 'feed_rule' AND $LIVE AND $where""",
        *args,
    ) { Rule(it.getString(1), it.getString(2), it.getString(3), it.getString(4) ?: "", it.getString(5)) }

    /** Live rules of every member of [spaceId], for published feeds only (an unpublished feed holds no copies). */
    private fun rulesOfMembers(c: Connection, spaceId: String) =
        rules(c, "f.feed_visibility <> 'none' AND s.owner_id IN (SELECT user_id FROM space_members WHERE space_id = ?)", spaceId)

    private fun Rule.matches(price: RecordData) = when (kind) {
        "all" -> true
        "store" -> targetId != null && price.stringOrNull("storeId") == targetId
        "product" -> targetId != null && price.stringOrNull("productId") == targetId
        else -> false
    }

    /** A rule pushed by a client: in the pusher's personal space, pointing at a shared space the pusher owns. */
    fun HookScope.checkRule(w: PendingWrite) {
        val uid = userId ?: return
        val personal = connection.queryOne("SELECT id FROM spaces WHERE owner_id = ? AND kind = 'personal'", uid) { it.getString(1) }
        if (w.spaceId != personal) w.reject("feed_rule records live in the personal space")
        if (w.deleted) return
        val feed = w.stringOrNull("feedSpaceId") ?: w.reject("feed_rule.feedSpaceId is required")
        val ok = connection.queryOne("SELECT 1 FROM spaces WHERE id = ? AND owner_id = ? AND kind = 'shared'", feed, uid) { 1 } != null
        if (!ok) w.reject("feed_rule.feedSpaceId must be a shared space you own")
        // A rule never moves to another feed (clients add and delete rules): only the rule's own feed is rebuilt on a write.
        val before = w.previous?.stringOrNull("feedSpaceId")
        if (before != null && before != feed) w.reject("feed_rule.feedSpaceId cannot change")
        val kind = w.stringOrNull("kind")
        if (kind !in setOf("all", "store", "product")) w.reject("feed_rule.kind must be all, store or product")
        if (kind != "all" && w.stringOrNull("targetId") == null) w.reject("feed_rule.targetId is required")
    }

    // ---- copies -------------------------------------------------------------------------------------------

    private fun pick(src: JsonObject, keys: List<String>, extra: Map<String, JsonElement>): JsonObject =
        JsonObject(keys.filter { it in src }.associateWith { src.getValue(it) } + extra)

    private val productKeys = listOf("name", "brand", "packSize", "packUnit", "pricedPerUnit", "category", "createdAt", "updatedAt", "deletedAt")
    private val storeKeys = listOf("name", "createdAt", "updatedAt", "deletedAt")
    private val barcodeKeys = listOf("code", "createdAt", "updatedAt", "deletedAt")
    private val priceKeys = listOf("cents", "currency", "recordedOn", "isOffer", "offerEnd", "packSize", "source", "createdAt", "updatedAt", "deletedAt", "recordedBy", "deviceName")

    /** Writes [fields] as record [type]/[id] in [space] unless it already holds exactly that (no needless versions). */
    private fun HookScope.put(type: String, id: String, space: String, fields: JsonObject) {
        val current = find(type, id)
        if (current != null && current.spaceId == space && current.fields == fields) return
        upsert(type, id, space, fields)
    }

    private fun ids(id: String, sourceId: String) = mapOf("id" to JsonPrimitive(id), "sourceId" to JsonPrimitive(sourceId))

    private fun HookScope.copyProduct(feed: String, productId: String): String? {
        val p = find("product", productId) ?: return null
        val cid = copyId(feed, productId)
        put("product", cid, feed, pick(p.fields, productKeys, ids(cid, productId)))
        findRecords(p.spaceId, "barcode", "productId", productId).forEach { copyBarcode(feed, it) }
        return cid
    }

    private fun HookScope.copyStore(feed: String, storeId: String): String? {
        val s = find("store", storeId) ?: return null
        val cid = copyId(feed, storeId)
        put("store", cid, feed, pick(s.fields, storeKeys, ids(cid, storeId)))
        return cid
    }

    private fun HookScope.copyBarcode(feed: String, b: RecordData) {
        val productId = b.stringOrNull("productId") ?: return
        val cid = copyId(feed, b.id)
        put("barcode", cid, feed, pick(b.fields, barcodeKeys, ids(cid, b.id) + ("productId" to JsonPrimitive(copyId(feed, productId)))))
    }

    /** Copies one live price into [feed] with what it refers to. */
    private fun HookScope.copyPrice(feed: String, price: RecordData) {
        val productId = price.stringOrNull("productId") ?: return
        val storeId = price.stringOrNull("storeId") ?: return
        val pc = copyProduct(feed, productId) ?: return
        val sc = copyStore(feed, storeId) ?: return
        val cid = copyId(feed, price.id)
        put("price", cid, feed, pick(price.fields, priceKeys, ids(cid, price.id) + mapOf("productId" to JsonPrimitive(pc), "storeId" to JsonPrimitive(sc))))
    }

    private fun HookScope.deleteCopy(type: String, feed: String, id: String) { delete(type, copyId(feed, id)) }

    // ---- hooks --------------------------------------------------------------------------------------------

    /** A price was written: copy it to every feed whose rule matches (a deleted price deletes its copies). */
    fun HookScope.onPrice(price: RecordData, deleted: Boolean) {
        if (isFeed(connection, price.spaceId)) return
        for (rule in rulesOfMembers(connection, price.spaceId).groupBy { it.feedSpaceId }) {
            val (feed, feedRules) = rule
            if (deleted) deleteCopy("price", feed, price.id)
            else if (feedRules.any { it.matches(price) }) copyPrice(feed, price)
        }
    }

    /** A product, store or barcode changed: refresh the copies that exist. */
    fun HookScope.onCatalog(rec: RecordData, deleted: Boolean) {
        if (isFeed(connection, rec.spaceId)) return
        for (feed in rulesOfMembers(connection, rec.spaceId).map { it.feedSpaceId }.distinct()) {
            val cid = copyId(feed, rec.id)
            when (rec.type) {
                "product" -> if (find("product", cid) != null) copyProduct(feed, rec.id)
                "store" -> if (find("store", cid) != null) copyStore(feed, rec.id)
                "barcode" -> {
                    val productCopy = rec.stringOrNull("productId")?.let { find("product", copyId(feed, it)) }
                    if (deleted) delete("barcode", cid) else if (productCopy != null) copyBarcode(feed, rec)
                }
            }
        }
    }

    /** A rule changed: rebuild its feed (copies that should exist are written, the others deleted). */
    fun HookScope.onRule(rule: RecordData) {
        val feed = rule.stringOrNull("feedSpaceId") ?: return
        rebuild(feed)
    }

    fun HookScope.rebuild(feed: String) {
        val c = connection
        val (owner, visibility) = c.queryOne("SELECT owner_id, feed_visibility FROM spaces WHERE id = ?", feed) { it.getString(1) to it.getString(2) } ?: return
        // An unpublished feed keeps its rules (the owner's choices) but no copies.
        val rules = if (visibility == "none") emptyList() else rules(c, "r.payload ->> 'feedSpaceId' = ? AND s.owner_id = ?", feed, owner)
        val wanted = mutableSetOf<String>()
        if (rules.isNotEmpty()) {
            val prices = c.query(
                """SELECT r.id, r.space_id, r.payload::text FROM records r
                   WHERE r.type = 'price' AND $LIVE AND r.space_id <> ?
                     AND r.space_id IN (SELECT space_id FROM space_members WHERE user_id = ?)""",
                feed, owner,
            ) { RecordData("price", it.getString(1), it.getString(2), json.parseToJsonElement(it.getString(3)).jsonObject) }
            for (p in prices) {
                if (isFeed(c, p.spaceId) || rules.none { it.matches(p) }) continue
                copyPrice(feed, p)
                wanted += copyId(feed, p.id)
                p.stringOrNull("productId")?.let { pid ->
                    wanted += copyId(feed, pid)
                    find("product", pid)?.let { prod -> findRecords(prod.spaceId, "barcode", "productId", pid).forEach { b -> wanted += copyId(feed, b.id) } }
                }
                p.stringOrNull("storeId")?.let { wanted += copyId(feed, it) }
            }
        }
        val existing = c.query("SELECT type, id FROM records WHERE space_id = ? AND NOT deleted AND id LIKE 'fc\\_%'", feed) { it.getString(1) to it.getString(2) }
        for ((type, id) in existing) if (id !in wanted) delete(type, id)
    }

    /**
     * A feed's visibility changed (synckit's onSpaceUpdate, whoever made the change: the app, another client, the admin
     * UI): unpublishing drops the copies, publishing makes them again. Rules are kept either way.
     */
    fun HookScope.onSpaceChange(change: dev.synckit.server.dsl.SpaceChange) {
        if (change.before.feedVisibility == change.after.feedVisibility) return
        if (!isFeed(connection, change.after.id)) return
        rebuild(change.after.id)
    }

    /** A feed space is being deleted: its rules are switched off, so the owner's phones show the feed as gone. */
    fun HookScope.onSpaceDeleted(space: dev.synckit.server.dsl.SpaceInfo) {
        val rules = connection.query(
            "SELECT r.id, r.space_id, r.payload::text FROM records r WHERE r.type = 'feed_rule' AND $LIVE AND r.payload ->> 'feedSpaceId' = ?",
            space.id,
        ) { Triple(it.getString(1), it.getString(2), json.parseToJsonElement(it.getString(3)).jsonObject) }
        for ((id, ruleSpace, payload) in rules) {
            upsert("feed_rule", id, ruleSpace, JsonObject(payload + ("deletedAt" to JsonPrimitive(System.currentTimeMillis()))))
        }
    }

    /** True when the payload's `deletedAt` is set (the app's soft delete). */
    fun softDeleted(r: RecordData): Boolean = r["deletedAt"].let { it != null && it !is JsonNull }
}
