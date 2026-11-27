package app.example.pricetracker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.ui.ScanIcon
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.Executors
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Scan modes: "find" looks the code up (open, create or attach); "attach" just returns the code to the caller. */
const val SCAN_MODE_FIND = "find"
const val SCAN_MODE_ATTACH = "attach"

@HiltViewModel
class ScannerViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val catalog: CatalogRepository,
    book: PriceBook,
) : ViewModel() {
    val mode: String = handle["mode"] ?: SCAN_MODE_FIND
    val snapshot = book.snapshot.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Set when the scanned code belongs to no product. */
    val notFound = MutableStateFlow<String?>(null)
    private var handling = false

    /** The camera reports the same code on many frames; only the first one is handled until "scan again". */
    fun onCode(code: String, onOpen: (String) -> Unit, onAttach: (String) -> Unit) {
        if (handling) return
        handling = true
        viewModelScope.launch {
            if (mode == SCAN_MODE_ATTACH) { onAttach(code); return@launch }
            val product = catalog.productForBarcode(code)
            if (product != null) onOpen(product.id) else notFound.value = code
        }
    }

    fun scanAgain() { notFound.value = null; handling = false }

    fun addToExisting(productId: String, code: String, onDone: (String) -> Unit) {
        viewModelScope.launch { catalog.addBarcode(productId, code); onDone(productId) }
    }

    fun createWithCode(name: String, code: String, onDone: (String) -> Unit) {
        viewModelScope.launch { onDone(catalog.saveProduct(Product("", name, barcodes = listOf(code)))) }
    }
}

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScannerScreen(
    onClose: () -> Unit,
    onOpenProduct: (String) -> Unit,
    onCreateProduct: (code: String) -> Unit,
    onAttached: (code: String) -> Unit,
    vm: ScannerViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val notFound by vm.notFound.collectAsStateWithLifecycle()
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var asked by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var attaching by remember { mutableStateOf(false) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> granted = ok; asked = true }
    LaunchedEffect(Unit) { if (!granted) askCamera.launch(Manifest.permission.CAMERA) }
    // The permission can be granted in system settings (the "Open app settings" button): check again on coming back.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    fun handle(code: String) = vm.onCode(code, onOpenProduct, onAttached)

    Box(Modifier.fillMaxSize().background(Color(0xFF0B100E))) {
        if (granted) {
            CameraPreview(torch = torch, onTorchAvailable = { hasTorch = it }, onCode = ::handle)
            // Viewfinder frame and a hint; the camera image shows through.
            Box(Modifier.align(Alignment.Center).size(width = 300.dp, height = 190.dp).border(BorderStroke(3.dp, Color(0xFF5FD4C7)), RoundedCornerShape(20.dp)))
            Text(
                stringResource(R.string.scan_hint), color = Color.White, textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.Center).padding(top = 260.dp).padding(horizontal = 32.dp),
            )
        } else if (asked) {
            Column(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Icon(ScanIcon, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.camera_needed), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
                Text(stringResource(R.string.camera_explain), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 12.dp))
                Button(onClick = { askCamera.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.allow_camera)) }
                TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text(stringResource(R.string.open_app_settings)) }
                TextButton(onClick = { typing = true }) { Text(stringResource(R.string.type_code_instead)) }
            }
        }

        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close_scanner), tint = if (granted) Color.White else MaterialTheme.colorScheme.onBackground)
            }
            Text(stringResource(R.string.scan_barcode), style = MaterialTheme.typography.titleLarge, color = if (granted) Color.White else MaterialTheme.colorScheme.onBackground, modifier = Modifier.weight(1f))
            if (granted && hasTorch) TextButton(onClick = { torch = !torch }) {
                Text(stringResource(if (torch) R.string.torch_off else R.string.torch_on), color = Color.White)
            }
        }
        if (granted) {
            OutlinedButton(
                onClick = { typing = true }, border = BorderStroke(1.dp, Color(0xFF5FD4C7)),
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(24.dp),
            ) { Text(stringResource(R.string.type_code_instead), color = Color(0xFF5FD4C7)) }
        }
    }

    if (typing) CodeDialog(onDismiss = { typing = false }) { code -> typing = false; handle(code) }

    notFound?.let { code ->
        ModalBottomSheet(onDismissRequest = vm::scanAgain) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.scanned_label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(code, style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.code_not_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { onCreateProduct(code) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.create_with_code)) }
                OutlinedButton(onClick = { attaching = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.add_to_existing)) }
                TextButton(onClick = vm::scanAgain, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.scan_again)) }
            }
        }
        if (attaching) ProductPickerDialog(
            products = snap?.products.orEmpty(), onDismiss = { attaching = false },
            onPick = { id -> attaching = false; vm.addToExisting(id, code, onOpenProduct) },
            onCreate = { name -> attaching = false; vm.createWithCode(name, code, onOpenProduct) },
        )
    }
}

@Composable
private fun CodeDialog(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(stringResource(R.string.type_code)) },
        text = {
            OutlinedTextField(text, { text = it }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), label = { Text(stringResource(R.string.barcode)) })
        },
        confirmButton = { TextButton(onClick = { if (text.isNotBlank()) onDone(text.trim()) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * A CameraX preview with an ML Kit barcode analyser. The bundled model runs on the device, so scanning needs no
 * network. Frames are analysed on a single background thread, newest frame only.
 */
@OptIn(ExperimentalGetImage::class)
@Composable
private fun CameraPreview(torch: Boolean, onTorchAvailable: (Boolean) -> Unit, onCode: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val currentOnCode by rememberUpdatedState(onCode)
    val currentOnTorch by rememberUpdatedState(onTorchAvailable)
    var camera by remember { mutableStateOf<Camera?>(null) }

    DisposableEffect(lifecycleOwner) {
        val executor = Executors.newSingleThreadExecutor()
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E, Barcode.FORMAT_CODE_128, Barcode.FORMAT_QR_CODE)
                .build(),
        )
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also { it.surfaceProvider = previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                if (media == null) { proxy.close(); return@setAnalyzer }
                scanner.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                    .addOnSuccessListener { codes -> codes.firstNotNullOfOrNull { it.rawValue?.takeIf(String::isNotBlank) }?.let { currentOnCode(it) } }
                    .addOnCompleteListener { proxy.close() }
            }
            provider.unbindAll()
            camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            currentOnTorch(camera?.cameraInfo?.hasFlashUnit() == true)
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            runCatching { providerFuture.get().unbindAll() }
            scanner.close()
            executor.shutdown()
        }
    }
    LaunchedEffect(torch, camera) { camera?.cameraControl?.enableTorch(torch) }
    AndroidView({ previewView }, Modifier.fillMaxSize())
}
