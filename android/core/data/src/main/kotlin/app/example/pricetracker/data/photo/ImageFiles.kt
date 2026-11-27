package app.example.pricetracker.data.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/** Decoding and writing helpers shared by the product photo store and the receipt image store. */
internal object ImageFiles {
    /** Ids from backup files (untrusted) become file names, so only plain ids are allowed. */
    val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** A file is written before its row is updated, so a very recent file is never swept. */
    const val GRACE_MILLIS = 60_000L

    /** Deletes the `<id>.jpg` files in [dir] whose id is not in [keep] (and that are older than [GRACE_MILLIS]). */
    fun sweep(dir: File, keep: Set<String>, now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.extension == "jpg" && f.nameWithoutExtension !in keep && now - f.lastModified() > GRACE_MILLIS) f.delete()
        }
    }

    /**
     * Decodes [uri] with a sample size (so a huge photo never sits in memory at full size), applies its EXIF
     * rotation and scales the longest side down to [maxSide]. Null when the bytes are not a readable image.
     */
    fun decodeScaled(context: Context, uri: Uri, maxSide: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        val rotation = resolver.openInputStream(uri)?.use { stream ->
            when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } ?: 0f
        val scale = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (rotation != 0f) postRotate(rotation)
        }
        if (matrix.isIdentity) return decoded
        val out = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (out !== decoded) decoded.recycle()
        return out
    }

    /**
     * Stores image bytes from outside (a backup or a sync download) as [target]. The data is untrusted: it must be
     * within [maxBytes] and decode as an image. A JPEG no larger than [maxSide] is stored as it is; anything else is
     * re-encoded. Returns false (and writes nothing) otherwise.
     */
    fun writeUntrusted(bytes: ByteArray, target: File, maxSide: Int, quality: Int, maxBytes: Int): Boolean {
        if (bytes.isEmpty() || bytes.size > maxBytes) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || maxOf(bounds.outWidth, bounds.outHeight) > maxSide * 4) return false
        if (bounds.outMimeType == "image/jpeg" && maxOf(bounds.outWidth, bounds.outHeight) <= maxSide) {
            // Already what saving a photo produces: keep the bytes (no second lossy pass).
            writeAtomically(bytes, target)
        } else {
            // A PNG/WebP/GIF or a larger picture: decode at a reduced size and store it as a normal photo.
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return false
            val scale = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
            val bitmap = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1), (decoded.height * scale).toInt().coerceAtLeast(1), true) else decoded
            try { writeJpeg(bitmap, target, quality) } finally { if (bitmap !== decoded) bitmap.recycle(); decoded.recycle() }
        }
        return true
    }

    /** Writes through a temp file so a crash never leaves half a JPEG behind. */
    fun writeJpeg(bitmap: Bitmap, target: File, quality: Int) {
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
        writeAtomically(bytes, target)
    }

    private fun writeAtomically(bytes: ByteArray, target: File) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
    }
}
