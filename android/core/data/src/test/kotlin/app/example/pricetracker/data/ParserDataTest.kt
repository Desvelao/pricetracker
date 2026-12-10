package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ParserConfigCodec
import app.example.pricetracker.data.repo.ParserRepository
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.domain.Store
import app.example.pricetracker.domain.receipt.DecimalMark
import app.example.pricetracker.domain.receipt.ParserConfig
import app.example.pricetracker.domain.receipt.ParserMode
import app.example.pricetracker.domain.receipt.ParserTemplate
import app.example.pricetracker.domain.receipt.QuantityStyle
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class Device(context: Context, val time: FakeTime) {
    val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
    val catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
    val parsers = ParserRepository(db, db.parsers(), db.stores(), time)
    val sync = SyncRepository(db, time)
    val backup = BackupRepository(db, PhotoStore(context, db.products(), time), ReceiptImageStore(context, db.purchases(), time), time)
}

@RunWith(RobolectricTestRunner::class)
class ParserDataTest {
    @get:Rule val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    private lateinit var context: Context
    private val open = mutableListOf<Device>()

    @Before fun setUp() { context = ApplicationProvider.getApplicationContext(); File(context.filesDir, "photos").deleteRecursively() }
    @After fun tearDown() { open.forEach { it.db.close() }; File(context.filesDir, "photos").deleteRecursively() }

    private fun device(start: Long = 1_000) = Device(context, FakeTime(now = start)).also { open += it }

    private val layout = ParserConfig(
        mode = ParserMode.ADVANCED, storeMatch = "corner", quantity = QuantityStyle.COLUMN, decimal = DecimalMark.COMMA,
        ignoreWords = listOf("parking"), itemRegex = """^(?<name>[a-z ]+)\s+(?<total>\d+,\d{2})$""",
    )

    // ---- migration ----------------------------------------------------------------------------------------

