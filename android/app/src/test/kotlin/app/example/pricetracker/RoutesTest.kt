package app.example.pricetracker

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class) // not PriceTrackerApp: the sync flavour would start WorkManager
class RoutesTest {
    @Test fun aBarcodeWithSpecialCharactersSurvivesTheRoute() {
        val code = "A&B/1?x=%20 #y"
        val route = productFormRoute(code)
        val uri = Uri.parse("app://$route")
        assertEquals(code, uri.getQueryParameter("barcode"))
        assertNull(uri.getQueryParameter("id"))
    }

    @Test fun aPlainCodeStaysReadable() {
        assertEquals("productForm?barcode=5449000000996", productFormRoute("5449000000996"))
    }
}
