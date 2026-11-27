package app.example.pricetracker

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.toMutableStateList
import app.example.pricetracker.data.repo.ParserRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import app.example.pricetracker.ui.BackTopBar
import app.example.pricetracker.ui.ProductPhoto
import app.example.pricetracker.ui.ScanIcon
import app.example.pricetracker.ui.TagEditor
import android.content.Context
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@HiltViewModel
class ProductFormViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val catalog: CatalogRepository,
    private val photos: PhotoStore,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val id: String? = handle["id"]
    /** A code coming from the scanner's "create a product with this code". */
    val prefillBarcode: String? = handle["barcode"]
    val allTags = catalog.observeAllTags()
    /** Units already used by other products, offered next to the common ones when a product is priced per unit. */
    val knownUnits = catalog.observeProducts().map { ps -> ps.mapNotNull { it.packUnit?.trim()?.takeIf { u -> u.isNotEmpty() } } }

    suspend fun load(): Product? = id?.let { id -> catalog.observeProducts().first().firstOrNull { it.id == id } }

    /** The product that already owns [code], if it is a different one. */
    suspend fun otherOwner(code: String): Product? = catalog.productForBarcode(code)?.takeIf { it.id != id }

    suspend fun currentPhoto(): Bitmap? = id?.let { photos.load(it) }
    suspend fun preview(uri: Uri): Bitmap? = photos.preview(uri)

    /** Saves the product, then applies the photo choice: a new image replaces it, "remove" deletes it. */
    fun save(p: Product, newPhoto: Uri?, removePhoto: Boolean, onDone: () -> Unit) {
        viewModelScope.launch {
            val savedId = catalog.saveProduct(p.copy(id = id ?: ""))
            when {
                newPhoto != null -> photos.save(savedId, newPhoto)
                removePhoto -> photos.delete(savedId)
            }
            CaptureFiles.clear(context) // the scaled copy is stored; the full-size camera picture is not needed
            onDone()
        }
    }
}

private val StringListSaver = listSaver<SnapshotStateList<String>, String>(save = { it.toList() }, restore = { it.toMutableStateList() })

/** Saves a string map as a flat key, value, key, value list. */
private val StringMapSaver = listSaver<SnapshotStateMap<String, String>, String>(
    save = { m -> m.flatMap { (k, v) -> listOf(k, v) } },
    restore = { l -> mutableStateMapOf<String, String>().also { m -> l.chunked(2).forEach { m[it[0]] = it[1] } } },
)

