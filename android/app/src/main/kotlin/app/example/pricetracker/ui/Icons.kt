package app.example.pricetracker.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

private fun strokeIcon(name: String, path: String, width: Float = 2f): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(path).toNodes(),
        stroke = SolidColor(Color.Black),
        strokeLineWidth = width,
        strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round,
    ).build()

// The core Material icon set has none of these, so they are drawn here (24 x 24, stroked, tinted by the caller).

/** A barcode inside four corner brackets. */
val ScanIcon: ImageVector by lazy { strokeIcon("Scan", "M4 8V5h3M17 5h3v3M20 16v3h-3M7 19H4v-3M8 9v6M11 9v6M14 9v6M17 9v6") }

/** A paper receipt with a zig-zag edge and two text lines. */
val ReceiptIcon: ImageVector by lazy { strokeIcon("Receipt", "M6 3h12v18l-3-2-3 2-3-2-3 2zM9 8h6M9 12h6") }

val CameraIcon: ImageVector by lazy { strokeIcon("Camera", "M4 8h3l2-3h6l2 3h3v11H4zM8.5 13a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0 -7 0", 1.8f) }

val ImageIcon: ImageVector by lazy { strokeIcon("Image", "M4 4h16v16H4zM4 17l5-5 4 4 3-3 4 4M8 8.5a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0 -3 0", 1.8f) }

val PdfIcon: ImageVector by lazy { strokeIcon("Pdf", "M6 3h8l4 4v14H6zM14 3v4h4M9 14h6M9 17h4", 1.8f) }

/** A cloud crossed out: the sync server cannot be reached (calmer than a warning sign). */
val CloudOffIcon: ImageVector by lazy { strokeIcon("CloudOff", "M7 18h10a4 4 0 0 0 .6-7.95A5.5 5.5 0 0 0 7.2 9.6A4.2 4.2 0 0 0 7 18zM4 4l16 16", 1.8f) }

/** A cloud with a tick: the sync server is reachable and everything is synced. */
val CloudDoneIcon: ImageVector by lazy { strokeIcon("CloudDone", "M7 18h10a4 4 0 0 0 .6-7.95A5.5 5.5 0 0 0 7.2 9.6A4.2 4.2 0 0 0 7 18zM9.5 13.5l2 2 3.5-3.5", 1.8f) }

/** A broadcast mark (a dot with two waves): the product is shared in one of the user's price feeds. */
val FeedIcon: ImageVector by lazy { strokeIcon("Feed", "M5 19a1 1 0 1 0 2 0a1 1 0 1 0 -2 0M5 12a7 7 0 0 1 7 7M5 5a14 14 0 0 1 14 14", 2f) }
