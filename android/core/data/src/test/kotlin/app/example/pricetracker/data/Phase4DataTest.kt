package app.example.pricetracker.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.db.ReceiptAliasEntity
import app.example.pricetracker.data.repo.AliasRepository
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.PurchaseRepository
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.domain.EditLine
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.PurchaseDraft
import app.example.pricetracker.domain.Store
import app.example.pricetracker.domain.receipt.AliasMatcher
import app.example.pricetracker.domain.receipt.PlanLine
import app.example.pricetracker.domain.receipt.ProductRef
import app.example.pricetracker.domain.receipt.SavePlan
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Fails the Nth id it is asked for, to prove a receipt save is all-or-nothing. */
private class FailingTime(private val failOnId: Int) : TimeSourceForTest() {
    private var n = 0
    override fun newId(): String { n++; if (n == failOnId) error("boom"); return "id-$n" }
}

private open class TimeSourceForTest(var now: Long = 1_000, var day: LocalDate = LocalDate.of(2026, 11, 14)) :
    app.example.pricetracker.data.repo.TimeSource {
    private var n = 0
    override fun nowMillis() = now
    override fun today() = day
    override fun newId() = "id-${n++}"
}

@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class Phase4DataTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private lateinit var purchases: PurchaseRepository
    private lateinit var aliases: AliasRepository
    private lateinit var backup: BackupRepository
    private val day = LocalDate.of(2026, 11, 14)

    private fun buildRepos(t: app.example.pricetracker.data.repo.TimeSource) {
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), t, db)
        prices = PriceRepository(db.prices(), t)
        purchases = PurchaseRepository(db, db.purchases(), db.aliases(), db.products(), catalog, prices, t)
        aliases = AliasRepository(db, t)
        backup = BackupRepository(db, PhotoStore(context, db.products(), t), ReceiptImageStore(context, db.purchases(), t), t)
    }

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        buildRepos(time)
        File(context.filesDir, "receipts").deleteRecursively()
    }

    @After fun tearDown() { db.close(); File(context.filesDir, "receipts").deleteRecursively() }

    private suspend fun store(name: String = "Mercadona") = catalog.saveStore(Store("", name))

    private fun line(label: String, product: ProductRef, qty: Double, unit: Long, gross: Long, net: Long = gross, record: Long? = unit) =
        PlanLine(label, product, qty, unit, gross, net, record)

    // ---- ticked shopping lists -----------------------------------------------------------------------------

    @Test fun shoppingLinesAreIdempotentAndTotalsFollow() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("list", s, "item-1", milk, 6, 89, day, "EUR")
        purchases.recordShoppingLine("list", s, "item-1", milk, 6, 89, day, "EUR") // ticking again: same line
        val trip = purchases.observeAll().first().single()
        assertEquals("shopping", trip.source)
        assertEquals(534L, trip.totalCents)
        assertEquals(1, purchases.observeLines(trip.id).first().size)

        purchases.recordShoppingLine("list", s, "item-1", milk, 6, 92, day, "EUR") // a corrected price updates it
        assertEquals(552L, purchases.observeAll().first().single().totalCents)

        val oil = catalog.saveProduct(Product("", "Oil"))
        purchases.recordShoppingLine("list", s, "item-2", oil, 1, 795, day, "EUR")
        assertEquals(1, purchases.observeAll().first().size) // same list, store and day: one trip
        assertEquals(552L + 795L, purchases.observeAll().first().single().totalCents)
    }

    @Test fun changingTheQuantityOfATickedItemUpdatesItsLine() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("list", s, "i1", milk, 2, 100, day, "EUR")
        purchases.updateShoppingQuantity("i1", 5.0)
        val trip = purchases.observeAll().first().single()
        assertEquals(500L, trip.totalCents)
        assertEquals(5.0, purchases.observeLines(trip.id).first().single().quantity, 0.0)
        purchases.updateShoppingQuantity("never-ticked", 3.0) // no line: harmless
        assertEquals(500L, purchases.observeAll().first().single().totalCents)
    }

    @Test fun changingTheAmountOfAWeighedLineKeepsItsUnitPriceAndAHandEditedTotal() = runBlocking {
        val s = store()
        val ham = catalog.saveProduct(Product("", "Ham", packSize = 1.0, packUnit = "kg", pricedPerUnit = true))
        purchases.recordShoppingLine("list", s, "i1", ham, 1, 1000, day, "EUR", amount = 0.5, paidCents = 500)
        val loaded = purchases.observeAll().first().single()
        val draft = draftOf(loaded.id)
        purchases.update(loaded.id, draft, draft.copy(totalCents = 480)) // 20 off the lines, by hand

        purchases.updateShoppingQuantity("i1", 0.75)

        val line = purchases.observeLines(loaded.id).first().single()
        assertEquals(0.75, line.quantity, 0.0)
        assertEquals(1000L, line.unitCents)
        assertEquals(750L, line.lineCents)
        assertEquals(730L, purchases.observeAll().first().single().totalCents)
    }

    @Test fun untickingRemovesTheLineAndAnEmptyTripDisappears() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val oil = catalog.saveProduct(Product("", "Oil"))
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 100, day, "EUR")
        purchases.recordShoppingLine("list", s, "i2", oil, 2, 300, day, "EUR")
        purchases.removeShoppingLine("i1")
        assertEquals(600L, purchases.observeAll().first().single().totalCents)
        purchases.removeShoppingLine("i2")
        assertTrue(purchases.observeAll().first().isEmpty())
        purchases.removeShoppingLine("i2") // already gone: harmless
        purchases.removeShoppingLine("never-ticked")
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 100, day, "EUR") // re-tick after the trip vanished
        assertEquals(100L, purchases.observeAll().first().single().totalCents)
    }

    @Test fun tickedOnAnotherDayMovesTheLine() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 100, day, "EUR")
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 110, day.plusDays(1), "EUR")
        val all = purchases.observeAll().first()
        assertEquals(1, all.size) // the first day's trip lost its only line and vanished
        assertEquals(day.plusDays(1), all.single().date)
        assertEquals(110L, all.single().totalCents)
    }

    // ---- editing a saved purchase ---------------------------------------------------------------------------

    private suspend fun draftOf(id: String): PurchaseDraft {
        val p = purchases.observe(id).first()!!
        val lines = purchases.observeLines(id).first().map {
            EditLine(it.id, it.productId?.let(ProductRef::Existing), it.label, it.quantity, it.unitCents, it.lineCents)
        }
        return PurchaseDraft(p.storeId, p.date, p.totalCents, lines)
    }

    private suspend fun records() = prices.observeAll().first()

    /** A receipt with milk (1.00) and rice (2 x 2.00). */
    private suspend fun receipt(): Triple<String, String, String> {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val rice = catalog.saveProduct(Product("", "Rice"))
        val id = purchases.saveReceipt(
            SavePlan(s, day, "EUR", 500, listOf(
                line("LECHE", ProductRef.Existing(milk), 1.0, 100, 100),
                line("ARROZ", ProductRef.Existing(rice), 2.0, 200, 400),
            )),
        )
        return Triple(id, milk, rice)
    }

    @Test fun editingAPriceCorrectsItsRecordAndLeavesTheRest() = runBlocking {
        val (id, milk, rice) = receipt()
        val before = records().associateBy { it.productId }
        val draft = draftOf(id)
        purchases.update(id, draft, draft.replace(0, draft.lines[0].copy(unitCents = 120, lineCents = 120)))

        val after = records().associateBy { it.productId }
        assertEquals(2, after.size)
        assertEquals(before.getValue(milk).id, after.getValue(milk).id)
        assertEquals(120L, after.getValue(milk).cents)
        assertEquals(before.getValue(rice), after.getValue(rice))
        assertEquals(520L, purchases.observe(id).first()!!.totalCents)
    }

    @Test fun anOfferOnAReceiptIsSavedAndSurvivesEditing() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val oat = catalog.saveProduct(Product("", "Oat milk"))
        // 2 x 1.00 with 0.50 off, marked as an offer: the record holds 0.75.
        val id = purchases.saveReceipt(
            SavePlan(s, day, "EUR", 150, listOf(
                line("LECHE", ProductRef.Existing(milk), 2.0, 100, 200, net = 150, record = 75)
                    .copy(recordOffer = true, recordOfferEnd = day.plusDays(2)),
            )),
        )
        val saved = records().single()
        assertTrue(saved.isOffer)
        assertEquals(day.plusDays(2), saved.offerEnd)

        var draft = draftOf(id)
        purchases.update(id, draft, draft.replace(0, draft.lines[0].copy(product = ProductRef.Existing(oat))))
        assertEquals(listOf(oat, 75L, true, day.plusDays(2)), records().single().let { listOf(it.productId, it.cents, it.isOffer, it.offerEnd) })

        draft = draftOf(id)
        purchases.update(id, draft, draft.replace(0, draft.lines[0].copy(unitCents = 120, lineCents = 190)))
        assertEquals(95L, records().single().cents)
        assertTrue(records().single().isOffer)

        draft = draftOf(id)
        purchases.update(id, draft, draft.copy(date = day.plusDays(5)))
        assertEquals(day.plusDays(5), records().single().offerEnd)
    }

    @Test fun removedAndAddedLinesRemoveAndAddTheirPrices() = runBlocking {
        val (id, milk, _) = receipt()
        val draft = draftOf(id)
        val edited = draft.remove(1)
            .add(EditLine(null, ProductRef.New("Tea", false), "Tea", 1.0, 300, 300))
            .add(EditLine(null, ProductRef.New("Ham", false), "Ham", 0.5, 1000, 500)) // a fraction of a counted product
        purchases.update(id, draft, edited)

        assertEquals(listOf("LECHE", "Tea", "Ham"), purchases.observeLines(id).first().map { it.label })
        val tea = catalog.observeProducts().first().first { it.name == "Tea" }.id
        assertEquals(setOf(milk to 100L, tea to 300L), records().map { it.productId to it.cents }.toSet())
        assertEquals(900L, purchases.observe(id).first()!!.totalCents)
        assertNull(aliases.mapFor(draft.storeId)[AliasMatcher.normalise("Tea")])
    }

    @Test fun changingTheProductMovesThePriceAndTheAlias() = runBlocking {
        val (id, _, rice) = receipt()
        val oat = catalog.saveProduct(Product("", "Oat milk"))
        val draft = draftOf(id)
        purchases.update(id, draft, draft.replace(0, draft.lines[0].copy(product = ProductRef.Existing(oat))))

        assertEquals(setOf(oat, rice), records().map { it.productId }.toSet())
        assertEquals("LECHE", purchases.observeLines(id).first().first().label)
        assertEquals(oat, aliases.mapFor(draft.storeId)[AliasMatcher.normalise("LECHE")])
    }

    @Test fun changingStoreAndDateMovesThePrices() = runBlocking {
        val (id, _, _) = receipt()
        val other = store("Lidl")
        val draft = draftOf(id)
        purchases.update(id, draft, draft.copy(storeId = other, date = day.minusDays(3)))

        assertEquals(2, records().size)
        assertTrue(records().all { it.storeId == other && it.recordedOn == day.minusDays(3) && it.source == "receipt" })
        val saved = purchases.observe(id).first()!!
        assertEquals(other, saved.storeId)
        assertEquals(500L, saved.totalCents)
        // The lines follow the new records: a later price edit changes them in place.
        val next = draftOf(id)
        purchases.update(id, next, next.replace(0, next.lines[0].copy(unitCents = 110, lineCents = 110)))
        assertEquals(listOf(110L, 200L), records().map { it.cents }.sorted())
    }

    @Test fun changingOnlyTheDateKeepsACorrectedPrice() = runBlocking {
        val (id, milk, _) = receipt()
        val record = records().first { it.productId == milk }
        prices.correct(record.id, 105, day, false, null)
        val draft = draftOf(id)
        purchases.update(id, draft, draft.copy(date = day.minusDays(1)))
        assertEquals(105L, records().first { it.id == record.id }.cents)
        assertEquals(day.minusDays(1), records().first { it.id == record.id }.recordedOn)
    }

    @Test fun editingADeletedPurchaseDoesNothing() = runBlocking {
        val (id, _, _) = receipt()
        val draft = draftOf(id)
        purchases.delete(id)
        purchases.update(id, draft, draft.copy(totalCents = 1))
        assertNull(purchases.observe(id).first())
        assertEquals(2, records().size)
    }

    @Test fun editingAShoppingLineFindsTheRecordItSaved() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 100, day, "EUR")
        val record = prices.add(milk, s, 100, "EUR", day, source = "shopping")
        val id = purchases.observeAll().first().single().id
        val draft = draftOf(id)
        purchases.update(id, draft, draft.replace(0, draft.lines[0].copy(unitCents = 90, lineCents = 90)))
        assertEquals(record, records().single().id)
        assertEquals(90L, records().single().cents)
    }

    @Test fun aRecordSharedByTwoShoppingLinesIsLeftAlone() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("a", s, "i1", milk, 1, 100, day, "EUR")
        purchases.recordShoppingLine("b", s, "i2", milk, 1, 100, day, "EUR")
        val record = prices.add(milk, s, 100, "EUR", day, source = "shopping")
        val id = purchases.observeAll().first().first().id
        val draft = draftOf(id)
        purchases.update(id, draft, draft.remove(0))
        assertEquals(record, records().single().id)
    }

    @Test fun anEditedShoppingTotalSurvivesLaterTicks() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 100, day, "EUR")
        val id = purchases.observeAll().first().single().id
        val draft = draftOf(id)
        purchases.update(id, draft, draft.copy(totalCents = 80))
        purchases.recordShoppingLine("list", s, "i2", milk, 2, 100, day, "EUR")
        assertEquals(280L, purchases.observe(id).first()!!.totalCents)
        purchases.removeShoppingLine("i2")
        assertEquals(80L, purchases.observe(id).first()!!.totalCents)
    }

    @Test fun onlyEditedRowsAreQueuedForSync() = runBlocking {
        // The outbox triggers come with the callback, which the shared database does not have.
        db.close()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        buildRepos(time)
        val (id, _, _) = receipt()
        val draft = draftOf(id)
        db.openHelper.writableDatabase.execSQL("INSERT OR REPLACE INTO sync_state (id,enabled,applying,cursor) VALUES (1,1,0,0)")
        db.openHelper.writableDatabase.execSQL("DELETE FROM sync_outbox")
        time.now = 9_000
        purchases.update(id, draft, draft.replace(0, draft.lines[0].copy(unitCents = 120, lineCents = 120)))

        val queued = mutableListOf<String>()
        db.openHelper.readableDatabase.query("SELECT tbl FROM sync_outbox").use { c -> while (c.moveToNext()) queued += c.getString(0) }
        assertEquals(listOf("price", "purchase", "purchase_line"), queued.sorted())
    }

    // ---- receipts ------------------------------------------------------------------------------------------

    @Test fun savingAReceiptCreatesProductsPricesPurchaseAndAliases() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Leche entera"))
        val plan = SavePlan(
            s, day, "EUR", 1459,
            listOf(
                line("LECHE ENTERA 1L", ProductRef.Existing(milk), 1.0, 89, 89),
                line("YOGUR NATURAL", ProductRef.New("Yogur", false), 2.0, 45, 90),
                line("YOGUR NATURAL BIO", ProductRef.New("yogur", false), 1.0, 60, 60), // same new name: one product
                line("PLATANO CANARIAS", ProductRef.New("Platano", true), 0.742, 215, 160),
                line("ACEITE OLIVA", ProductRef.New("Aceite", false), 1.0, 795, 795, net = 695),
                line("BOLSA", ProductRef.Existing(milk), 1.0, 10, 10, record = null), // no price record for this line
            ),
        )
        val id = purchases.saveReceipt(plan)

        val purchase = purchases.observe(id).first()!!
        assertEquals("receipt", purchase.source)
        assertEquals(1459L, purchase.totalCents)
        assertEquals(day, purchase.date)
        val lines = purchases.observeLines(id).first()
        assertEquals(6, lines.size)
        assertEquals(695L, lines.first { it.label == "ACEITE OLIVA" }.lineCents) // spend is net of the discount

        val products = catalog.observeProducts().first()
        assertEquals(1, products.count { it.name.equals("yogur", ignoreCase = true) })
        val banana = products.first { it.name == "Platano" }
        assertEquals("kg", banana.packUnit)
        assertEquals(1.0, banana.packSize ?: 0.0, 0.0)

        val records = prices.observeAll().first()
        assertEquals(5, records.size) // the bag line made no record
        assertTrue(records.all { it.source == "receipt" && it.recordedOn == day })
        assertEquals(795L, records.first { it.productId == products.first { p -> p.name == "Aceite" }.id }.cents) // gross, not net
        assertEquals(215L, records.first { it.productId == banana.id }.cents) // per kg

        val map = aliases.mapFor(s)
        assertEquals(milk, map[AliasMatcher.normalise("LECHE ENTERA 1L")])
        assertEquals(banana.id, map[AliasMatcher.normalise("PLATANO CANARIAS")])
    }

    @Test fun purchaseLinesReadBackInReceiptOrder() = runBlocking {
        val s = store()
        val labels = listOf("ZUMO", "ARROZ", "MANZANA", "AGUA", "PAN", "LECHE", "QUESO", "SAL")
        val plan = SavePlan(
            s, day, "EUR", 800,
            labels.map { line(it, ProductRef.New(it.lowercase(), false), 1.0, 100, 100) },
        )
        val id = purchases.saveReceipt(plan)
        assertEquals(labels, purchases.observeLines(id).first().map { it.label })
    }

    @Test fun aReceiptSaveIsAllOrNothing() = runBlocking {
        val failing = FailingTime(failOnId = 4)
        buildRepos(failing)
        val s = store() // id 1
        val plan = SavePlan(
            s, day, "EUR", 300,
            listOf(
                line("A", ProductRef.New("Aaa", false), 1.0, 100, 100),
                line("B", ProductRef.New("Bbb", false), 1.0, 100, 100),
                line("C", ProductRef.New("Ccc", false), 1.0, 100, 100),
            ),
        )
        try { purchases.saveReceipt(plan); fail("expected the save to fail") } catch (_: IllegalStateException) {}
        assertTrue(purchases.observeAll().first().isEmpty())
        assertTrue(catalog.observeProducts().first().isEmpty())
        assertTrue(prices.observeAll().first().isEmpty())
        assertTrue(aliases.mapFor(s).isEmpty())
    }

    @Test fun rescanningTheSamePaperIsDetectedUntilItIsDeleted() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val plan = SavePlan(s, day, "EUR", 89, listOf(line("MILK", ProductRef.Existing(milk), 1.0, 89, 89)))
        assertNull(purchases.duplicateOf(s, day, 89))
        val id = purchases.saveReceipt(plan)
        assertEquals(id, purchases.duplicateOf(s, day, 89)?.id)
        assertNull(purchases.duplicateOf(s, day, 90))
        assertNull(purchases.duplicateOf(s, day.plusDays(1), 89))
        purchases.delete(id)
        assertNull(purchases.duplicateOf(s, day, 89))
        assertTrue(purchases.observeAll().first().isEmpty())
        assertEquals(1, prices.observeAll().first().size) // the price you saw stays
    }

    @Test fun aReceiptCanReplaceTheTickedTripOfTheSameDay() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        purchases.recordShoppingLine("list", s, "i1", milk, 1, 100, day, "EUR")
        assertNotNull(purchases.shoppingTripAt(s, day))
        assertNull(purchases.shoppingTripAt(s, day.plusDays(1)))
        purchases.saveReceipt(SavePlan(s, day, "EUR", 105, listOf(line("MILK", ProductRef.Existing(milk), 1.0, 105, 105))), replaceShopping = true)
        val all = purchases.observeAll().first()
        assertEquals(listOf("receipt"), all.map { it.source })
        assertEquals(105L, all.single().totalCents)
        assertNull(purchases.shoppingTripAt(s, day))
    }

    @Test fun aLaterReceiptRelearnsTheAliasForADifferentProduct() = runBlocking {
        val s = store()
        val a = catalog.saveProduct(Product("", "Milk A"))
        val b = catalog.saveProduct(Product("", "Milk B"))
        purchases.saveReceipt(SavePlan(s, day, "EUR", 89, listOf(line("LECHE 1L", ProductRef.Existing(a), 1.0, 89, 89))))
        purchases.saveReceipt(SavePlan(s, day.plusDays(1), "EUR", 90, listOf(line("LECHE 1L", ProductRef.Existing(b), 1.0, 90, 90))))
        assertEquals(b, aliases.mapFor(s)[AliasMatcher.normalise("LECHE 1L")])
        assertTrue(aliases.mapFor("other-store").isEmpty())
    }

    // ---- editing receipt names ----------------------------------------------------------------------------

    private suspend fun names() = aliases.observe().first().map { Triple(it.storeId, it.key, it.productId) }.toSet()

    @Test fun aNameCanBeAddedEditedAndDeleted() = runBlocking {
        val s = store()
        val other = store("Dia")
        val a = catalog.saveProduct(Product("", "Milk A"))
        val b = catalog.saveProduct(Product("", "Milk B"))
        assertTrue(aliases.save(null, s, a, "LECHE  Entera 1L"))
        assertEquals(setOf(Triple(s, "leche entera 1l", a)), names())
        val id = aliases.observe().first().single().id
        time.now += 1000
        assertTrue(aliases.save(id, other, b, "LECHE SEMI 1L"))
        assertEquals(setOf(Triple(other, "leche semi 1l", b)), names())
        assertEquals(id, aliases.observe().first().single().id)
        assertTrue(aliases.mapFor(s).isEmpty())
        time.now += 1000
        aliases.delete(id)
        assertTrue(names().isEmpty())
        // Adding it again revives the same row.
        assertTrue(aliases.save(null, other, a, "leche semi 1l"))
        assertEquals(id, aliases.observe().first().single().id)
    }

    @Test fun aNameSavedOverAnotherTakesItsPlace() = runBlocking {
        val s = store()
        val a = catalog.saveProduct(Product("", "Milk A"))
        val b = catalog.saveProduct(Product("", "Milk B"))
        aliases.save(null, s, a, "LECHE")
        aliases.save(null, s, b, "PAN")
        val bread = aliases.observe().first().single { it.key == "pan" }.id
        time.now += 1000
        aliases.save(bread, s, b, "LECHE")
        assertEquals(setOf(Triple(s, "leche", b)), names())
        assertEquals(1, db.aliases().all().count { it.deletedAt == null })
    }

    @Test fun deletingANameAlsoDeletesItsDuplicates() = runBlocking {
        db.aliases().upsertAll(listOf(
            ReceiptAliasEntity("old", "s", "leche", "a", 1, 1, null),
            ReceiptAliasEntity("new", "s", "leche", "b", 2, 2, null),
        ))
        assertEquals(listOf("new"), aliases.observe().first().map { it.id })
        aliases.delete("new")
        assertTrue(aliases.mapFor("s").isEmpty())
    }

    @Test fun unusableNamesAndEditsOfDeletedNamesChangeNothing() = runBlocking {
        val s = store()
        assertFalse(aliases.save(null, s, "p", " - * "))
        assertFalse(aliases.save(null, s, "p", "x".repeat(201)))
        aliases.save(null, s, "p", "LECHE")
        val id = aliases.observe().first().single().id
        aliases.delete(id)
        aliases.save(id, s, "p", "PAN")
        assertTrue(names().isEmpty())
    }

    @Test fun aReceiptRemembersTheChosenNamesInsteadOfThePrintedText() = runBlocking {
        val s = store()
        val a = catalog.saveProduct(Product("", "Milk"))
        val id = purchases.saveReceipt(SavePlan(s, day, "EUR", 178, listOf(
            line("LECNE 1L", ProductRef.Existing(a), 1.0, 89, 89).copy(aliasTexts = listOf("LECHE 1L", "LECHE ENT 1L")),
            line("PAN", ProductRef.Existing(a), 1.0, 89, 89).copy(aliasTexts = emptyList()),
        )))
        assertEquals(setOf("leche 1l", "leche ent 1l"), aliases.mapFor(s).keys)
        assertEquals(listOf("LECNE 1L", "PAN"), purchases.observeLines(id).first().map { it.label })
    }

    // ---- backup v2 and v3 ---------------------------------------------------------------------------------

    @Test fun aVersion2BackupStillParsesAndImports() = runBlocking {
        val v2 = """{"version":2,"products":[{"id":"p","name":"Milk","favourite":true,"createdAt":1,"updatedAt":1}],
            "stores":[{"id":"s","name":"A","createdAt":1,"updatedAt":1}],"tags":[{"id":"t","productId":"p","tag":"dairy","createdAt":1,"updatedAt":1}]}"""
        val file = backup.parse(v2)
        assertEquals(2, file.version)
        assertTrue(file.purchases.isEmpty())
        backup.importReplace(file)
        assertEquals(listOf("dairy"), catalog.observeProducts().first().single().tags)
        assertTrue(purchases.observeAll().first().isEmpty())
    }

    @Test fun purchasesLinesAndAliasesRoundTripThroughBackup() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val id = purchases.saveReceipt(SavePlan(s, day, "EUR", 89, listOf(line("LECHE 1L", ProductRef.Existing(milk), 1.0, 89, 89))))
        val text = backup.export("EUR")
        assertTrue(text.contains("\"version\":${app.example.pricetracker.data.backup.BackupFile.CURRENT_VERSION}"))
        val parsed = backup.parse(text)
        assertEquals(1, parsed.purchases.size)
        assertEquals(1, parsed.purchaseLines.size)
        assertEquals(1, parsed.aliases.size)

        db.clearAllTables()
        backup.importReplace(parsed)
        assertEquals(id, purchases.observeAll().first().single().id)
        assertEquals(1, purchases.observeLines(id).first().size)
        assertEquals(milk, aliases.mapFor(s)[AliasMatcher.normalise("LECHE 1L")])
    }

    @Test fun mergeKeepsTheNewerPurchaseAndAddsNewOnes() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val id = purchases.saveReceipt(SavePlan(s, day, "EUR", 89, listOf(line("LECHE", ProductRef.Existing(milk), 1.0, 89, 89))))
        val file = backup.parse(backup.export("EUR"))
        time.now += 100
        purchases.delete(id) // this phone deleted it later: the delete must win over the file's older row
        val extra = file.purchases.first().copy(id = "from-other", totalCents = 500, updatedAt = time.now + 1)
        backup.importMerge(file.copy(purchases = file.purchases + extra))
        val all = purchases.observeAll().first()
        assertEquals(listOf("from-other"), all.map { it.id })
        assertEquals(500L, all.single().totalCents)
    }

    @Test fun parseDropsBrokenPurchaseRows() {
        val cleaned = backup.parse(
            """{"version":3,"products":[{"id":"p","name":"A","createdAt":1,"updatedAt":1}],
               "stores":[{"id":"s","name":"S","createdAt":1,"updatedAt":1}],
               "purchases":[{"id":"ok","storeId":"s","dateEpochDay":1,"totalCents":5,"createdAt":1,"updatedAt":1},
                            {"id":"neg","storeId":"s","dateEpochDay":1,"totalCents":-5,"createdAt":1,"updatedAt":1},
                            {"id":"nostore","storeId":"x","dateEpochDay":1,"totalCents":5,"createdAt":1,"updatedAt":1}],
               "purchaseLines":[{"id":"l1","purchaseId":"ok","productId":"gone","label":"X","createdAt":1,"updatedAt":1},
                                {"id":"l2","purchaseId":"neg","label":"Y","createdAt":1,"updatedAt":1}],
               "aliases":[{"id":"a1","storeId":"s","aliasKey":"x","productId":"p","createdAt":1,"updatedAt":1},
                          {"id":"a2","storeId":"s","aliasKey":" ","productId":"p","createdAt":1,"updatedAt":1},
                          {"id":"a3","storeId":"s","aliasKey":"x","productId":"gone","createdAt":1,"updatedAt":1}]}""",
        )
        assertEquals(listOf("ok"), cleaned.purchases.map { it.id })
        assertEquals(listOf("l1"), cleaned.purchaseLines.map { it.id })
        assertNull(cleaned.purchaseLines.single().productId) // dangling product reference cleared, line kept
        assertEquals(listOf("a1"), cleaned.aliases.map { it.id })
    }

    // ---- receipt photos and settings -----------------------------------------------------------------------

    private fun pngUri(w: Int, h: Int): Uri {
        val file = File(context.cacheDir, "receipt-$w x $h.png")
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { file.outputStream().use { out -> it.compress(Bitmap.CompressFormat.PNG, 100, out) } }
        return Uri.fromFile(file)
    }

    @Test fun aKeptReceiptPhotoIsScaledStoredAndRemoved() = runBlocking {
        val s = store()
        val milk = catalog.saveProduct(Product("", "Milk"))
        val id = purchases.saveReceipt(SavePlan(s, day, "EUR", 89, listOf(line("MILK", ProductRef.Existing(milk), 1.0, 89, 89))))
        val images = ReceiptImageStore(context, db.purchases(), time)
        assertTrue(images.save(id, pngUri(2000, 1000)))
        val bmp = images.load(id)!!
        assertEquals(1600, bmp.width)
        assertEquals(800, bmp.height)
        assertNotNull(purchases.observe(id).first()?.photoVersion)

        images.delete(id)
        assertNull(images.load(id))
        assertNull(purchases.observe(id).first()?.photoVersion)
        assertFalse(images.save("../escape", pngUri(100, 100)))
    }

    @Test fun keepReceiptPhotosIsOffByDefault() = runBlocking {
        val settings = SettingsRepository(context)
        assertFalse(settings.settings.first().keepReceiptPhotos)
        settings.setKeepReceiptPhotos(true)
        assertTrue(settings.settings.first().keepReceiptPhotos)
        settings.setKeepReceiptPhotos(false)
        assertFalse(settings.settings.first().keepReceiptPhotos)
    }
}
