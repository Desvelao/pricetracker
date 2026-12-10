package app.example.pricetracker

import app.example.pricetracker.ui.FinishTripDialog
import app.example.pricetracker.ui.FinishMenu
import app.example.pricetracker.data.repo.AfterTrip
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.data.repo.ThemeMode
import app.example.pricetracker.ui.LocalPhotoStore
import app.example.pricetracker.receipt.ParserEditScreen
import app.example.pricetracker.receipt.ParserListScreen
import app.example.pricetracker.receipt.ParserResultsScreen
import app.example.pricetracker.receipt.PurchaseDetailScreen
import app.example.pricetracker.receipt.PurchaseEditScreen
import app.example.pricetracker.receipt.ReceiptReviewScreen
import app.example.pricetracker.receipt.ReceiptSourceSheet
import app.example.pricetracker.receipt.ScanReceiptScreen
import app.example.pricetracker.receipt.SpendingScreen
import app.example.pricetracker.textimport.ImportReviewScreen
import app.example.pricetracker.textimport.ImportTextScreen
import app.example.pricetracker.textimport.TextImportSession
import app.example.pricetracker.ui.PriceTrackerTheme
import app.example.pricetracker.ui.ReceiptIcon
import app.example.pricetracker.ui.resolveDark
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.ListRepository
import app.example.pricetracker.data.repo.active

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settingsRepo: SettingsRepository, private val lists: ListRepository, catalog: CatalogRepository,
) : ViewModel() {
    val settings = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The paused shopping trip, or null when none is open or its list or store is gone. */
    val trip = settingsRepo.settings.flatMapLatest { st ->
        val l = st.activeShoppingListId
        val s = st.activeShoppingStoreId
        if (l == null || s == null) flowOf(null)
        else combine(lists.observeList(l), lists.observeEntries(l), catalog.observeStores()) { info, entries, stores ->
            val store = stores.firstOrNull { it.id == s }
            if (info == null || store == null) null else {
                val active = entries.active()
                ShoppingTrip(l, s, info.name, store.name, active.count { it.ticked }, active.size, info.afterTrip(st.defaultAfterTrip))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** Ends the trip on [listId]. [mode] says what happens to the bought items. */
    fun endTrip(listId: String, mode: AfterTrip) {
        viewModelScope.launch {
            lists.completeTrip(listId, mode)
            settingsRepo.clearActiveShopping()
        }
    }
}

data class ShoppingTrip(
    val listId: String, val storeId: String, val listName: String, val storeName: String, val ticked: Int, val total: Int, val afterTrip: AfterTrip,
)

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    private val main: MainViewModel by viewModels()
    @Inject lateinit var photoStore: PhotoStore
    @Inject lateinit var importSession: TextImportSession

    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("text/") != true) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val title = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: intent.getStringExtra(Intent.EXTRA_TITLE)
        importSession.receiveShare(text, title)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A rotation or process restart re-delivers the original intent: only a fresh launch may import it.
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            val settings by main.settings.collectAsStateWithLifecycle()
            val dark = resolveDark(settings?.themeMode ?: ThemeMode.SYSTEM)
            // Bars follow the app's own theme, not just the phone's, so the clock and icons stay readable.
            DisposableEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
                onDispose {}
            }
            PriceTrackerTheme(dark) {
                CompositionLocalProvider(LocalPhotoStore provides photoStore) {
                    Surface(Modifier.fillMaxSize()) { if (settings != null) AppNav(importSession, main) }
                }
            }
        }
    }
}

private data class Tab(val route: String, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab("products", R.string.tab_products, Icons.Filled.Home),
    Tab("lists", R.string.tab_lists, Icons.Filled.List),
    Tab("stores", R.string.tab_stores, Icons.Filled.Place),
    Tab("spending", R.string.tab_spending, ReceiptIcon),
    Tab("settings", R.string.tab_settings, Icons.Filled.Settings),
)

