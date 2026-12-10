package app.example.pricetracker.data.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import app.example.pricetracker.data.db.PurchaseDao
import app.example.pricetracker.data.repo.TimeSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The photo of a scanned receipt, kept only when the user turns on "Keep receipt photos" (off by default). One file per
 * purchase, `filesDir/receipts/<purchaseId>.jpg`, at most [MAX_SIDE] px so a printed total stays readable. They sync
 * only in the `sync` flavour and only when the user turns on receipt photo sync there (the purchase attachment
 * `receipt`); a backup includes them unless the user leaves them out.
 */
@Singleton
class ReceiptImageStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val purchases: PurchaseDao,
    private val time: TimeSource,
) {
    private val dir get() = File(context.filesDir, "receipts")

    private fun fileFor(purchaseId: String): File? =
        if (ImageFiles.SAFE_ID.matches(purchaseId)) File(dir, "$purchaseId.jpg") else null

    suspend fun save(purchaseId: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val target = fileFor(purchaseId) ?: return@withContext false
        val bitmap = ImageFiles.decodeScaled(context, uri, MAX_SIDE) ?: return@withContext false
        try {
            ImageFiles.writeJpeg(bitmap, target, QUALITY)
        } finally {
            bitmap.recycle()
        }
        purchases.setPhoto(purchaseId, time.nowMillis(), time.nowMillis())
        true
    }

    /** A scaled, EXIF-rotated copy of a receipt image for text recognition (longest side at most [maxSide]). */
    suspend fun decodeForRecognition(uri: Uri, maxSide: Int = RECOGNITION_SIDE): Bitmap? =
        withContext(Dispatchers.IO) { ImageFiles.decodeScaled(context, uri, maxSide) }

    suspend fun load(purchaseId: String): Bitmap? = withContext(Dispatchers.IO) {
        val file = fileFor(purchaseId)?.takeIf { it.isFile } ?: return@withContext null
        BitmapFactory.decodeFile(file.path)
    }

    fun exists(purchaseId: String): Boolean = fileFor(purchaseId)?.isFile == true

    /** The stored JPEG, or null when the purchase has none. */
    suspend fun readBytes(purchaseId: String): ByteArray? = withContext(Dispatchers.IO) {
        fileFor(purchaseId)?.takeIf { it.isFile }?.readBytes()
    }

    /**
     * Restores a photo from a backup (untrusted, see [ImageFiles.writeUntrusted]). The photo is local to this phone,
     * so the row's `updatedAt` stays: a new one could beat a newer edit made on a synced device.
     */
    suspend fun restore(purchaseId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val target = fileFor(purchaseId) ?: return@withContext false
        if (!ImageFiles.writeUntrusted(bytes, target, MAX_SIDE, QUALITY, MAX_BYTES)) return@withContext false
        purchases.setPhotoStamp(purchaseId, time.nowMillis())
        true
    }

    /**
     * Writes a photo downloaded by sync (untrusted, like a backup's) without touching the database: the caller sets the
     * stamp together with its sync bookkeeping, so the row is not queued to be sent back.
     */
    suspend fun writeDownloaded(purchaseId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val target = fileFor(purchaseId) ?: return@withContext false
        ImageFiles.writeUntrusted(bytes, target, MAX_SIDE, QUALITY, MAX_BYTES)
    }

    /** Removes the file of a purchase that was deleted. */
    suspend fun delete(purchaseId: String) = withContext(Dispatchers.IO) {
        fileFor(purchaseId)?.delete()
        purchases.setPhoto(purchaseId, null, time.nowMillis())
    }

    /** Removes every receipt photo (used before a full restore, which erases all purchases). */
    suspend fun clearAll() = withContext(Dispatchers.IO) { dir.listFiles()?.forEach { it.delete() }; Unit }

    /** Deletes receipt photos whose purchase is gone or deleted (for example deleted on another device). */
    suspend fun sweepOrphans() = withContext(Dispatchers.IO) { ImageFiles.sweep(dir, purchases.idsWithPhoto().toSet()) }

    companion object {
        const val MAX_SIDE = 1600
        const val QUALITY = 75
        const val RECOGNITION_SIDE = 2000
        /** Upper bound for one receipt photo coming from a backup file. */
        const val MAX_BYTES = 3 * 1024 * 1024
    }
}