    @Test fun migration1To2KeepsRowsAddsTheParserTableAndItsTriggers() {
        helper.createDatabase("mig2.db", 1).apply {
            execSQL("INSERT INTO store (id,name,notes,category,createdAt,updatedAt,deletedAt) VALUES ('s','Shop',NULL,'hardware',1,1,NULL)")
            // The app's create callback seeds this row on a real install; the test helper does not run it.
            execSQL("INSERT INTO sync_state (id,enabled,applying,cursor) VALUES (1,0,0,0)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig2.db", 2, true, AppDatabase.MIGRATION_1_2)
        migrated.query("SELECT name, category, parserId FROM store WHERE id = 's'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Shop", c.getString(0)); assertEquals("hardware", c.getString(1)); assertTrue(c.isNull(2))
        }
        migrated.execSQL("INSERT INTO receipt_parser (id,name,config,createdAt,updatedAt,deletedAt) VALUES ('p','Layout','{}',1,1,NULL)")
        // The new table is synced: dormant until sync is on, then every insert and update is queued.
        migrated.query("SELECT COUNT(*) FROM sync_outbox").use { c -> c.moveToFirst(); assertEquals(0, c.getInt(0)) }
        migrated.execSQL("UPDATE sync_state SET enabled = 1 WHERE id = 1")
        migrated.execSQL("UPDATE receipt_parser SET name = 'Layout 2' WHERE id = 'p'")
        migrated.execSQL("UPDATE store SET parserId = 'p' WHERE id = 's'")
        migrated.query("SELECT tbl, rowId FROM sync_outbox ORDER BY seq").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("parser", c.getString(0)); assertEquals("p", c.getString(1))
            assertTrue(c.moveToNext()); assertEquals("store", c.getString(0))
        }
        migrated.close()
    }

    @Test fun migration2To3AddsDisabledToListItemsDefaultingToFalse() {
        helper.createDatabase("mig3.db", 2).apply {
            execSQL("INSERT INTO list_item (id,listId,productId,quantity,ticked,createdAt,updatedAt,deletedAt) VALUES ('i','l','p',2,1,1,1,NULL)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig3.db", 3, true, AppDatabase.MIGRATION_2_3)
        migrated.query("SELECT quantity, ticked, disabled FROM list_item WHERE id = 'i'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(2, c.getInt(0)); assertEquals(1, c.getInt(1)); assertEquals(0, c.getInt(2))
        }
        migrated.close()
    }

    @Test fun migration3To4AddsMergedIntoDefaultingToNull() {
        helper.createDatabase("mig4.db", 3).apply {
            execSQL("INSERT INTO product (id,name,favourite,createdAt,updatedAt) VALUES ('p','Milk',0,1,1)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig4.db", 4, true, AppDatabase.MIGRATION_3_4)
        migrated.query("SELECT name, mergedInto FROM product WHERE id = 'p'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Milk", c.getString(0)); assertTrue(c.isNull(1))
        }
        migrated.close()
    }

    @Test fun migration4To5FlagsPerKgProductsAndGivesTheirListItemsAnAmount() {
        helper.createDatabase("mig5.db", 4).apply {
            execSQL("INSERT INTO product (id,name,packSize,packUnit,favourite,createdAt,updatedAt) VALUES ('t','Tomatoes',1.0,'kg',0,1,1)")
            execSQL("INSERT INTO product (id,name,packSize,packUnit,favourite,createdAt,updatedAt) VALUES ('r','Rice bag',1.0,'unit',0,1,1)")
            execSQL("INSERT INTO list_item (id,listId,productId,quantity,ticked,createdAt,updatedAt,deletedAt) VALUES ('it','l','t',2,0,1,1,NULL)")
            execSQL("INSERT INTO list_item (id,listId,productId,quantity,ticked,createdAt,updatedAt,deletedAt) VALUES ('ir','l','r',3,0,1,1,NULL)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig5.db", 5, true, AppDatabase.MIGRATION_4_5)
        migrated.query("SELECT id, pricedPerUnit, updatedAt > 1 FROM product ORDER BY id").use { c ->
            assertTrue(c.moveToNext()); assertEquals("r", c.getString(0)); assertEquals(0, c.getInt(1)); assertEquals(0, c.getInt(2))
            assertTrue(c.moveToNext()); assertEquals("t", c.getString(0)); assertEquals(1, c.getInt(1)); assertEquals(1, c.getInt(2))
        }
        migrated.query("SELECT id, quantity, amount FROM list_item ORDER BY id").use { c ->
            assertTrue(c.moveToNext()); assertEquals("ir", c.getString(0)); assertEquals(3, c.getInt(1)); assertTrue(c.isNull(2))
            assertTrue(c.moveToNext()); assertEquals("it", c.getString(0)); assertEquals(2.0, c.getDouble(2), 0.0)
        }
        migrated.close()
    }

    @Test fun migration5To6GivesExistingListsSkipBought() {
        helper.createDatabase("mig6.db", 5).apply {
            execSQL("INSERT INTO shopping_list (id,name,createdAt,updatedAt,deletedAt) VALUES ('l','Weekly',1,1,NULL)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig6.db", 6, true, AppDatabase.MIGRATION_5_6)
        migrated.query("SELECT name, afterTrip, updatedAt FROM shopping_list").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Weekly", c.getString(0)); assertEquals("SKIP", c.getString(1)); assertEquals(1, c.getInt(2))
        }
        migrated.close()
    }

    @Test fun migration6To7LeavesExistingListsFollowingTheSetting() {
        helper.createDatabase("mig7.db", 6).apply {
            execSQL("INSERT INTO shopping_list (id,name,createdAt,updatedAt,deletedAt,afterTrip) VALUES ('l','Weekly',1,1,NULL,'KEEP')")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig7.db", 7, true, AppDatabase.MIGRATION_6_7)
        migrated.query("SELECT name, afterTripOverride, updatedAt FROM shopping_list").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Weekly", c.getString(0)); assertTrue(c.isNull(1)); assertEquals(1, c.getInt(2))
        }
        migrated.close()
    }

    @Test fun migration7To8AddsProductLinksWithTheirSyncTriggers() {
        helper.createDatabase("mig8.db", 7).apply {
            execSQL("INSERT INTO product (id,name,favourite,createdAt,updatedAt) VALUES ('p','Milk',0,1,1)")
            execSQL("INSERT OR REPLACE INTO sync_state (id, enabled, applying, cursor) VALUES (1, 1, 0, 0)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("mig8.db", 8, true, AppDatabase.MIGRATION_7_8)
        migrated.execSQL("INSERT INTO product_link (id,localProductId,sourceUser,remoteProductId,createdAt,updatedAt) VALUES ('k','p','alice','fc_1_x',1,1)")
        migrated.query("SELECT included FROM product_link WHERE id = 'k'").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
        migrated.query("SELECT tbl, rowId FROM sync_outbox").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("product_link", c.getString(0)); assertEquals("k", c.getString(1))
        }
        migrated.close()
    }

    @Test fun fullMigrationChainFromV1KeepsDataAndQueuesLaterEditsForSync() {
        helper.createDatabase("chain.db", 1).apply {
            execSQL("INSERT INTO product (id,name,favourite,createdAt,updatedAt) VALUES ('p','Milk',0,1,1)")
            execSQL("INSERT INTO list_item (id,listId,productId,quantity,ticked,createdAt,updatedAt,deletedAt) VALUES ('i','l','p',2,1,1,1,NULL)")
            execSQL("INSERT OR REPLACE INTO sync_state (id, enabled, applying, cursor) VALUES (1, 1, 0, 0)")
            close()
        }
        val migrated = helper.runMigrationsAndValidate("chain.db", 8, true, *AppDatabase.MIGRATIONS)
        migrated.query("SELECT name, mergedInto FROM product WHERE id = 'p'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals("Milk", c.getString(0)); assertTrue(c.isNull(1))
        }
        migrated.query("SELECT quantity, disabled FROM list_item WHERE id = 'i'").use { c ->
            assertTrue(c.moveToFirst()); assertEquals(2, c.getInt(0)); assertEquals(0, c.getInt(1))
        }
        // After the chain the triggers exist (also for the table added in v2): an edit lands in the outbox.
        migrated.execSQL("UPDATE product SET name = 'Whole milk', updatedAt = 2 WHERE id = 'p'")
        migrated.execSQL("INSERT INTO receipt_parser (id,name,config,createdAt,updatedAt) VALUES ('rp','P','{}',1,1)")
        migrated.query("SELECT tbl FROM sync_outbox ORDER BY seq").use { c ->
            val tables = buildList { while (c.moveToNext()) add(c.getString(0)) }
            assertEquals(listOf("product", "parser"), tables)
        }
        migrated.close()
    }

    // ---- codec --------------------------------------------------------------------------------------------

    @Test fun codecRoundTripsEveryField() {
        val full = ParserConfig(
            ParserMode.ADVANCED, "Corner", QuantityStyle.AFTER, app.example.pricetracker.domain.receipt.PriceStyle.UNIT_THEN_TOTAL,
            DecimalMark.DOT, app.example.pricetracker.domain.receipt.DateOrder.MONTH_FIRST, "start", "end",
            listOf("a", "b"), listOf("c"), listOf("d"), false, "i", "t", "d", "s", "ig", "di",
        )
        assertEquals(full, ParserConfigCodec.decode(ParserConfigCodec.encode(full)))
    }

    @Test fun codecToleratesUnknownValuesAndRejectsGarbage() {
        val c = ParserConfigCodec.decode("""{"mode":"FUTURE","quantity":"BEFORE","somethingNew":1,"ignoreWords":["x"]}""")
        assertEquals(ParserMode.FRIENDLY, c.mode)
        assertEquals(QuantityStyle.BEFORE, c.quantity)
        assertEquals(listOf("x"), c.ignoreWords)
        assertNull(ParserConfigCodec.decodeOrNull("not json"))
        assertEquals(ParserConfig.GENERIC, ParserConfigCodec.decode("not json"))
        assertNull(ParserConfigCodec.decodeOrNull("{" + " ".repeat(ParserConfigCodec.MAX_JSON_CHARS) + "}"))
    }

    // ---- repository ---------------------------------------------------------------------------------------

    @Test fun saveEditAndObserve() = runBlocking {
        val d = device()
        val id = d.parsers.save(ParserTemplate("", "  Corner layout  ", layout))
        d.time.now += 5
        d.parsers.save(ParserTemplate(id, "Corner layout v2", layout.copy(storeMatch = "market")))
        val all = d.parsers.observeAll().first()
        assertEquals(1, all.size)
        assertEquals("Corner layout v2", all.single().name)
        assertEquals("market", all.single().config.storeMatch)
        assertEquals(1_000L, d.db.parsers().get(id)!!.createdAt) // an edit keeps createdAt
        assertEquals(1_005L, d.db.parsers().get(id)!!.updatedAt)
    }

    @Test fun deletingAParserReleasesItsStoresWithNewTimestamps() = runBlocking {
        val d = device()
        val parser = d.parsers.save(ParserTemplate("", "Layout", layout))
        val a = d.catalog.saveStore(Store("", "A"))
        val b = d.catalog.saveStore(Store("", "B"))
        d.parsers.assign(a, parser)
        assertEquals(parser, d.catalog.observeStores().first().first { it.id == a }.parserId)
        d.time.now += 10
        d.parsers.delete(parser)
        assertTrue(d.parsers.observeAll().first().isEmpty())
        assertNull(d.parsers.get(parser))
        assertNull(d.catalog.observeStores().first().first { it.id == a }.parserId)
        assertEquals(1_010L, d.db.stores().get(a)!!.updatedAt) // synced as a change
        assertEquals(1_000L, d.db.stores().get(b)!!.updatedAt) // an unrelated store is untouched
        assertNotNull(d.db.parsers().get(parser)!!.deletedAt)   // soft delete
    }

    @Test fun editingAStoreKeepsItsParser() = runBlocking {
        val d = device()
        val parser = d.parsers.save(ParserTemplate("", "Layout", layout))
        val s = d.catalog.saveStore(Store("", "Shop"))
        d.parsers.assign(s, parser)
        d.catalog.saveStore(Store(s, "Shop renamed", category = "food"))
        val store = d.catalog.observeStores().first().single()
        assertEquals("Shop renamed", store.name)
        assertEquals(parser, store.parserId)
    }

    // ---- backup -------------------------------------------------------------------------------------------

    @Test fun backupCarriesParsersAndTheStoreAssignment() = runBlocking {
        val a = device()
        val parser = a.parsers.save(ParserTemplate("", "Layout", layout))
        val store = a.catalog.saveStore(Store("", "Shop"))
        a.parsers.assign(store, parser)
        val text = a.backup.export("EUR")

        val b = device()
        b.backup.importReplace(b.backup.parse(text))
        assertEquals(layout.sanitized(), b.parsers.get(parser)!!.config)
        assertEquals(parser, b.catalog.observeStores().first().single().parserId)
    }

    @Test fun mergeKeepsTheNewerParser() = runBlocking {
        val a = device()
        val id = a.parsers.save(ParserTemplate("", "Old", layout))
        val text = a.backup.export("EUR")
        a.time.now += 10
        a.parsers.save(ParserTemplate(id, "Newer", layout))
        a.backup.importMerge(a.backup.parse(text))
        assertEquals("Newer", a.parsers.get(id)!!.name)
    }

    @Test fun olderBackupsWithoutParsersStillParse() {
        val d = device()
        val file = d.backup.parse("""{"version":3,"stores":[{"id":"s","name":"Shop","createdAt":1,"updatedAt":1}]}""")
        assertTrue(file.parsers.isEmpty())
        assertNull(file.stores.single().parserId)
    }

    @Test fun untrustedParsersAndAssignmentsAreCleaned() {
        val d = device()
        val file = d.backup.parse(
            """{"version":4,
               "stores":[{"id":"s","name":"Shop","parserId":"../evil","createdAt":1,"updatedAt":1},{"id":"t","name":"T","parserId":"ok-1","createdAt":1,"updatedAt":1}],
               "parsers":[{"id":"../x","name":"Bad id","config":"{}","createdAt":1,"updatedAt":1},
                          {"id":"p2","name":"","config":"{}","createdAt":1,"updatedAt":1},
                          {"id":"p3","name":"Huge","config":"${"x".repeat(ParserConfigCodec.MAX_JSON_CHARS + 1)}","createdAt":1,"updatedAt":1},
                          {"id":"p4","name":"Fine","config":"{}","createdAt":1,"updatedAt":1}]}""",
        )
        assertEquals(listOf("p4"), file.parsers.map { it.id })
        assertNull(file.stores.first { it.id == "s" }.parserId)
        assertEquals("ok-1", file.stores.first { it.id == "t" }.parserId)
    }

    @Test fun overlongBarcodesInABackupAreDropped() {
        val d = device()
        val file = d.backup.parse(
            """{"version":5,"products":[{"id":"p","name":"Milk","createdAt":1,"updatedAt":1}],
               "barcodes":[{"id":"b1","productId":"p","code":"  123  ","createdAt":1,"updatedAt":1},
                           {"id":"b2","productId":"p","code":"${"9".repeat(500)}","createdAt":1,"updatedAt":1}]}""",
        )
        assertEquals(listOf("123"), file.barcodes.map { it.code })
    }

    // ---- sync ---------------------------------------------------------------------------------------------

    @Test fun parsersAndAssignmentsSyncBetweenDevices() = runBlocking {
        val a = device()
        a.sync.enable()
        val parser = a.parsers.save(ParserTemplate("", "Layout", layout))
        val store = a.catalog.saveStore(Store("", "Shop"))
        a.parsers.assign(store, parser)
        val sent = SyncRelay.drain(a.db, a.sync)
        assertEquals(setOf("parser", "store"), sent.map { it.type }.toSet())

        val b = device()
        b.sync.enable()
        assertEquals(sent.size, SyncRelay.apply(b.db, b.time, sent))
        assertEquals("Layout", b.parsers.get(parser)!!.name)
        assertEquals(layout.sanitized(), b.parsers.get(parser)!!.config)
        assertEquals(parser, b.catalog.observeStores().first().single().parserId)
        assertEquals(0, b.sync.pendingCount()) // pulled rows are not pushed back
    }

    @Test fun aPulledParserWithAnOversizedConfigIsRejected() = runBlocking {
        val a = device()
        a.parsers.save(ParserTemplate("", "Layout", layout))
        val row = a.db.parsers().all().single().let { r ->
            val big = r.copy(config = "x".repeat(ParserConfigCodec.MAX_JSON_CHARS + 1))
            SyncedRow("parser", big.id, app.example.pricetracker.data.sync.SyncCodec.parser.encode(big))
        }
        val b = device()
        assertEquals(0, SyncRelay.apply(b.db, b.time, listOf(row)))
        assertTrue(b.db.parsers().all().isEmpty())
    }
}
