package app.example.pricetracker

import android.content.Context
import java.io.File

/**
 * Camera captures (a receipt, a product photo) are written to `cacheDir/captures` so the camera app can fill them in.
 * They are full-resolution pictures, so they must not stay behind once the app has used them: with "Keep receipt
 * photos" off, nothing of a receipt should remain on the phone.
 */
object CaptureFiles {
    fun dir(context: Context) = File(context.cacheDir, "captures")

    /** Deletes the captures now. Call it when the picture has been read and, if wanted, stored elsewhere. */
    fun clear(context: Context) {
        dir(context).listFiles()?.forEach { it.delete() }
    }

    /** At app start: removes captures older than [olderThanMillis] (a recent one may be about to be handed back by the camera). */
    fun sweep(context: Context, olderThanMillis: Long = 10 * 60_000L, now: Long = System.currentTimeMillis()) {
        dir(context).listFiles()?.forEach { if (now - it.lastModified() > olderThanMillis) it.delete() }
    }
}
