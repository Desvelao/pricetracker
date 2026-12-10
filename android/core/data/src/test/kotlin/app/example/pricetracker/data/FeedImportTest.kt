package app.example.pricetracker.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.CatalogRepository
import app.example.pricetracker.data.repo.FeedImport
import app.example.pricetracker.data.repo.ProductLinkRepository
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.RemoteProduct
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FeedImportTest {
    private lateinit var db: AppDatabase
    private val time = FakeTime()
    private lateinit var catalog: CatalogRepository
    private lateinit var links: ProductLinkRepository
    private lateinit var import: FeedImport

    @Before fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        catalog = CatalogRepository(db.products(), db.stores(), db.prices(), time, db)
        links = ProductLinkRepository(db.productLinks(), time)
        import = FeedImport(catalog, db.products(), links)
    }

    @After fun tearDown() = db.close()

    private val remote = RemoteProduct(
        "fc_1_m", "Leche entera", listOf("841", " 999 "), "alice",
        brand = "Granja", packSize = 1.0, packUnit = "L", pricedPerUnit = false, category = "Dairy",
    )

    @Test fun addingCopiesTheProductAndLinksItIncluded() = runBlocking {
        val id = import.addFromFeed(remote)
        val p = catalog.observeProducts().first().single { it.id == id }
        assertEquals("Leche entera", p.name)
        assertEquals("Granja", p.brand)
        assertEquals(1.0, p.packSize!!, 0.0)
        assertEquals("L", p.packUnit)
        assertEquals("Dairy", p.category)
        assertEquals(setOf("841", "999"), p.barcodes.toSet())
        val link = links.observe().first().single()
        assertEquals(id to "fc_1_m", link.localProductId to link.remoteProductId)
        assertTrue(link.included)
        assertEquals("alice", link.sourceUser)
    }

    @Test fun aBarcodeAlreadyOnAProductIsNeitherCopiedNorMoved() = runBlocking {
        val mine = catalog.saveProduct(Product("", "My milk", barcodes = listOf("841")))
        val id = import.addFromFeed(remote)
        val all = catalog.observeProducts().first().associateBy { it.id }
        assertEquals(listOf("841"), all.getValue(mine).barcodes)
        assertEquals(listOf("999"), all.getValue(id).barcodes)
    }

    @Test fun linkingPointsAnExistingProductAtTheFeedProduct() = runBlocking {
        val mine = catalog.saveProduct(Product("", "My milk"))
        import.link(mine, remote)
        assertEquals(listOf(mine to "fc_1_m"), links.observe().first().map { it.localProductId to it.remoteProductId })
    }
}
