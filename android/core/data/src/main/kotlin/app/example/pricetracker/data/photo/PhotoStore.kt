package app.example.pricetracker.data.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import app.example.pricetracker.data.db.ProductDao
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.protocol.Protocol
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One small photo per product, kept as `filesDir/photos/<productId>.jpg`. Photos are scaled down to
 * [MAX_SIDE] px and re-encoded as JPEG, so they stay small enough to travel inside a backup file.
 * The database only stores when the photo last changed (`photoUpdatedAt`).
 */
@Singleton
class PhotoStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val products: ProductDao,
    private val time: TimeSource,
) {
    private val dir get() = File(context.filesDir, "photos")

    /** Product ids come from backup files (untrusted) and become file names, so only plain ids are allowed. */
    private fun fileFor(productId: String): File? =
        if (SAFE_ID.matches(productId)) File(dir, "$productId.jpg") else null

    /** Reads an image from [uri] (camera or gallery), scales it, fixes its rotation and stores it. */
    suspend fun save(productId: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val target = fileFor(productId) ?: return@withContext false
        val bitmap = decodeScaled(uri) ?: return@withContext false
        try {
            writeJpeg(bitmap, target)
        } finally {
            bitmap.recycle()
        }
        products.setPhoto(productId, time.nowMillis(), time.nowMillis())
        true
    }

    /** A scaled, rotated copy of a picked or captured image, for showing before it is saved. */
    suspend fun preview(uri: Uri): Bitmap? = withContext(Dispatchers.IO) { decodeScaled(uri) }

    suspend fun load(productId: String): Bitmap? = withContext(Dispatchers.IO) {
        val file = fileFor(productId)?.takeIf { it.isFile } ?: return@withContext null
        BitmapFactory.decodeFile(file.path)
    }

    suspend fun delete(productId: String) = withContext(Dispatchers.IO) {
        fileFor(productId)?.delete()
        products.setPhoto(productId, null, time.nowMillis())
    }

    /** Copies [from]'s photo file to [to] when [to] has none. True when [to] ends up with the photo from [from]. */
    suspend fun copyIfAbsent(from: String, to: String): Boolean = withContext(Dispatchers.IO) {
        val src = fileFor(from)?.takeIf { it.isFile } ?: return@withContext false
        val dst = fileFor(to) ?: return@withContext false
        if (dst.exists()) return@withContext false
        dst.parentFile?.mkdirs()
        src.copyTo(dst)
        true
    }

    fun exists(productId: String): Boolean = fileFor(productId)?.isFile == true

    /** Removes every photo file (used before a full restore). */
    suspend fun clearAll() = withContext(Dispatchers.IO) { dir.listFiles()?.forEach { it.delete() }; Unit }

    /**
     * Deletes photo files whose product is gone, deleted, or no longer claims a photo (a remote delete, a merged-away
     * duplicate). Files younger than [ImageFiles.GRACE_MILLIS] stay: a photo is written before its row is updated.
     */
    suspend fun sweepOrphans() = withContext(Dispatchers.IO) {
        val keep = products.idsWithPhoto().toSet()
        ImageFiles.sweep(dir, keep)
    }

    /** The stored JPEG, or null when the product has none. */
    suspend fun readBytes(productId: String): ByteArray? = withContext(Dispatchers.IO) {
        fileFor(productId)?.takeIf { it.isFile }?.readBytes()
    }

    /** The stored photo as Base64, or null when the product has none. */
    suspend fun readBase64(productId: String): String? = readBytes(productId)?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    /**
     * Restores a photo from a backup or a sync download. The data is untrusted (see [ImageFiles.writeUntrusted]).
     * Returns false (and writes nothing) when it is not an acceptable image.
     */
    suspend fun writeBytes(productId: String, bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val target = fileFor(productId) ?: return@withContext false
        ImageFiles.writeUntrusted(bytes, target, MAX_SIDE, QUALITY, MAX_BYTES)
    }

    /** [writeBytes] for Base64 text; an oversized string is refused before it is decoded. */
    suspend fun writeBase64(productId: String, base64: String): Boolean {
        if (base64.length > MAX_BYTES * 4 / 3 + 8) return false
        val bytes = runCatching { Base64.decode(base64, Base64.DEFAULT) }.getOrNull() ?: return false
        return writeBytes(productId, bytes)
    }

    private fun decodeScaled(uri: Uri): Bitmap? = ImageFiles.decodeScaled(context, uri, MAX_SIDE)

    private fun writeJpeg(bitmap: Bitmap, target: File) = ImageFiles.writeJpeg(bitmap, target, QUALITY)

    companion object {
        const val MAX_SIDE = 480
        const val QUALITY = 70
        /** Upper bound for one photo coming from a backup file. */
        const val MAX_BYTES = Protocol.MAX_PHOTO_BYTES
        private val SAFE_ID = ImageFiles.SAFE_ID
    }
}
