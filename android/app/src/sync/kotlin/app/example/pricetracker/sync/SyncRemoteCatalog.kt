package app.example.pricetracker.sync

import androidx.sqlite.db.SupportSQLiteDatabase
import app.example.pricetracker.RemoteCatalog
import app.example.pricetracker.domain.RemotePrice
import app.example.pricetracker.domain.RemoteProduct
import app.example.pricetracker.domain.RemoteState
import app.example.pricetracker.domain.RemoteStore
import dev.synckit.android.ServerRef
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Followed feeds as the app sees them: the feed copies in `pt_feed_record` of spaces this account does not own,
 * refreshed after each sync and after following or unfollowing. Deleted copies (`deletedAt`) are left out, and so is
 * anything unusable (untrusted data: bad numbers or dates are skipped).
 */
class SyncRemoteCatalog : RemoteCatalog {
    private val _state = MutableStateFlow(RemoteState.EMPTY)
    override val state: StateFlow<RemoteState> = _state

    fun refresh(db: SupportSQLiteDatabase, me: String?) { _state.value = read(db, me) }

    /** [meByServer]: this phone's username on each connection (none for public ones), so its own feeds are left out. */
    fun refresh(db: SupportSQLiteDatabase, meByServer: Map<String, String?>) { _state.value = read(db, meByServer) }

    fun clear() { _state.value = RemoteState.EMPTY }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val DAY_RANGE = -1_000_000L..1_000_000L

        private class Row(val type: String, val id: String, val space: String, val owner: String, val p: JsonObject)

        fun read(db: SupportSQLiteDatabase, me: String?): RemoteState = read(db, mapOf(ServerRef.DEFAULT_ID to me))

        /** Feeds of every connection; a feed owned by this phone's account on that same server is its own, not followed. */
        fun read(db: SupportSQLiteDatabase, meByServer: Map<String, String?>): RemoteState {
            val rows = db.query(
                """SELECT f.type, f.id, f.space_id, s.owner, f.payload, s.server_id FROM pt_feed_record f
                   JOIN pt_space s ON s.id = f.space_id AND s.is_feed = 1""",
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        if (meByServer[c.getString(5)]?.let { it == c.getString(3) } == true) continue
                        val p = runCatching { json.parseToJsonElement(c.getString(4)) as JsonObject }.getOrNull() ?: continue
                        if (p["deletedAt"].let { it != null && it !is JsonNull }) continue
                        add(Row(c.getString(0), c.getString(1), c.getString(2), c.getString(3), p))
                    }
                }
            }
            fun Row.str(k: String) = (p[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun Row.long(k: String) = (p[k] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toLongOrNull()
            fun Row.double(k: String) = (p[k] as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }
            fun day(d: Long?) = d?.takeIf { it in DAY_RANGE }?.let(LocalDate::ofEpochDay)

            val byType = rows.groupBy { it.type }
            val barcodes = byType["barcode"].orEmpty().mapNotNull { r -> r.str("productId")?.let { it to (r.str("code")?.trim() ?: return@mapNotNull null) } }
                .groupBy({ it.first }, { it.second })
            val products = byType["product"].orEmpty().mapNotNull { r ->
                val name = r.str("name")?.takeIf { it.isNotBlank() }?.take(200) ?: return@mapNotNull null
                RemoteProduct(
                    r.id, name, barcodes[r.id].orEmpty(), r.owner,
                    brand = r.str("brand")?.take(200), packSize = r.double("packSize"), packUnit = r.str("packUnit")?.take(20),
                    pricedPerUnit = (r.p["pricedPerUnit"] as? JsonPrimitive)?.content == "true", category = r.str("category")?.take(200),
                )
            }
            val stores = byType["store"].orEmpty().mapNotNull { r ->
                val name = r.str("name")?.takeIf { it.isNotBlank() }?.take(200) ?: return@mapNotNull null
                RemoteStore(r.id, name, r.owner)
            }
            val prices = byType["price"].orEmpty().mapNotNull { r ->
                val cents = r.long("cents")?.takeIf { it in 1..100_000_000_000L } ?: return@mapNotNull null
                RemotePrice(
                    id = r.id, productId = r.str("productId") ?: return@mapNotNull null, storeId = r.str("storeId") ?: return@mapNotNull null,
                    cents = cents, currency = r.str("currency")?.takeIf { it.length == 3 } ?: return@mapNotNull null,
                    recordedOn = day(r.long("recordedOn")) ?: return@mapNotNull null, createdAtMillis = r.long("createdAt") ?: 0,
                    isOffer = (r.p["isOffer"] as? JsonPrimitive)?.content == "true", offerEnd = day(r.long("offerEnd")),
                    packSize = r.double("packSize"), author = r.str("recordedBy")?.take(64) ?: r.owner,
                )
            }
            return RemoteState(products, stores, prices)
        }
    }
}
