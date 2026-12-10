package app.example.pricetracker.server

import dev.synckit.server.db.queryOne
import dev.synckit.server.dsl.RecordData
import dev.synckit.server.records.HookScope

/**
 * Household spaces share the whole catalogue: a record that moves into (or is created in) a shared space brings what it
 * refers to along, so every member can see it. Only records in the acting user's own personal space are moved; data in
 * other people's spaces is never touched.
 *
 * - children follow their parent when it moves (`onShare`): list -> items, product -> prices, barcodes, tags, aliases,
 *   purchase -> lines;
 * - references follow a record in a shared space (`afterWrite` and `onShare`): item -> product, price -> product and
 *   store, purchase -> store, purchase line -> product, alias -> product and store.
 */
object Sharing {
    /** Child types and the field pointing at their parent, per parent type. */
    val children: Map<String, List<Pair<String, String>>> = mapOf(
        "list" to listOf("item" to "listId"),
        "product" to listOf("price" to "productId", "barcode" to "productId", "tag" to "productId", "alias" to "productId"),
        "purchase" to listOf("purchase_line" to "purchaseId"),
    )

    /** Referenced types and the field holding the reference, per type. */
    val references: Map<String, List<Pair<String, String>>> = mapOf(
        "item" to listOf("product" to "productId"),
        "price" to listOf("product" to "productId", "store" to "storeId"),
        "purchase" to listOf("store" to "storeId"),
        "purchase_line" to listOf("product" to "productId"),
        "alias" to listOf("product" to "productId", "store" to "storeId"),
    )

    fun HookScope.moveChildren(parent: RecordData, fromSpaceId: String) {
        for ((type, field) in children[parent.type].orEmpty()) {
            findRecords(fromSpaceId, type, field, parent.id).forEach { moveRecord(type, it.id, parent.spaceId) }
        }
    }

    /** Moves what [rec] refers to from the acting user's personal space into [rec]'s space, when that space is shared. */
    fun HookScope.pullReferences(rec: RecordData) {
        val refs = references[rec.type] ?: return
        val uid = userId ?: return
        if (!isShared(rec.spaceId) || Feeds.isFeed(connection, rec.spaceId)) return
        val personal = personalSpace(uid) ?: return
        for ((type, field) in refs) {
            val id = rec.stringOrNull(field) ?: continue
            val target = find(type, id) ?: continue
            if (target.spaceId == personal) moveRecord(type, id, rec.spaceId)
        }
    }

    private fun HookScope.isShared(spaceId: String): Boolean =
        connection.queryOne("SELECT kind FROM spaces WHERE id = ?", spaceId) { it.getString(1) } == "shared"

    fun HookScope.personalSpace(userId: String): String? =
        connection.queryOne("SELECT id FROM spaces WHERE owner_id = ? AND kind = 'personal'", userId) { it.getString(1) }
}