@Composable
private fun AppNav(importSession: TextImportSession, main: MainViewModel) {
    val trip by main.trip.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val showBar = tabs.any { it.route == route }
    var receiptSheet by remember { mutableStateOf(false) }
    var ending by remember { mutableStateOf<ShoppingTrip?>(null) }
    ending?.let { t ->
        FinishTripDialog(
            bought = t.ticked, listMode = t.afterTrip, onDismiss = { ending = null },
            onConfirm = { ending = null; main.endTrip(t.listId, it) },
        )
    }
    val shares by importSession.shares.collectAsStateWithLifecycle()
    LaunchedEffect(shares) {
        if (importSession.consumeShare()) nav.navigate("importText") { launchSingleTop = true }
    }
    if (receiptSheet) ReceiptSourceSheet(onDismiss = { receiptSheet = false }, onStarted = { receiptSheet = false; nav.navigate("receiptScan") })
    Scaffold(
        bottomBar = {
            Column {
            // A paused shopping trip: one tap returns to it.
            trip?.takeIf { showBar }?.let { t ->
                androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.clickable { nav.navigate("shopping/${t.listId}/${t.storeId}") { launchSingleTop = true } }.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.resume_shopping, t.storeName, t.listName, t.ticked, t.total),
                            Modifier.weight(1f).padding(vertical = 12.dp), color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium,
                        )
                        androidx.compose.material3.TextButton(onClick = { main.endTrip(t.listId, t.afterTrip) }) { Text(stringResource(R.string.resume_shopping_end)) }
                        if (t.ticked > 0) FinishMenu { ending = t }
                    }
                }
            }
            // Five labels share one row: cap their text growth (the icons carry the meaning) so large fonts do not collide them.
            if (showBar) CompositionLocalProvider(
                LocalDensity provides Density(LocalDensity.current.density, fontScale = minOf(LocalDensity.current.fontScale, 1.15f)),
            ) { NavigationBar {
                tabs.forEach { tab ->
                    NavigationBarItem(
                        selected = route == tab.route,
                        onClick = {
                            nav.navigate(tab.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true; restoreState = true
                            }
                        },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(stringResource(tab.label), maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                    )
                }
            } }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = "products", modifier = Modifier.padding(if (showBar) pad else androidx.compose.foundation.layout.PaddingValues())) {
            composable("products") {
                ProductsScreen(
                    onOpenProduct = { nav.navigate("product/$it") },
                    onAddProduct = { nav.navigate("productForm") },
                    onAddPrice = { nav.navigate("addPrice?productId=$it") },
                    onScan = { nav.navigate("scan?mode=$SCAN_MODE_FIND") },
                    onOpenStale = { nav.navigate("stale") },
                    onReceiptStarted = { nav.navigate("receiptScan") },
                    onImportText = { nav.navigate("importText") },
                    onOpenFeeds = { nav.navigate(FEEDS_ROUTE) },
                )
            }
            composable("lists") { ListsScreen(onOpenList = { nav.navigate("list/$it") }) }
            composable("stores") { StoresScreen(onOpenStore = { nav.navigate("store/$it") }, onAddStore = { nav.navigate("storeForm") }) }
            composable("spending") {
                SpendingScreen(onOpenPurchase = { nav.navigate("purchase/$it") }, onScanReceipt = { receiptSheet = true })
            }
            composable("settings") { SettingsScreen(onOpenParsers = { nav.navigate("parsers") }, onNavigate = { nav.navigate(it) }) }
            syncRoutes(nav) // the sync flavour's screens (spaces, feeds); none offline
            composable("parsers") {
                ParserListScreen(onBack = { nav.popBackStack() }, onOpen = { id -> nav.navigate("parserEdit?id=${id.orEmpty()}") })
            }
            composable(
                "parserEdit?id={id}",
                listOf(navArgument("id") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { ParserEditScreen(onClose = { nav.popBackStack() }) }

            composable("purchase/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                PurchaseDetailScreen(onBack = { nav.popBackStack() }, onEdit = { nav.navigate("purchaseEdit/$it") })
            }
            composable("purchaseEdit/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                PurchaseEditScreen(onClose = { nav.popBackStack() })
            }
            composable("receiptScan") {
                ScanReceiptScreen(
                    onClose = { nav.popBackStack() },
                    onReview = { nav.navigate("receiptReview") { popUpTo("receiptScan") { inclusive = true } } },
                    onChoose = { nav.navigate("receiptParsers") { popUpTo("receiptScan") { inclusive = true } } },
                )
            }
            composable("receiptParsers") {
                ParserResultsScreen(
                    onClose = { nav.popBackStack() },
                    onReview = { nav.navigate("receiptReview") { popUpTo("receiptParsers") { inclusive = true } } },
                )
            }
            composable("receiptReview") {
                ReceiptReviewScreen(
                    onClose = { nav.popBackStack() },
                    onSaved = { id -> nav.navigate("purchase/$id") { popUpTo("receiptReview") { inclusive = true } } },
                    onViewPurchase = { id -> nav.navigate("purchase/$id") },
                )
            }

            composable("importText") {
                ImportTextScreen(onClose = { nav.popBackStack() }, onReview = { nav.navigate("importReview") })
            }
            composable("importReview") {
                ImportReviewScreen(
                    onClose = { nav.popBackStack() },
                    onDone = { listId ->
                        if (listId != null) nav.navigate("list/$listId") { popUpTo("importText") { inclusive = true } }
                        else nav.popBackStack("products", inclusive = false)
                    },
                )
            }

            composable("product/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                ProductDetailScreen(
                    onBack = { nav.popBackStack() },
                    onAddPrice = { nav.navigate("addPrice?productId=$it") },
                    onEditRecord = { p, r -> nav.navigate("addPrice?productId=$p&recordId=$r") },
                    onEditProduct = { nav.navigate("productForm?id=$it") },
                    onOpenHistory = { nav.navigate("productHistory/$it") },
                )
            }
            composable("productHistory/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                ProductHistoryScreen(onBack = { nav.popBackStack() })
            }
            composable(
                "productForm?id={id}&barcode={barcode}",
                listOf(
                    navArgument("id") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("barcode") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                // The scanner (mode "attach") hands its code back through this entry's saved state.
                val scanned by entry.savedStateHandle.getStateFlow<String?>("scanned", null).collectAsStateWithLifecycle()
                ProductFormScreen(
                    onClose = { nav.popBackStack() },
                    onScan = { nav.navigate("scan?mode=$SCAN_MODE_ATTACH") },
                    scannedBarcode = scanned,
                    onScannedConsumed = { entry.savedStateHandle["scanned"] = null },
                )
            }
            composable("stale") {
                StaleReviewScreen(
                    onBack = { nav.popBackStack() },
                    onNewPrice = { product, store -> nav.navigate("addPrice?productId=$product&storeId=$store") },
                )
            }
            composable(
                "scan?mode={mode}",
                listOf(navArgument("mode") { type = NavType.StringType; defaultValue = SCAN_MODE_FIND }),
            ) {
                ScannerScreen(
                    onClose = { nav.popBackStack() },
                    onOpenProduct = { id -> nav.navigate("product/$id") { popUpTo("scan?mode={mode}") { inclusive = true } } },
                    onCreateProduct = { code -> nav.navigate(productFormRoute(code)) { popUpTo("scan?mode={mode}") { inclusive = true } } },
                    onAttached = { code ->
                        nav.previousBackStackEntry?.savedStateHandle?.set("scanned", code)
                        nav.popBackStack()
                    },
                )
            }
            composable(
                "addPrice?productId={productId}&storeId={storeId}&recordId={recordId}",
                listOf(
                    navArgument("productId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("storeId") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("recordId") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { AddPriceScreen(onClose = { nav.popBackStack() }) }

            composable("store/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                StoreDetailScreen(
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate("storeForm?id=$it") },
                    onOpenProduct = { nav.navigate("product/$it") },
                    onAddPrice = { nav.navigate("addPrice?storeId=$it") },
                    onOpenAliases = { nav.navigate("storeAliases/$it") },
                )
            }
            composable("storeAliases/{id}", listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                StoreAliasesScreen(storeId = checkNotNull(entry.arguments?.getString("id")), onBack = { nav.popBackStack() })
            }
            composable(
                "storeForm?id={id}",
                listOf(navArgument("id") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { StoreFormScreen(onClose = { nav.popBackStack() }) }

            composable("list/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                ListDetailScreen(onBack = { nav.popBackStack() }, onStartShopping = { l, s -> nav.navigate("shopping/$l/$s") })
            }
            composable(
                "shopping/{listId}/{storeId}",
                listOf(navArgument("listId") { type = NavType.StringType }, navArgument("storeId") { type = NavType.StringType }),
            ) { ShoppingScreen(onBack = { nav.popBackStack() }) }
        }
    }
}

/** Route to the product form with a barcode prefilled. A scanned or typed code can hold `&`, `?`, `/` or `%`, so it is encoded. */
internal fun productFormRoute(barcode: String): String = "productForm?barcode=${android.net.Uri.encode(barcode)}"
