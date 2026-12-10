package app.example.pricetracker.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Schema v8 (history squashed to v1 on 2026-11-14; v2 adds receipt parsers, v3 list_item.disabled, v4 product.mergedInto,
 * v5 product.pricedPerUnit and list_item.amount, v6 shopping_list.afterTrip, v7 shopping_list.afterTripOverride, v8 product_link). Never use destructive migration: every change needs a version bump and a
 * real Migration, and the exported schema in core/data/schemas is committed.
 */
@Database(
    entities = [
        ProductEntity::class, StoreEntity::class, PriceRecordEntity::class,
        BarcodeEntity::class, TagEntity::class, ShoppingListEntity::class, ListItemEntity::class,
        PurchaseEntity::class, PurchaseLineEntity::class, ReceiptAliasEntity::class, ReceiptParserEntity::class,
        ProductLinkEntity::class,
        SyncOutboxEntity::class, SyncStateEntity::class,
    ],
    version = 8,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun products(): ProductDao
    abstract fun stores(): StoreDao
    abstract fun prices(): PriceDao
    abstract fun lists(): ListDao
    abstract fun purchases(): PurchaseDao
    abstract fun aliases(): AliasDao
    abstract fun parsers(): ParserDao
    abstract fun productLinks(): ProductLinkDao
    abstract fun sync(): SyncDao

    companion object {
        const val NAME = "pricetracker.db"

        /** v2: receipt parsers (own synced table) and the store's chosen parser. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE store ADD COLUMN parserId TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS receipt_parser (id TEXT NOT NULL, name TEXT NOT NULL, config TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, deletedAt INTEGER, PRIMARY KEY(id))",
                )
                createSyncTriggers(db) // CREATE TRIGGER IF NOT EXISTS: only the new table's triggers are added
            }
        }

        /** v3: a list item can be skipped (disabled) without removing it. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE list_item ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4: a merged-away duplicate remembers which product it was merged into. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE product ADD COLUMN mergedInto TEXT")
            }
        }

        /**
         * v5: products priced per unit of measure and an estimated amount on list items. A product that already looks per-kg
         * (unit kg or l, size 1: what a weighed receipt line created) is flagged, with a new updatedAt so sync sees it;
         * its list items start at 1 kg/l (their old quantity counted kilos, so the totals stay the same).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE product ADD COLUMN pricedPerUnit INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE list_item ADD COLUMN amount REAL")
                val now = System.currentTimeMillis()
                val weighed = "SELECT id FROM product WHERE deletedAt IS NULL AND packSize = 1 AND lower(packUnit) IN ('kg', 'l')"
                db.execSQL("UPDATE list_item SET amount = CAST(quantity AS REAL), updatedAt = $now WHERE deletedAt IS NULL AND productId IN ($weighed)")
                db.execSQL("UPDATE product SET pricedPerUnit = 1, updatedAt = $now WHERE id IN ($weighed)")
            }
        }

        /** Lists gain what happens to bought items after a trip; existing lists skip them. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shopping_list ADD COLUMN afterTrip TEXT NOT NULL DEFAULT 'SKIP'")
            }
        }

        /** A list's after-trip mode becomes an optional override: existing lists have none and follow the setting. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shopping_list ADD COLUMN afterTripOverride TEXT")
            }
        }

        /** v8: links from a product to a followed feed's product (synced). */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS product_link (id TEXT NOT NULL, localProductId TEXT NOT NULL, sourceUser TEXT NOT NULL, " +
                        "remoteProductId TEXT NOT NULL, included INTEGER NOT NULL DEFAULT 1, createdAt INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL, deletedAt INTEGER, PRIMARY KEY(id))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_product_link_localProductId ON product_link (localProductId)")
                createSyncTriggers(db) // CREATE TRIGGER IF NOT EXISTS: only the new table's triggers are added
            }
        }

        val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)

        /** Room table name to sync type name, for every table that syncs. */
        val SYNC_TABLES = mapOf(
            "product" to "product", "store" to "store", "price_record" to "price", "barcode" to "barcode",
            "product_tag" to "tag", "shopping_list" to "list", "list_item" to "item", "purchase" to "purchase",
            "purchase_line" to "purchase_line", "receipt_alias" to "alias", "receipt_parser" to "parser",
            "product_link" to "product_link",
        )

        /** Fresh installs get the state row and triggers here; upgrades that add a synced table call createSyncTriggers. */
        val CALLBACK = object : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) = seedSync(db)
        }

        private fun seedSync(db: SupportSQLiteDatabase) {
            db.execSQL("INSERT OR IGNORE INTO sync_state (id, enabled, applying, cursor) VALUES (1, 0, 0, 0)")
            createSyncTriggers(db)
        }

        /**
         * Queues a row for pushing whenever it is inserted or updated while sync is enabled and no pulled rows are being
         * applied. Soft delete is an UPDATE, so deletes sync too. Room's schema check ignores triggers. Only tables that
         * exist get triggers, so each migration that adds a synced table calls this again.
         */
        fun createSyncTriggers(db: SupportSQLiteDatabase) {
            // A migration to an older version runs this before later tables exist: they get their triggers later.
            val existing = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
            for ((table, name) in SYNC_TABLES) {
                if (table !in existing) continue
                for ((suffix, event) in listOf("ai" to "INSERT", "au" to "UPDATE")) {
                    db.execSQL(
                        "CREATE TRIGGER IF NOT EXISTS sync_${table}_$suffix AFTER $event ON $table " +
                            "WHEN (SELECT enabled = 1 AND applying = 0 FROM sync_state WHERE id = 1) " +
                            "BEGIN INSERT INTO sync_outbox (tbl, rowId) VALUES ('$name', NEW.id); END",
                    )
                }
            }
        }
    }
}
