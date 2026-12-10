package app.example.pricetracker.server

import dev.synckit.server.db.query
import dev.synckit.server.db.queryOne
import dev.synckit.server.dsl.Merges
import dev.synckit.server.dsl.SyncServerBuilder
import dev.synckit.server.dsl.row
import io.ktor.server.auth.authenticate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate

/**
 * The PriceTracker app on synckit. Decisions are in docs/synckit-app.md:
 * - type names are the app's sync table names, payloads are its backup `B*` rows as JSON (camelCase);
 * - every type is shareable (household spaces share the whole catalogue, price feeds are shared spaces);
 * - nothing is immutable: the app corrects and bulk-edits prices and edits purchase lines;
 * - a delete is the app's soft delete, an ordinary update of `deletedAt` (so tags, barcodes and aliases can revive).
 */
fun SyncServerBuilder.priceTracker() {
    app(id = "pricetracker", schemaVersion = 1)

    entity("product") { shareable(); validate { Validation.common(it) } }          // attachment "photo"
    entity("store") { shareable(); validate { Validation.common(it) } }
    entity("price") {                                                         // one price record (history)
        shareable()
        validate { Validation.common(it) }
        validate(Validation::price)
    }
    entity("barcode") { shareable(); validate { Validation.common(it) } }
    entity("tag") { shareable(); validate { Validation.common(it) } }
    entity("list") { shareable(); validate { Validation.common(it) } }             // a shopping list
    entity("item") {                                                          // a shopping list item
        shareable()
        validate { Validation.common(it) }
        // Ticked on one phone while edited on another: stays ticked. Runs only when both sides changed it.
        mergeField<Boolean>("ticked") { current, incoming -> current || incoming }
        mergeJson("quantity", Merges.incomingWins)
        mergeJson("amount", Merges.incomingWins)
    }
    entity("purchase") {                                                      // attachment "receipt" (opt-in on each phone)
        shareable()
        validate { Validation.common(it) }
        validate(Validation::purchase)
    }
    entity("purchase_line") {
        shareable()
        validate { Validation.common(it) }
        validate(Validation::purchaseLine)
    }
    entity("alias") { shareable(); validate { Validation.common(it) } }            // receipt text -> product
    entity("parser") { shareable(); validate { Validation.common(it) } }           // receipt parser config (regexes untrusted on phones)
    entity("product_link") {                                                  // local product <-> a followed feed's product
        shareable()
        validate { Validation.common(it) }
        validate(Validation::productLink)
    }
    // Which of a user's prices go to their feed (personal space only: not shareable). See Feeds.
    entity("feed_rule") { validate { Validation.common(it) } }
    // The account's shared settings (currency, stale days, default after-trip): personal space only, not shareable.
    entity("prefs") {
        validate { Validation.common(it) }
        validate(Validation::prefs)
    }

    attachments {
        maxSizeMb = 5
        allowedTypes("image/jpeg", "image/png")
    }

    migrations("db/pricetracker")

    hooks {
        // Attribution: who recorded a price is stamped by the server when it first arrives. The device name comes
        // from the client (hooks do not know the device).
        beforeWrite("price") { write ->
            val uid = userId ?: return@beforeWrite
            if (write.previous != null || write.deleted) return@beforeWrite
            val username = connection.queryOne("SELECT username FROM users WHERE id = ?", uid) { it.getString(1) }
                ?: return@beforeWrite
            write.fields = JsonObject(write.fields + ("recordedBy" to JsonPrimitive(username)))
        }
        afterWrite("price") { rec ->
            PriceIndex.update(connection, rec, rec.deleted)
            if (!rec.deleted) with(Sharing) { pullReferences(rec) }
            with(Feeds) { onPrice(rec, rec.deleted) }
        }
        onShare("price") { rec, _ ->
            PriceIndex.update(connection, rec, rec.deleted)
            with(Sharing) { pullReferences(rec) }
        }

        // Household spaces: children follow their parent, references follow a record into a shared space.
        for (parent in Sharing.children.keys) onShare(parent) { rec, from -> with(Sharing) { moveChildren(rec, from) } }
        for (type in Sharing.references.keys - "price") {
            afterWrite(type) { rec -> if (!rec.deleted) with(Sharing) { pullReferences(rec) } }
            onShare(type) { rec, _ -> with(Sharing) { pullReferences(rec) } }
        }

        // Price feeds: copies follow the rules and the catalogue.
        beforeWrite("feed_rule") { w -> with(Feeds) { checkRule(w) } }
        afterWrite("feed_rule") { rec -> with(Feeds) { onRule(rec) } }
        for (type in listOf("product", "store", "barcode")) afterWrite(type) { rec -> with(Feeds) { onCatalog(rec, rec.deleted) } }
        onSpaceUpdate { change -> with(Feeds) { onSpaceChange(change) } }
        onSpaceDelete { space -> with(Feeds) { onSpaceDeleted(space) } }
    }

    // The admin UI, the account page and the web app (/web/) show PriceTracker's name, icon and version.
    branding {
        name = "PriceTracker"
        version = BuildInfo.VERSION
        logo = "pricetracker-branding/logo.svg"
        favicon = "pricetracker-branding/logo.svg"
        showPoweredBy = false
    }

    adminUi {
        title = "PriceTracker admin"
        tablePage(id = "price-index", title = "Price index") {
            description = "Live price records indexed for the cheapest-store and feed routes (newest first, up to 1000)."
            columns("Space", "Product", "Store", "Price", "Recorded", "By")
            rows { ctx ->
                ctx.db.read { c ->
                    c.query(
                        """SELECT p.price_id, s.name, o.username, pr.payload ->> 'name', st.payload ->> 'name',
                                  p.cents, p.currency, p.recorded_on, p.is_offer, p.recorded_by
                           FROM price_index p
                           JOIN spaces s ON s.id = p.space_id JOIN users o ON o.id = s.owner_id
                           LEFT JOIN records pr ON pr.type = 'product' AND pr.id = p.product_id AND NOT pr.deleted
                           LEFT JOIN records st ON st.type = 'store' AND st.id = p.store_id AND NOT st.deleted
                           ORDER BY p.recorded_on DESC, p.created_at DESC LIMIT 1000""",
                    ) {
                        val cents = it.getLong(6)
                        val price = "%d.%02d %s".format(cents / 100, cents % 100, it.getString(7) ?: "") +
                            if (it.getBoolean(9)) " (offer)" else ""
                        row(
                            it.getString(1), "${it.getString(2)} (${it.getString(3)})", it.getString(4) ?: "?",
                            it.getString(5) ?: "?", price, LocalDate.ofEpochDay(it.getLong(8)).toString(), it.getString(10),
                        )
                    }
                }
            }
            pageAction("reindex-all", label = "Reindex all", confirm = "Rebuild the whole price index?") { ctx ->
                "Indexed ${PriceIndex.rebuild(ctx.db)} prices"
            }
        }
    }

    routes {
        authenticate { priceTrackerRoutes() }
        if (WebUi.enabled()) with(WebUi) { webUi() }
    }
}