/** Name plus optional fields: favourite, tags, barcodes, photo, brand, size, unit, category, notes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProductFormScreen(
    onClose: () -> Unit,
    onScan: () -> Unit,
    scannedBarcode: String?,
    onScannedConsumed: () -> Unit,
    vm: ProductFormViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(vm.id == null) }
    // Everything typed survives rotation, a language change, process death and a trip to the scanner or camera.
    var initialised by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var brand by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableStateOf("") }
    var unit by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var favourite by rememberSaveable { mutableStateOf(false) }
    var pricedPerUnit by rememberSaveable { mutableStateOf(false) }
    var nameError by rememberSaveable { mutableStateOf(false) }
    val tags = rememberSaveable(saver = StringListSaver) { mutableStateListOf<String>() }
    val barcodes = rememberSaveable(saver = StringListSaver) { mutableStateListOf<String>() }
    var codeInput by rememberSaveable { mutableStateOf("") }
    /** code -> name of the product that currently owns it. */
    val conflicts = rememberSaveable(saver = StringMapSaver) { mutableStateMapOf<String, String>() }
    var shownPhoto by remember { mutableStateOf<Bitmap?>(null) }
    var newPhoto by rememberSaveable { mutableStateOf<Uri?>(null) }
    var removePhoto by rememberSaveable { mutableStateOf(false) }
    var product by remember { mutableStateOf<Product?>(null) }
    val knownTags by vm.allTags.collectAsStateWithLifecycle(emptyList())
    val usedUnits by vm.knownUnits.collectAsStateWithLifecycle(emptyList())
    var unitError by rememberSaveable { mutableStateOf(false) }

    fun addCode(raw: String) {
        val code = raw.trim()
        if (code.isEmpty() || code in barcodes) return
        barcodes.add(code)
        scope.launch { vm.otherOwner(code)?.let { conflicts[code] = it.name } }
    }

    LaunchedEffect(Unit) {
        val p = vm.load()
        product = p
        // Fill from the database only the first time: after a recreation the saved edits win.
        if (!initialised) {
            p?.let {
                name = it.name; brand = it.brand ?: ""; size = it.packSize?.let { s -> if (s % 1.0 == 0.0) s.toLong().toString() else s.toString() } ?: ""
                unit = it.packUnit ?: ""; category = it.category ?: ""; notes = it.notes ?: ""
                favourite = it.favourite; pricedPerUnit = it.pricedPerUnit; tags.addAll(it.tags); barcodes.addAll(it.barcodes)
            }
            vm.prefillBarcode?.let(::addCode)
            initialised = true
        }
        shownPhoto = newPhoto?.let { vm.preview(it) } ?: p?.let { vm.currentPhoto() }
        loaded = true
    }
    LaunchedEffect(scannedBarcode) {
        if (scannedBarcode != null) { addCode(scannedBarcode); onScannedConsumed() }
    }

    // The photo: take one with the camera (needs the CAMERA permission, asked on first use) or pick from the gallery.
    fun setPhoto(uri: Uri?) {
        if (uri == null) return
        scope.launch { vm.preview(uri)?.let { shownPhoto = it; newPhoto = uri; removePhoto = false } }
    }
    val captureFile = remember { File(File(context.cacheDir, "captures").apply { mkdirs() }, "capture.jpg") }
    val captureUri = remember { FileProvider.getUriForFile(context, "${context.packageName}.files", captureFile) }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) setPhoto(captureUri) }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) takePicture.launch(captureUri) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> setPhoto(uri) }

    Scaffold(topBar = { BackTopBar(stringResource(if (vm.id == null) R.string.new_product else R.string.edit_product), onClose) },
    bottomBar = {
        // Save stays on screen however long the form is.
        androidx.compose.material3.Surface(tonalElevation = 3.dp) {
            Button(modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), onClick = {
              if (name.isBlank()) { nameError = true; return@Button }
              if (pricedPerUnit && unit.isBlank()) { unitError = true; return@Button }
              val p = Product(
                  "", name, brand,
                  if (pricedPerUnit) 1.0 else size.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 },
                  if (pricedPerUnit) unit.trim() else unit,
                  pricedPerUnit = pricedPerUnit, category = category, notes = notes,
                  favourite = favourite, tags = tags.toList(), barcodes = barcodes.toList(),
              )
              vm.save(p, newPhoto, removePhoto) { onClose() }
          }) { Text(stringResource(R.string.save)) }
        }
    }, ) { pad ->
        if (!loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Photo
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val bmp = shownPhoto
                if (bmp != null && !removePhoto) {
                    Image(bmp.asImageBitmap(), contentDescription = stringResource(R.string.photo_of, name), contentScale = ContentScale.Crop,
                        modifier = Modifier.size(96.dp).clip(RoundedCornerShape(16.dp)))
                } else {
                    ProductPhoto(Product("", name.ifBlank { "?" }), Modifier.size(96.dp), corner = 16.dp, initialSize = 32.sp)
                }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = {
                            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) takePicture.launch(captureUri)
                            else askCamera.launch(Manifest.permission.CAMERA)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.take_photo)) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.choose_photo)) }
                        OutlinedButton(
                            onClick = { removePhoto = true; newPhoto = null }, enabled = (bmp != null || product?.hasPhoto == true) && !removePhoto,
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.remove_photo)) }
                    }
                }
            }

            OutlinedTextField(name, { name = it; nameError = false }, label = { Text(stringResource(R.string.name_required)) }, isError = nameError,
                supportingText = { if (nameError) Text(stringResource(R.string.error_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(brand, { brand = it }, label = { Text(stringResource(R.string.brand)) }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(category, { category = it }, label = { Text(stringResource(R.string.category)) }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.sold_by_weight), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.sold_by_weight_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = pricedPerUnit, onCheckedChange = { on -> pricedPerUnit = on; if (on) { size = "1"; if (unit.isBlank()) unit = "kg" } })
            }
            if (pricedPerUnit) {
                // Any unit of measure: type your own, or pick a common one or one already used by another product.
                OutlinedTextField(
                    unit, { unit = it; unitError = false }, singleLine = true, isError = unitError, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.priced_per_unit_label)) },
                    supportingText = { Text(stringResource(if (unitError) R.string.error_unit else R.string.priced_per_unit_hint)) },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val suggestions = (listOf("kg", "L", "m", "dozen", "lb") + usedUnits).distinctBy { it.lowercase() }
                    suggestions.forEach { u ->
                        androidx.compose.material3.FilterChip(
                            selected = unit.trim().equals(u, ignoreCase = true), onClick = { unit = u; unitError = false }, label = { Text(u) },
                        )
                    }
                }
            } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(size, { size = it }, label = { Text(stringResource(R.string.pack_size)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                OutlinedTextField(unit, { unit = it }, label = { Text(stringResource(R.string.pack_unit)) }, singleLine = true,
                    supportingText = { Text(stringResource(R.string.pack_unit_hint)) }, modifier = Modifier.weight(1f))
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.favourite), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.favourite_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = favourite, onCheckedChange = { favourite = it })
            }

            // Tags
            Text(stringResource(R.string.tags), style = MaterialTheme.typography.titleSmall)
            TagEditor(tags, knownTags)

            // Barcodes
            Text(stringResource(R.string.barcodes), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                barcodes.toList().forEach { code ->
                    InputChip(
                        selected = false, onClick = { barcodes.remove(code); conflicts.remove(code) }, label = { Text(code) },
                        trailingIcon = { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.remove_barcode, code), modifier = Modifier.size(18.dp)) },
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(codeInput, { codeInput = it }, label = { Text(stringResource(R.string.type_code)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                TextButton(onClick = { addCode(codeInput); codeInput = "" }, enabled = codeInput.isNotBlank()) { Text(stringResource(R.string.add)) }
                AssistChip(onClick = onScan, label = { Text(stringResource(R.string.scan)) }, leadingIcon = { Icon(ScanIcon, contentDescription = null, modifier = Modifier.size(18.dp)) })
            }
            conflicts.forEach { (code, owner) ->
                if (code in barcodes) {
                    Card(colors = CardDefaults.cardColors(containerColor = app.example.pricetracker.ui.LocalPriceColors.current.warningContainer, contentColor = app.example.pricetracker.ui.LocalPriceColors.current.onWarningContainer), modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.barcode_conflict, code, owner), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.notes)) }, modifier = Modifier.fillMaxWidth())

        }
    }
}

