package app.example.pricetracker.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.backup.BackupException
import app.example.pricetracker.data.backup.BackupRepository
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.PurchaseEntity
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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

/** The ZIP backup: data plus product and receipt photos. */
@GraphicsMode(GraphicsMode.Mode.NATIVE) // BitmapFactory really decodes (or rejects) bytes
@RunWith(RobolectricTestRunner::class)
class BackupZipTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val time = FakeTime()
    private lateinit var db: AppDatabase
    private lateinit var catalog: CatalogRepository
    private lateinit var photos: PhotoStore
    private lateinit var receipts: ReceiptImageStore
    private lateinit var backup: BackupRepository
    private lateinit var productId: String

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        photos = PhotoStore(context, db.products(), time)
        receipts = ReceiptImageStore(context, db.purchases(), time)
        backup = BackupRepository(db, photos, receipts, time)
        clearFiles()
        val store = catalog.saveStore(Store("", "Shop"))
        productId = catalog.saveProduct(Product("", "Milk"))
        assertTrue(photos.save(productId, imageUri(600, 600)))
        db.purchases().upsert(PurchaseEntity("buy", store, 20000, 100, "EUR", "receipt", null, null, 1, 1, null))
        assertTrue(receipts.save("buy", imageUri(800, 1200)))
    }

    @After fun tearDown() { db.close(); clearFiles() }

    private fun clearFiles() {
        File(context.filesDir, "photos").deleteRecursively()
        File(context.filesDir, "receipts").deleteRecursively()
    }

    private fun imageUri(w: Int, h: Int): Uri {
        val file = File(context.cacheDir, "zip-$w-$h.png")
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { file.outputStream().use { out -> it.compress(Bitmap.CompressFormat.PNG, 100, out) } }
        return Uri.fromFile(file)
    }

    private suspend fun exported(includeReceipts: Boolean = true): File {
        val file = File.createTempFile("backup", ".zip", context.cacheDir)
        file.outputStream().use { backup.exportZip(it, "EUR", includeReceipts) }
        return file
    }

    private fun zipOf(vararg entries: Pair<String, ByteArray>): File {
        val file = File.createTempFile("made", ".zip", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
        return file
    }

    private suspend fun wipe() { db.clearAllTables(); photos.clearAll(); receipts.clearAll() }

    private suspend fun assertRejected(file: File) {
        try { backup.open(file); fail() } catch (_: BackupException) {}
    }

    @Test fun replaceRestoresBothKindsOfPhoto() = runBlocking {
        val product = photos.readBytes(productId)!!
        val receipt = receipts.readBytes("buy")!!
        val before = db.purchases().allPurchases().single()
        val file = exported()
        ZipFile(file).use { zip ->
            assertEquals(setOf("backup.json", "photos/$productId.jpg", "receipts/buy.jpg"), zip.entries().toList().map { it.name }.toSet())
        }
        wipe()
        time.now += 1000
        val loaded = backup.open(file)
        assertEquals(1, loaded.productPhotos)
        assertEquals(setOf("buy"), loaded.receiptPhotoIds)
        backup.importReplace(loaded)

        assertArrayEquals(product, photos.readBytes(productId))
        assertArrayEquals(receipt, receipts.readBytes("buy"))
        val row = db.purchases().allPurchases().single()
        assertNotNull(row.photoUpdatedAt)
        assertEquals(before.updatedAt, row.updatedAt) // a restored photo is not an edit
    }

    @Test fun mergeIntoAnEmptyPhoneRestoresPhotos() = runBlocking {
        val file = exported()
        wipe()
        backup.importMerge(backup.open(file))
        assertTrue(photos.exists(productId))
        assertTrue(receipts.exists("buy"))
    }

    @Test fun receiptPhotosCanBeLeftOut() = runBlocking {
        val loaded = backup.open(exported(includeReceipts = false))
        assertTrue(loaded.receiptPhotoIds.isEmpty())
        backup.importReplace(loaded)
        assertTrue(photos.exists(productId))
        assertFalse(receipts.exists("buy"))
        assertNull(db.purchases().allPurchases().single().photoUpdatedAt)
    }

    @Test fun mergeKeepsAnExistingReceiptPhoto() = runBlocking {
        val file = exported()
        assertTrue(receipts.save("buy", imageUri(300, 300)))
        val kept = receipts.readBytes("buy")!!
        backup.importMerge(backup.open(file))
        assertArrayEquals(kept, receipts.readBytes("buy"))
    }

    @Test fun mergeDoesNotBringBackARemovedReceiptPhoto() = runBlocking {
        val file = exported()
        time.now += 1000
        receipts.delete("buy")
        backup.importMerge(backup.open(file))
        assertFalse(receipts.exists("buy"))
        assertNull(db.purchases().allPurchases().single().photoUpdatedAt)
    }

    @Test fun aBadImageEntryIsSkipped() = runBlocking {
        val json = ZipFile(exported()).use { it.getInputStream(it.getEntry("backup.json")).readBytes() }
        val file = zipOf(
            "backup.json" to json,
            "photos/$productId.jpg" to ByteArray(PhotoStore.MAX_BYTES + 1),
            "receipts/buy.jpg" to "not an image".toByteArray(),
            "receipts/../../escape.jpg" to ByteArray(10),
        )
        // Android refuses ".." entry names on some versions: either way nothing is written outside.
        val loaded = try { backup.open(file) } catch (_: BackupException) { return@runBlocking }
        backup.importReplace(loaded)
        assertFalse(photos.exists(productId))
        assertFalse(receipts.exists("buy"))
        assertNull(db.products().get(productId)!!.photoUpdatedAt)
        assertFalse(File(context.filesDir, "escape.jpg").exists())
    }

    @Test fun brokenArchivesAreRejectedWithoutChangingAnything() = runBlocking {
        val good = exported().readBytes()
        assertRejected(File.createTempFile("cut", ".zip", context.cacheDir).apply { writeBytes(good.copyOf(good.size / 2)) })
        assertRejected(zipOf("other.txt" to "x".toByteArray()))
        assertRejected(zipOf("backup.json" to "nonsense".toByteArray()))
        assertRejected(zipOf("backup.json" to ByteArray(32 * 1024 * 1024 + 1)))
        assertTrue(photos.exists(productId))
        assertTrue(receipts.exists("buy"))
    }

    @Test fun anOldJsonFileStillOpensAndImports() = runBlocking {
        val bytes = ByteArrayOutputStream().apply { write(backup.export("EUR").toByteArray()) }.toByteArray()
        val file = File.createTempFile("old", ".json", context.cacheDir).apply { writeBytes(bytes) }
        wipe()
        val loaded = backup.open(file)
        assertNull(loaded.archive)
        assertEquals(1, loaded.productPhotos)
        backup.importReplace(loaded)
        assertTrue(photos.exists(productId))
    }
}
