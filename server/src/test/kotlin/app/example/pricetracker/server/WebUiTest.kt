package app.example.pricetracker.server

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The web app's static files at /web/ (the pages themselves only use synckit's API). */
class WebUiTest {

    @Test
    fun servesThePageWithAStrictPolicy() = withServer {
        val res = test.client.get("/web/")
        assertEquals(HttpStatusCode.OK, res.status)
        assertTrue(res.bodyAsText().contains("""<script type="module" src="/web/app.js"></script>"""))
        val csp = res.headers["Content-Security-Policy"].orEmpty()
        assertTrue("script-src 'self'" in csp && "style-src 'self'" in csp && "frame-ancestors 'none'" in csp, csp)
        assertEquals("no-store", res.headers[HttpHeaders.CacheControl])
        assertEquals("nosniff", res.headers["X-Content-Type-Options"])
    }

    @Test
    fun servesEveryModuleTheAppImports() = withServer {
        val app = test.client.get("/web/app.js")
        assertEquals(HttpStatusCode.OK, app.status)
        assertEquals(ContentType.Text.JavaScript.contentType, app.contentType()?.contentType)
        // Every relative import of every module resolves, so a renamed file cannot break the page silently.
        val seen = mutableSetOf("app.js")
        val queue = ArrayDeque(listOf(app.bodyAsText()))
        while (queue.isNotEmpty()) {
            for (m in Regex("""from '\./([a-z-]+\.js)'""").findAll(queue.removeFirst())) {
                val file = m.groupValues[1]
                if (!seen.add(file)) continue
                val res = test.client.get("/web/$file")
                assertEquals(HttpStatusCode.OK, res.status, file)
                queue += res.bodyAsText()
            }
        }
        assertTrue(seen.containsAll(listOf("api.js", "data.js", "dom.js", "products.js", "product.js", "stores.js", "households.js", "feeds.js", "account.js")), seen.toString())
        assertEquals(HttpStatusCode.OK, test.client.get("/web/app.css").status)
        assertEquals(HttpStatusCode.NotFound, test.client.get("/web/nothing.js").status)
    }

    @Test
    fun brandsEveryPageAsPriceTracker() = withServer {
        val res = test.client.get("/api/branding")
        assertEquals(HttpStatusCode.OK, res.status)
        val body = res.bodyAsText()
        assertTrue("""name":"PriceTracker""" in body && """showPoweredBy":false""" in body, body)
        assertTrue("""logoUrl":"/branding/logo.svg""" in body && """faviconUrl":"/branding/favicon.svg""" in body, body)
        assertTrue("""version":"${BuildInfo.VERSION}""" in body, body)
        val logo = test.client.get("/branding/logo.svg")
        assertEquals(HttpStatusCode.OK, logo.status)
        assertTrue(logo.bodyAsText().contains("#0F766E"))
    }

    @Test
    fun canBeTurnedOff() {
        assertTrue(WebUi.enabled { null })
        assertTrue(WebUi.enabled { "true" })
        assertFalse(WebUi.enabled { " False " })
    }
}
