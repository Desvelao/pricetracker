package app.example.pricetracker.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.backup.BackupFile
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

// Native graphics: BitmapFactory really decodes (or rejects) bytes, as on a device. The default fake accepts anything.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
class Phase3DataTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private lateinit var photos: PhotoStore
    private lateinit var backup: BackupRepository

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        photos = PhotoStore(context, db.products(), time)
        backup = BackupRepository(db, photos, ReceiptImageStore(ApplicationProvider.getApplicationContext(), db.purchases(), time), time)
        File(context.filesDir, "photos").deleteRecursively()
    }

    @After fun tearDown() { db.close(); File(context.filesDir, "photos").deleteRecursively() }

    // ---- tags, barcodes, favourite ------------------------------------------------------------------------

    @Test fun tagsAreNormalisedDiffedAndRevived() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk", tags = listOf("Fresh", "fresh", " Dairy ", "")))
        assertEquals(listOf("dairy", "fresh"), catalog.observeProducts().first().single().tags)

        catalog.saveProduct(Product(id, "Milk", tags = listOf("dairy")))
        assertEquals(listOf("dairy"), catalog.observeProducts().first().single().tags)
        assertEquals(2, db.products().tagsOf(id).size) // soft deleted, not removed

        catalog.saveProduct(Product(id, "Milk", tags = listOf("dairy", "fresh")))
        assertEquals(listOf("dairy", "fresh"), catalog.observeProducts().first().single().tags)
        assertEquals(2, db.products().tagsOf(id).size) // revived, not duplicated
        assertEquals(listOf("dairy", "fresh"), catalog.observeAllTags().first())
    }

    @Test fun barcodeLookupFindsLiveProductsOnly() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk", barcodes = listOf(" 8410000000012 ", "8410000000029")))
        assertEquals(id, catalog.productForBarcode("8410000000029")?.id)
        assertEquals(listOf("8410000000012", "8410000000029"), catalog.observeProducts().first().single().barcodes)

        catalog.saveProduct(Product(id, "Milk", barcodes = listOf("8410000000012")))
        assertNull(catalog.productForBarcode("8410000000029"))

        catalog.deleteProduct(id)
        assertNull(catalog.productForBarcode("8410000000012"))
        assertNull(catalog.productForBarcode("unknown"))
    }

    @Test fun aBarcodeBelongsToOneProduct() = runBlocking {
        val a = catalog.saveProduct(Product("", "Milk", barcodes = listOf("111")))
        val b = catalog.saveProduct(Product("", "Store milk"))
        catalog.addBarcode(b, "111") // scan "add to existing": the code moves
        assertEquals(b, catalog.productForBarcode("111")?.id)
        assertTrue(catalog.observeProducts().first().first { it.id == a }.barcodes.isEmpty())
        catalog.saveProduct(Product(a, "Milk", barcodes = listOf("111"))) // a form claiming it moves it back
        assertEquals(a, catalog.productForBarcode("111")?.id)
        assertTrue(catalog.observeProducts().first().first { it.id == b }.barcodes.isEmpty())
        catalog.addBarcode(a, "  ") // blank is ignored
        assertEquals(listOf("111"), catalog.observeProducts().first().first { it.id == a }.barcodes)
    }

    @Test fun favouriteToggleAndSaveKeepIt() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        catalog.setFavourite(id, true)
        assertTrue(catalog.observeProducts().first().single().favourite)
        catalog.saveProduct(Product(id, "Milk 2", favourite = true))
        assertTrue(catalog.observeProducts().first().single().favourite)
        catalog.setFavourite(id, false)
        assertFalse(catalog.observeProducts().first().single().favourite)
    }

    @Test fun savingAProductKeepsItsPhoto() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        assertTrue(photos.save(id, pngUri(1000, 500)))
        val before = catalog.observeProducts().first().single().photoVersion
        assertNotNull(before)
        catalog.saveProduct(Product(id, "Whole milk"))
        assertEquals(before, catalog.observeProducts().first().single().photoVersion)
    }

    // ---- photos -------------------------------------------------------------------------------------------

    private fun pngUri(w: Int, h: Int): Uri {
        val file = File(context.cacheDir, "src-$w x $h.png")
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            file.outputStream().use { out -> it.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
        return Uri.fromFile(file)
    }

    @Test fun photoIsScaledStoredAndRemoved() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        assertTrue(photos.save(id, pngUri(1000, 500)))
        val bmp = photos.load(id)!!
        assertEquals(480, bmp.width)
        assertEquals(240, bmp.height)
        assertNotNull(db.products().get(id)?.photoUpdatedAt)
        assertTrue(photos.exists(id))

        photos.delete(id)
        assertNull(photos.load(id))
        assertNull(db.products().get(id)?.photoUpdatedAt)
        // The correction is a new edit, so sync can carry it to other devices.
        assertTrue(db.products().get(id)!!.updatedAt >= time.now)
    }

    @Test fun sweepDeletesPhotoFilesNobodyClaimsButKeepsFreshOnesAndClaimedOnes() = runBlocking {
        val claimed = catalog.saveProduct(Product("", "Milk"))
        photos.save(claimed, pngUri(100, 100))
        val orphan = java.io.File(context.filesDir, "photos/orphan.jpg").apply { writeBytes(byteArrayOf(1)) }
        val fresh = java.io.File(context.filesDir, "photos/fresh.jpg").apply { writeBytes(byteArrayOf(1)) }
        orphan.setLastModified(System.currentTimeMillis() - 10 * 60_000)
        photos.sweepOrphans()
        assertFalse(orphan.exists())
        assertTrue(fresh.exists()) // younger than the grace period: its row may not be written yet
        assertTrue(photos.exists(claimed))
    }

    @Test fun mergeLeavesPhotoClaimsOfProductsOutsideTheFileAlone() = runBlocking {
        val other = catalog.saveProduct(Product("", "Rice"))
        db.products().setPhoto(other, 55, time.now) // as if a pulled row claims a photo that is still downloading
        val id = catalog.saveProduct(Product("", "Milk"))
        val file = backup.parse(backup.export("EUR"))
        backup.importMerge(file.copy(products = file.products.filter { it.id == id }))
        assertEquals(55L, db.products().get(other)?.photoUpdatedAt)
    }

    @Test fun restoredPngIsStoredAsAScaledJpegAndNoTmpFileIsLeft() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        val png = File(context.cacheDir, "big.png")
        Bitmap.createBitmap(1500, 1000, Bitmap.Config.ARGB_8888).also { png.outputStream().use { out -> it.compress(Bitmap.CompressFormat.PNG, 100, out) } }
        assertTrue(photos.writeBase64(id, java.util.Base64.getEncoder().encodeToString(png.readBytes())))
        val stored = File(context.filesDir, "photos/$id.jpg")
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(stored.path, bounds)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertEquals(480, maxOf(bounds.outWidth, bounds.outHeight))
        assertEquals(listOf("$id.jpg"), stored.parentFile!!.list()!!.toList())
    }

    @Test fun photoRejectsUnreadableInputAndUnsafeIds() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        val junk = File(context.cacheDir, "junk.bin").apply { writeBytes(ByteArray(100) { 7 }) }
        assertFalse(photos.save(id, Uri.fromFile(junk)))
        assertFalse(photos.save("../escape", pngUri(100, 100)))
        assertFalse(photos.writeBase64("../escape", "AAAA"))
        assertFalse(photos.writeBase64(id, "not base64 !!!"))
        assertFalse(photos.writeBase64(id, java.util.Base64.getEncoder().encodeToString(ByteArray(PhotoStore.MAX_BYTES + 1))))
        assertFalse(photos.writeBase64(id, java.util.Base64.getEncoder().encodeToString(ByteArray(50) { 1 }))) // not an image
        assertFalse(photos.exists(id))
    }

    // ---- backup v1 and v2 ---------------------------------------------------------------------------------

    private val v1File = """
        {"version":1,"exportedAt":5,"currency":"EUR",
         "products":[{"id":"p","name":"Milk","packSize":1.0,"packUnit":"L","createdAt":1,"updatedAt":1}],
         "stores":[{"id":"s","name":"Store A","createdAt":1,"updatedAt":1}],
         "prices":[{"id":"r","productId":"p","storeId":"s","cents":95,"currency":"EUR","recordedOn":20000,"createdAt":1,"updatedAt":1}],
         "barcodes":[{"id":"b","productId":"p","code":"123","createdAt":1,"updatedAt":1}],
         "lists":[{"id":"l","name":"Weekly","createdAt":1,"updatedAt":1}],
         "items":[{"id":"i","listId":"l","productId":"p","quantity":2,"createdAt":1,"updatedAt":1}]}
    """.trimIndent()

    @Test fun version1BackupStillParsesAndImports() = runBlocking {
        val file = backup.parse(v1File)
        assertEquals(1, file.version)
        assertTrue(file.tags.isEmpty())
        assertTrue(file.photos.isEmpty())
        backup.importReplace(file)
        val product = catalog.observeProducts().first().single()
        assertEquals("Milk", product.name)
        assertFalse(product.favourite)
        assertEquals(listOf("123"), product.barcodes)
        assertEquals(95L, prices.observeAll().first().single().cents)
    }

    @Test fun version2RoundTripKeepsTagsFavouriteAndPhoto() = runBlocking {
        val store = catalog.saveStore(Store("", "Store A"))
        val id = catalog.saveProduct(Product("", "Milk", favourite = true, tags = listOf("dairy"), barcodes = listOf("123")))
        prices.add(id, store, 100, "EUR", LocalDate.of(2026, 11, 1))
        photos.save(id, pngUri(600, 600))

        val text = backup.export("EUR")
        assertTrue(text.contains("\"version\":${BackupFile.CURRENT_VERSION}"))
        val parsed = backup.parse(text)
        assertEquals(1, parsed.photos.size)

        db.clearAllTables()
        photos.clearAll()
        assertFalse(photos.exists(id))
        backup.importReplace(parsed)

        val product = catalog.observeProducts().first().single()
        assertTrue(product.favourite)
        assertEquals(listOf("dairy"), product.tags)
        assertTrue(product.hasPhoto)
        assertTrue(photos.exists(id))
        assertEquals(480, photos.load(id)!!.width)
    }

    @Test fun mergeRestoresPhotoOnlyWhenFileRowWon() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        photos.save(id, pngUri(300, 300))
        val fromThisPhone = backup.parse(backup.export("EUR"))

        // Another phone: same product, older than this phone's later edit, with a different photo.
        time.now += 1000
        catalog.saveProduct(Product(id, "Whole milk")) // this phone's row is now newer than the file's
        photos.delete(id)
        backup.importMerge(fromThisPhone)
        assertEquals("Whole milk", catalog.observeProducts().first().single().name) // local edit won
        assertFalse(catalog.observeProducts().first().single().hasPhoto)            // file row lost: no photo restored
        assertFalse(photos.exists(id))

        // A newer file row wins and its photo comes with it.
        val newer = fromThisPhone.copy(products = fromThisPhone.products.map { it.copy(updatedAt = time.now + 5000, name = "Milk 1L") })
        backup.importMerge(newer)
        assertEquals("Milk 1L", catalog.observeProducts().first().single().name)
        assertTrue(catalog.observeProducts().first().single().hasPhoto)
        assertTrue(photos.exists(id))
    }

    @Test fun mergeDropsPhotoClaimWithoutFile() = runBlocking {
        val id = catalog.saveProduct(Product("", "Milk"))
        val file = backup.parse(backup.export("EUR"))
        val claimsPhoto = file.copy(products = file.products.map { it.copy(photoUpdatedAt = 99, updatedAt = time.now + 100) })
        backup.importMerge(claimsPhoto) // no photo data in the file
        assertNull(db.products().get(id)?.photoUpdatedAt)
    }

    @Test fun parseDropsInvalidTagsAndPhotosForUnknownProducts() {
        val cleaned = backup.parse(
            """{"version":2,"products":[{"id":"p","name":"A","createdAt":1,"updatedAt":1}],
               "tags":[{"id":"t1","productId":"p","tag":" Dairy ","createdAt":1,"updatedAt":1},
                       {"id":"t2","productId":"p","tag":"   ","createdAt":1,"updatedAt":1},
                       {"id":"t3","productId":"x","tag":"orphan","createdAt":1,"updatedAt":1}],
               "photos":[{"productId":"p","data":"AAAA"},{"productId":"x","data":"AAAA"}]}""",
        )
        assertEquals(listOf("dairy"), cleaned.tags.map { it.tag })
        assertEquals(listOf("p"), cleaned.photos.map { it.productId })
    }
}
