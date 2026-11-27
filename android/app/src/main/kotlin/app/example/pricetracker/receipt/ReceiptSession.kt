package app.example.pricetracker.receipt

import android.content.Context
import android.net.Uri
import app.example.pricetracker.CaptureFiles
import app.example.pricetracker.domain.receipt.ParserEvaluation
import app.example.pricetracker.domain.receipt.ReceiptDraft
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Holds a receipt between the scan screen and the review screen. It lives in memory only: a draft that was never
 * saved is lost if the app is killed, which is why leaving the review asks to confirm.
 */
@Singleton
class ReceiptSession @Inject constructor(@ApplicationContext private val context: Context) {
    data class Source(val uri: Uri, val isPdf: Boolean)

    /** What to read next. */
    var source: Source? = null
        private set

    /** The reviewed-in-progress receipt. */
    val draft = MutableStateFlow<ReceiptDraft?>(null)

    /** Every parser's reading of the receipt, best first, while the user picks one (no store was recognised). */
    val evaluations = MutableStateFlow<List<ParserEvaluation>>(emptyList())

    /** A parser the user asked to assign to the store they save this receipt for; applied when the receipt is saved. */
    var assignParserId: String? = null

    /** The text recognised from this receipt, so the scan screens can show it. */
    var lines: List<String> = emptyList()

    /** PDF pages that were not read because the receipt is longer than the limit; the review screen says so. */
    var skippedPages: Int = 0

    /** The photo to keep when "Keep receipt photos" is on (never a PDF). */
    var imageUri: Uri? = null
        private set

    fun begin(uri: Uri, isPdf: Boolean) {
        source = Source(uri, isPdf)
        imageUri = if (isPdf) null else uri
        draft.value = null
        evaluations.value = emptyList()
        assignParserId = null
        skippedPages = 0
        lines = emptyList()
    }

    fun clear() {
        CaptureFiles.clear(context) // the camera picture of this receipt is no longer needed (a kept photo was copied already)
        source = null
        imageUri = null
        draft.value = null
        evaluations.value = emptyList()
        assignParserId = null
        skippedPages = 0
        lines = emptyList()
    }
}