@HiltViewModel
class StoreFormViewModel @Inject constructor(
    handle: SavedStateHandle,
    private val catalog: CatalogRepository,
    private val parsers: ParserRepository,
) : ViewModel() {
    val id: String? = handle["id"]
    val parserList = parsers.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    suspend fun load(): Store? = id?.let { id -> catalog.observeStores().first().firstOrNull { it.id == id } }
    fun save(s: Store, parserId: String?, onDone: () -> Unit) {
        viewModelScope.launch {
            val saved = catalog.saveStore(s.copy(id = id ?: ""))
            parsers.assign(saved, parserId) // saveStore keeps the stored parser; this sets what the form chose
            onDone()
        }
    }
}

@Composable
fun StoreFormScreen(onClose: () -> Unit, vm: StoreFormViewModel = hiltViewModel()) {
    var loaded by remember { mutableStateOf(vm.id == null) }
    var initialised by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var notes by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var parserId by rememberSaveable { mutableStateOf<String?>(null) }
    var pickParser by rememberSaveable { mutableStateOf(false) }
    val parserList by vm.parserList.collectAsStateWithLifecycle()
    var nameError by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!initialised) {
            vm.load()?.let { name = it.name; notes = it.notes ?: ""; category = it.category ?: ""; parserId = it.parserId }
            initialised = true
        }
        loaded = true
    }
    Scaffold(topBar = { BackTopBar(stringResource(if (vm.id == null) R.string.new_store else R.string.edit_store), onClose) }) { pad ->
        if (!loaded) return@Scaffold
        Column(Modifier.fillMaxSize().padding(pad).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it; nameError = false }, label = { Text(stringResource(R.string.name)) }, isError = nameError,
                supportingText = { if (nameError) Text(stringResource(R.string.error_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(category, { category = it }, label = { Text(stringResource(R.string.store_category)) },
                supportingText = { Text(stringResource(R.string.store_category_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.notes)) }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { pickParser = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.store_parser), style = MaterialTheme.typography.bodySmall)
                    Text(parserList.firstOrNull { it.id == parserId }?.name ?: stringResource(R.string.store_parser_none), style = MaterialTheme.typography.bodyLarge)
                }
            }
            Text(stringResource(R.string.store_parser_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(modifier = Modifier.fillMaxWidth(), onClick = {
                if (name.isBlank()) { nameError = true; return@Button }
                vm.save(Store("", name, notes, category), parserId, onClose)
            }) { Text(stringResource(R.string.save)) }
        }
        if (pickParser) AlertDialog(
            onDismissRequest = { pickParser = false },
            title = { Text(stringResource(R.string.store_parser)) },
            text = {
                Column {
                    val options = listOf<Pair<String?, String>>(null to stringResource(R.string.store_parser_none)) + parserList.map { it.id to it.name }
                    for ((value, label) in options) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { parserId = value; pickParser = false },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == parserId, onClick = { parserId = value; pickParser = false })
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickParser = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
