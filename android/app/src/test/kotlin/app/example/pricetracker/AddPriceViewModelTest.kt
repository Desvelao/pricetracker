package app.example.pricetracker

import android.content.Context
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.PriceRepository
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.Store
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class) // not PriceTrackerApp: the sync flavour would start WorkManager
class AddPriceViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val time = object : TimeSource {
        private var n = 0
        override fun nowMillis() = 1_000L
        override fun today(): LocalDate = LocalDate.of(2026, 11, 14)
        override fun newId() = "id-${n++}"
    }
    private lateinit var db: AppDatabase
    private lateinit var catalog: CatalogRepository
    private lateinit var prices: PriceRepository
    private lateinit var book: PriceBook

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        prices = PriceRepository(db.prices(), time)
        book = PriceBook(catalog, prices, SettingsRepository(context), app.example.pricetracker.data.repo.ProductLinkRepository(db.productLinks(), time),
            object : RemoteCatalog { override val state = kotlinx.coroutines.flow.flowOf(app.example.pricetracker.domain.RemoteState.EMPTY) }, time)
    }

    @After fun tearDown() = db.close()

    /** Runs the main looper until [done] holds: Room's suspend calls resume on the main thread. */
    private fun waitFor(done: () -> Boolean) {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(25)
        }
        throw AssertionError("timed out")
    }

    @Test fun tappingSaveTwiceStoresOnePriceRecord() {
        val (pid, sid) = runBlocking { catalog.saveProduct(Product("", "Milk")) to catalog.saveStore(Store("", "Shop")) }
        val vm = AddPriceViewModel(SavedStateHandle(mapOf("productId" to pid, "storeId" to sid)), book, catalog, prices)
        val collector = Thread { runBlocking { vm.snapshot.collect { } } }.also { it.isDaemon = true; it.start() }
        waitFor { vm.snapshot.value != null }
        vm.prefill(vm.snapshot.value!!)
        vm.update { it.copy(priceText = "1,99") }

        var closed = 0
        vm.save { closed++ }
        vm.save { closed++ } // the second tap, while the first save is still running
        waitFor { closed >= 1 }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, runBlocking { db.prices().all() }.size)
        assertEquals(199L, runBlocking { db.prices().all() }.single().cents)
        assertEquals(1, closed)
        collector.interrupt()
    }

    @Test fun anInvalidPriceIsNotSavedAndFlagsTheField() {
        val pid = runBlocking { catalog.saveProduct(Product("", "Milk")) }
        val sid = runBlocking { catalog.saveStore(Store("", "Shop")) }
        val vm = AddPriceViewModel(SavedStateHandle(mapOf("productId" to pid, "storeId" to sid)), book, catalog, prices)
        val collector = Thread { runBlocking { vm.snapshot.collect { } } }.also { it.isDaemon = true; it.start() }
        waitFor { vm.snapshot.value != null }
        vm.update { it.copy(priceText = "abc") }
        vm.save { }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(vm.form.value.priceError)
        assertEquals(0, runBlocking { db.prices().all() }.size)
        collector.interrupt()
    }

    @Test fun prefillPicksTheOnlyStoreOrTheLastUsedOneForANewPrice() {
        val milk = runBlocking { catalog.saveProduct(Product("", "Milk")) }
        val a = runBlocking { catalog.saveStore(Store("", "Shop A")) }
        // Only one store: it is chosen for a product that has no price yet.
        val vm = AddPriceViewModel(SavedStateHandle(mapOf("productId" to milk)), book, catalog, prices)
        val collector = Thread { runBlocking { vm.snapshot.collect { } } }.also { it.isDaemon = true; it.start() }
        waitFor { vm.snapshot.value != null }
        vm.prefill(vm.snapshot.value!!)
        assertEquals(a, vm.form.value.storeId)
        collector.interrupt()

        // Two stores: the one used for the most recent price anywhere.
        val b = runBlocking { catalog.saveStore(Store("", "Shop B")) }
        val rice = runBlocking { catalog.saveProduct(Product("", "Rice")) }
        runBlocking { prices.add(rice, b, 199, "EUR", LocalDate.of(2026, 11, 14)) }
        val vm2 = AddPriceViewModel(SavedStateHandle(mapOf("productId" to milk)), book, catalog, prices)
        val collector2 = Thread { runBlocking { vm2.snapshot.collect { } } }.also { it.isDaemon = true; it.start() }
        waitFor { vm2.snapshot.value?.records?.isNotEmpty() == true }
        vm2.prefill(vm2.snapshot.value!!)
        assertEquals(b, vm2.form.value.storeId)
        collector2.interrupt()
    }
}
