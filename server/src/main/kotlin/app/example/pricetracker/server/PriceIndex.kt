package app.example.pricetracker.server

import dev.synckit.server.db.Db
import dev.synckit.server.db.exec
import dev.synckit.server.db.query
import dev.synckit.server.dsl.RecordData
import java.sql.Connection
import java.sql.ResultSet

/**
 * The `price_index` app table: one row per live price record, so the server can answer cheapest-store and feed
 * queries without parsing every payload. A price that is deleted (synckit delete or the app's `deletedAt`), or that
 * lacks a product or store, has no row. Space deletion cascades.
 */
object PriceIndex {

    /** Brings the row of one price record up to date (afterWrite and onShare hooks, rebuild). */
    fun update(c: Connection, rec: RecordData, deleted: Boolean) {
        val productId = rec.stringOrNull("productId")
        val storeId = rec.stringOrNull("storeId")
        val cents = rec.longOrNull("cents")
        val recordedOn = rec.longOrNull("recordedOn")
        if (deleted || rec.has("deletedAt") || productId == null || storeId == null || cents == null || recordedOn == null) {
            c.exec("DELETE FROM price_index WHERE price_id = ?", rec.id)
            return
        }
        c.exec(
            """INSERT INTO price_index (price_id, space_id, product_id, store_id, cents, currency, recorded_on, is_offer, offer_end, created_at, recorded_by)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT (price_id) DO UPDATE SET space_id = EXCLUDED.space_id, product_id = EXCLUDED.product_id,
                 store_id = EXCLUDED.store_id, cents = EXCLUDED.cents, currency = EXCLUDED.currency,
                 recorded_on = EXCLUDED.recorded_on, is_offer = EXCLUDED.is_offer, offer_end = EXCLUDED.offer_end,
                 created_at = EXCLUDED.created_at, recorded_by = EXCLUDED.recorded_by""",
            rec.id, rec.spaceId, productId, storeId, cents, rec.stringOrNull("currency"), recordedOn,
            rec.booleanOrNull("isOffer") ?: false, rec.longOrNull("offerEnd"), rec.longOrNull("createdAt") ?: 0L,
            rec.stringOrNull("recordedBy"),
        )
    }

    /** Rebuilds the whole table from synckit's records. Returns the number of indexed prices. */
    fun rebuild(db: Db): Int = db.tx { c ->
        c.exec("DELETE FROM price_index")
        c.exec(
            """INSERT INTO price_index (price_id, space_id, product_id, store_id, cents, currency, recorded_on, is_offer, offer_end, created_at, recorded_by)
               SELECT r.id, r.space_id, r.payload ->> 'productId', r.payload ->> 'storeId', (r.payload ->> 'cents')::BIGINT,
                      r.payload ->> 'currency', (r.payload ->> 'recordedOn')::BIGINT,
                      COALESCE((r.payload ->> 'isOffer')::BOOLEAN, FALSE), (r.payload ->> 'offerEnd')::BIGINT,
                      COALESCE((r.payload ->> 'createdAt')::BIGINT, 0), r.payload ->> 'recordedBy'
               FROM records r
               WHERE r.type = 'price' AND NOT r.deleted
                 AND COALESCE(jsonb_typeof(r.payload -> 'deletedAt'), 'null') = 'null'
                 AND jsonb_typeof(r.payload -> 'productId') = 'string' AND jsonb_typeof(r.payload -> 'storeId') = 'string'
                 AND jsonb_typeof(r.payload -> 'cents') = 'number' AND jsonb_typeof(r.payload -> 'recordedOn') = 'number'""",
        )
    }

    /** A current price joined with its product and store names. */
    class Current(
        val spaceId: String, val productId: String, val productName: String?, val storeId: String, val storeName: String?,
        val cents: Long, val currency: String?, val recordedOn: Long, val isOffer: Boolean, val recordedBy: String?,
    )

    /**
     * The current price per (space, product, store) in [spaceIds], the same rule as the app's `PriceResolver`: the
     * latest active record (an offer that ended before [today] is skipped, so the previous regular price applies).
     * Prices of deleted products or stores are left out.
     */
    fun current(c: Connection, spaceIds: Collection<String>, today: Long): List<Current> {
        if (spaceIds.isEmpty()) return emptyList()
        return c.query(
            """WITH cur AS (
                 SELECT DISTINCT ON (p.space_id, p.product_id, p.store_id) p.*
                 FROM price_index p
                 WHERE p.space_id = ANY(?) AND NOT (p.is_offer AND p.offer_end IS NOT NULL AND p.offer_end < ?)
                 ORDER BY p.space_id, p.product_id, p.store_id, p.recorded_on DESC, p.created_at DESC, p.price_id DESC
               )
               SELECT cur.space_id, cur.product_id, pr.payload ->> 'name', cur.store_id, st.payload ->> 'name',
                      cur.cents, cur.currency, cur.recorded_on, cur.is_offer, cur.recorded_by
               FROM cur
               JOIN records pr ON pr.type = 'product' AND pr.id = cur.product_id AND NOT pr.deleted
                 AND COALESCE(jsonb_typeof(pr.payload -> 'deletedAt'), 'null') = 'null'
               JOIN records st ON st.type = 'store' AND st.id = cur.store_id AND NOT st.deleted
                 AND COALESCE(jsonb_typeof(st.payload -> 'deletedAt'), 'null') = 'null'
               ORDER BY cur.space_id, cur.product_id, cur.cents, cur.recorded_on DESC, cur.store_id""",
            spaceIds.toList(), today,
        ) { it.toCurrent() }
    }

    private fun ResultSet.toCurrent() = Current(
        spaceId = getString(1), productId = getString(2), productName = getString(3), storeId = getString(4),
        storeName = getString(5), cents = getLong(6), currency = getString(7), recordedOn = getLong(8),
        isOffer = getBoolean(9), recordedBy = getString(10),
    )
}
