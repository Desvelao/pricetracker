package app.example.pricetracker

import app.example.pricetracker.protocol.*
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** The HTTP client against a tiny local server: headers, bodies, error mapping, redirects. */
class SyncApiTest {
    private lateinit var server: HttpServer
    private val seen = mutableListOf<String>()
    private var base = ""

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.readBytes()
            seen += "${ex.requestMethod} ${ex.requestURI} auth=${ex.requestHeaders.getFirst("Authorization")} len=${body.size}"
            fun reply(code: Int, text: String, type: String = "application/json") {
                val bytes = text.toByteArray()
                ex.responseHeaders.add("Content-Type", type)
                ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
            }
            if (ex.requestURI.path.startsWith("/redirect")) { ex.responseHeaders.add("Location", "http://127.0.0.1:1/steal"); ex.sendResponseHeaders(302, -1); ex.close(); return@createContext }
            when (ex.requestURI.path) {
                "/v1/auth/login" -> if (String(body).contains("\"password\":\"right\"")) reply(200, """{"token":"tok","accountId":"a1","username":"alice"}""")
                    else reply(401, """{"error":"Wrong username or password"}""")
                "/v1/spaces/s1/push" -> reply(200, """{"accepted":${Regex("\"table\"").findAll(String(body)).count()},"ignored":0,"cursor":7}""")
                "/v1/spaces/s1/pull" -> reply(200, """{"changes":[],"cursor":7,"hasMore":false,"extra":"ignored by the client"}""")
                "/v1/spaces/s1/photos/p1" -> if (ex.requestMethod == "PUT") reply(204.coerceAtLeast(200), "") else reply(200, "JPEGDATA", "image/jpeg")
                "/v1/spaces/s1/photos/none" -> reply(404, """{"error":"No photo"}""")
                "/v1/spaces/s2/pull" -> reply(200, "<html>captive portal</html>", "text/html")
                "/v1/spaces" -> reply(500, "<html>boom</html>", "text/html")
                else -> reply(404, """{"error":"nope"}""")
            }
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun stop() = server.stop(0)

    @Test fun normaliseAcceptsPlainAddressesOnly() {
        assertEquals("https://prices.example.com", SyncApi.normalise(" https://prices.example.com/ "))
        assertEquals("https://h.example:8443/sync", SyncApi.normalise("https://h.example:8443/sync/"))
        for (bad in listOf("", "prices.example.com", "ftp://x.example", "https://u:p@x.example", "https://x.example?a=1", "https://", "javascript:alert(1)")) {
            try { SyncApi.normalise(bad); fail("accepted: $bad") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun loginSendsJsonAndReturnsToken() = runBlocking {
        val auth = SyncApi(base, null).login(LoginRequest("alice", "right", "Phone", "dev1"))
        assertEquals("tok", auth.token)
        assertTrue(seen.single().startsWith("POST /v1/auth/login auth=null"))
    }

    @Test fun wrongPasswordSurfacesServerMessageAnd401() = runBlocking {
        try { SyncApi(base, null).login(LoginRequest("alice", "wrong", "Phone", "dev1")); fail() }
        catch (e: SyncHttpException) { assertEquals(401, e.status); assertEquals("Wrong username or password", e.message) }
    }

    @Test fun aNonJsonPageWithStatus200IsNotAnIoErrorSoSyncOnceMustCatchEverything() = runBlocking {
        try { SyncApi(base, "tok").pull("s2", 0, 500); fail() }
        catch (e: Exception) {
            // Neither an HTTP error nor an IOException: SyncEngine.syncOnce has a catch-all for exactly this.
            assertTrue(e.toString(), e !is SyncHttpException && e !is java.io.IOException)
        }
    }

    @Test fun pushAndPullUseTheBearerToken() = runBlocking {
        val api = SyncApi(base, "tok")
        val row = buildJsonObject { put("id", "p1"); put("updatedAt", 5) }
        val pushed = api.push("s1", listOf(SyncChange("product", "p1", 5, null, row), SyncChange("store", "s9", 5, null, row)))
        assertEquals(2, pushed.accepted); assertEquals(7, pushed.cursor)
        val pulled = api.pull("s1", 3, 500)
        assertEquals(7, pulled.cursor)
        assertTrue(seen.all { it.contains("auth=Bearer tok") })
        assertTrue(seen.any { it.startsWith("GET /v1/spaces/s1/pull?after=3&limit=500") })
    }

    @Test fun photosRoundTripAndMissingIsNull() = runBlocking {
        val api = SyncApi(base, "tok")
        api.putPhoto("s1", "p1", byteArrayOf(1, 2, 3))
        assertTrue(seen.any { it.startsWith("PUT /v1/spaces/s1/photos/p1") && it.endsWith("len=3") })
        assertArrayEquals("JPEGDATA".toByteArray(), api.photo("s1", "p1"))
        assertNull(api.photo("s1", "none"))
    }

    @Test fun nonJsonErrorBodyStillGivesAUsefulException() = runBlocking {
        try { SyncApi(base, "tok").spaces(); fail() } catch (e: SyncHttpException) { assertEquals(500, e.status); assertTrue(e.message!!.contains("500")) }
    }

    @Test fun redirectsAreNotFollowed() = runBlocking {
        try { SyncApi("$base/redirect", "tok").spaces(); fail("a redirect must be an error") }
        catch (e: SyncHttpException) { assertEquals(302, e.status) }
        assertTrue(seen.single().contains("/redirect/v1/spaces"))
    }
}
