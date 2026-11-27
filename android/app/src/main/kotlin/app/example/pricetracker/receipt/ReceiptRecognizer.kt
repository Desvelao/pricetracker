package app.example.pricetracker.receipt

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.domain.receipt.LineRebuilder
import app.example.pricetracker.domain.receipt.OcrWord
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Reads the text lines of a receipt image or PDF with ML Kit's bundled (on-device, offline) text recognition. A PDF is
 * rendered page by page and read the same way, so e-receipts and photos share one path. Words come back with their
 * bounding boxes and [LineRebuilder] puts the lines together (names left, prices right).
 */
@Singleton
class ReceiptRecognizer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val images: ReceiptImageStore,
) {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    /** What was read: the lines, and how many PDF pages after the limit were not read (0 for an image). */
    class Reading(val lines: List<String>, val skippedPages: Int = 0)

    /** The recognised lines, empty when nothing readable was found. Throws on a file that cannot be opened. */
    suspend fun read(source: ReceiptSession.Source): List<String> = readWithInfo(source).lines

    suspend fun readWithInfo(source: ReceiptSession.Source): Reading =
        if (source.isPdf) readPdf(source.uri) else Reading(readImage(source.uri))

    private suspend fun readImage(uri: Uri): List<String> {
        val bitmap = images.decodeForRecognition(uri) ?: return emptyList()
        return try { recognise(bitmap) } finally { bitmap.recycle() }
    }

    private suspend fun readPdf(uri: Uri): Reading = withContext(Dispatchers.IO) {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return@withContext Reading(emptyList())
        descriptor.use {
            PdfRenderer(it).use { renderer ->
                val lines = mutableListOf<String>()
                for (index in 0 until minOf(renderer.pageCount, MAX_PDF_PAGES)) {
                    ensureActive() // a cancelled scan stops between pages (a page already sent to ML Kit finishes)
                    renderer.openPage(index).use { page ->
                        // Wide enough to read small print, capped so a very tall receipt stays within memory.
                        val scale = minOf(PDF_WIDTH.toFloat() / page.width, PDF_MAX_HEIGHT.toFloat() / page.height)
                        val bitmap = Bitmap.createBitmap(
                            (page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888,
                        )
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        try { lines += recognise(bitmap) } finally { bitmap.recycle() }
                    }
                }
                Reading(lines, skippedPages = (renderer.pageCount - MAX_PDF_PAGES).coerceAtLeast(0))
            }
        }
    }

    private suspend fun recognise(bitmap: Bitmap): List<String> {
        val text = recognizer.process(InputImage.fromBitmap(bitmap, 0)).await()
        val words = text.textBlocks.flatMap { it.lines }.flatMap { it.elements }.mapNotNull { element ->
            element.boundingBox?.let { OcrWord(element.text, it.left, it.top, it.right, it.bottom) }
        }
        // Without boxes there is nothing to rebuild from: fall back to the engine's own lines.
        return if (words.isNotEmpty()) LineRebuilder.rebuild(words) else text.textBlocks.flatMap { it.lines }.map { it.text }
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { continuation.resume(it) }
        addOnFailureListener { continuation.resumeWithException(it) }
    }

    private companion object {
        const val MAX_PDF_PAGES = 6
        const val PDF_WIDTH = 1600
        const val PDF_MAX_HEIGHT = 6000
    }
}
