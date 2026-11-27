package app.example.pricetracker.receipt

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import app.example.pricetracker.R
import app.example.pricetracker.ui.CameraIcon
import app.example.pricetracker.ui.ImageIcon
import app.example.pricetracker.ui.PdfIcon
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ReceiptEntryViewModel @Inject constructor(private val session: ReceiptSession) : ViewModel() {
    fun begin(uri: Uri, isPdf: Boolean) = session.begin(uri, isPdf)
}

class ReceiptSourceActions(val takePhoto: () -> Unit, val chooseImage: () -> Unit, val importPdf: () -> Unit)

/**
 * The three ways to hand over a receipt: the camera (asks for CAMERA on first use), the gallery picker (no permission)
 * and a PDF from the file picker. [onPicked] gets the chosen file and whether it is a PDF.
 */
@Composable
fun rememberReceiptSourceActions(onPicked: (Uri, Boolean) -> Unit): ReceiptSourceActions {
    val context = LocalContext.current
    val captureUri = remember {
        val file = File(File(context.cacheDir, "captures").apply { mkdirs() }, "receipt.jpg")
        FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) onPicked(captureUri, false) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) takePicture.launch(captureUri) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) onPicked(uri, false) }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onPicked(uri, true) }
    return remember(captureUri) {
        ReceiptSourceActions(
            takePhoto = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) takePicture.launch(captureUri)
                else askCamera.launch(Manifest.permission.CAMERA)
            },
            chooseImage = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            importPdf = { pickPdf.launch(arrayOf("application/pdf")) },
        )
    }
}

/** The "Scan a receipt" sheet. [onStarted] runs once a file was handed over (the caller opens the scan screen). */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiptSourceSheet(onDismiss: () -> Unit, onStarted: () -> Unit, entry: ReceiptEntryViewModel = hiltViewModel()) {
    val actions = rememberReceiptSourceActions { uri, isPdf -> entry.begin(uri, isPdf); onStarted() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.scan_receipt), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.receipt_on_device), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            SourceRow(CameraIcon, R.string.take_receipt_photo, R.string.take_receipt_photo_hint, actions.takePhoto)
            SourceRow(ImageIcon, R.string.choose_receipt_image, R.string.choose_receipt_image_hint, actions.chooseImage)
            SourceRow(PdfIcon, R.string.import_receipt_pdf, R.string.import_receipt_pdf_hint, actions.importPdf)
        }
    }
}

@Composable
internal fun SourceRow(icon: ImageVector, title: Int, hint: Int, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Column {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The same three ways to hand over a receipt, but the file goes to [onPicked] instead of starting a scan. */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiptSourcePicker(onDismiss: () -> Unit, onPicked: (Uri, Boolean) -> Unit) {
    val actions = rememberReceiptSourceActions { uri, isPdf -> onPicked(uri, isPdf) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.parser_load_receipt), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.parser_load_receipt_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            SourceRow(CameraIcon, R.string.take_receipt_photo, R.string.take_receipt_photo_hint, actions.takePhoto)
            SourceRow(ImageIcon, R.string.choose_receipt_image, R.string.choose_receipt_image_hint, actions.chooseImage)
            SourceRow(PdfIcon, R.string.import_receipt_pdf, R.string.import_receipt_pdf_hint, actions.importPdf)
        }
    }
}
