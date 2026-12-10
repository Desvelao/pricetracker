package app.example.pricetracker.server

import dev.synckit.protocol.Protocol
import dev.synckit.protocol.SynckitJson
import dev.synckit.protocol.model.Change
import dev.synckit.protocol.model.PullResponse
import dev.synckit.protocol.model.PushRequest
import dev.synckit.protocol.model.PushResponse
import dev.synckit.protocol.model.RegisterRequest
import dev.synckit.protocol.model.SyncRecord
import dev.synckit.protocol.model.TokenResponse
import dev.synckit.server.Config
import dev.synckit.server.RegistrationMode
import dev.synckit.server.Synckit
import dev.synckit.server.auth.Passwords
import dev.synckit.server.dsl.syncApp
import dev.synckit.server.http.synckitModule
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The PostgreSQL the tests run on: TEST_JDBC_URL (make server-test starts the throwaway `test-db` service). Every
 * test drops and recreates the public schema, so never point it at a real database.
 */
object TestDatabase {
    val url: String = System.getenv("TEST_JDBC_URL")?.takeIf { it.isNotBlank() }
        ?: error("Set TEST_JDBC_URL (run the tests with `make server-test`, which starts a throwaway PostgreSQL)")
    val user: String = System.getenv("TEST_JDBC_USER") ?: "pricetracker"
    val password: String = System.getenv("TEST_JDBC_PASSWORD") ?: "test"

    fun reset() {
        DriverManager.getConnection(url, user, password).use { c ->
            c.createStatement().use { it.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public") }
        }
    }
}

/** The server clock in tests: a fixed day, so "today" and offer ends are predictable. */
val TODAY: LocalDate = LocalDate.of(2026, 12, 4)

/** Runs [block] against a fresh database and an in-process PriceTracker server. */
fun withServer(block: suspend Harness.() -> Unit) {
    TestDatabase.reset()
    val blobDir = Files.createTempDirectory("pricetracker-blobs")
    val config = Config(
        databaseUrl = TestDatabase.url, databaseUser = TestDatabase.user, databasePassword = TestDatabase.password,
        jwtSecret = "test-secret-test-secret-test-secret-1234", publicUrl = "http://localhost",
        blobDir = blobDir, registration = RegistrationMode.OPEN,
    )
    val now = TODAY.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    // Fast password hashing: these tests are not about passwords.
    val kit = Synckit.start(config, syncApp { priceTracker() }, now = { now }, passwords = Passwords(memoryKib = 1024, iterations = 1))
    try {
        testApplication {
            application { synckitModule(kit) }
            Harness(this, kit).block()
        }
    } finally {
        (kit.db.dataSource as? AutoCloseable)?.close()
        blobDir.toFile().deleteRecursively()
    }
}

class Harness(val test: ApplicationTestBuilder, val kit: Synckit) {
    suspend fun register(username: String): Device {
        val d = Device(this, null)
        val res = d.call(HttpMethod.Post, "/api/auth/register", RegisterRequest(username, "password-$username", "phone"))
        assertEquals(HttpStatusCode.OK, res.status, res.bodyAsText())
        d.tokens = SynckitJson.decodeFromString(TokenResponse.serializer(), res.bodyAsText())
        return d
    }
}

/** One signed-in device. Paths are full paths: synckit's under /api, the app's own routes outside it. */
class Device(val h: Harness, var tokens: TokenResponse?) {
    val personal: String get() = tokens!!.personalSpaceId

    suspend fun call(method: HttpMethod, path: String, body: Any? = null): HttpResponse = h.test.client.request(path) {
        this.method = method
        header(Protocol.HEADER_PROTOCOL, Protocol.VERSION)
        header(Protocol.HEADER_APP_SCHEMA, h.kit.app.schemaVersion)
        tokens?.let { header("Authorization", "Bearer ${it.accessToken}") }
        if (body != null) {
            contentType(ContentType.Application.Json)
            @Suppress("UNCHECKED_CAST")
            setBody(SynckitJson.encodeToString(serializer(body::class.java) as KSerializer<Any>, body))
        }
    }

    suspend inline fun <reified T> ok(method: HttpMethod, path: String, body: Any? = null): T {
        val res = call(method, path, body)
        if (res.status != HttpStatusCode.OK) fail("$method $path -> ${res.status}: ${res.bodyAsText()}")
        return SynckitJson.decodeFromString(serializer<T>(), res.bodyAsText())
    }

    suspend fun noContent(method: HttpMethod, path: String, body: Any? = null) {
        val res = call(method, path, body)
        if (!res.status.isSuccess()) fail("$method $path -> ${res.status}: ${res.bodyAsText()}")
    }

    suspend fun push(vararg changes: Change): PushResponse = ok(HttpMethod.Post, "/api/sync/push", PushRequest(changes.toList()))

    suspend fun pullAll(): List<SyncRecord> {
        var cursor = 0L
        val out = mutableListOf<SyncRecord>()
        while (true) {
            val page: PullResponse = ok(HttpMethod.Get, "/api/sync/pull?since=$cursor")
            out += page.records
            cursor = page.next
            if (!page.hasMore) return out
        }
    }

    fun change(type: String, id: String, space: String = personal, baseSeq: Long = 0, deleted: Boolean = false, fields: JsonObjectBuilder.() -> Unit = {}) =
        Change(type = type, id = id, spaceId = space, baseSeq = baseSeq, fields = buildJsonObject(fields), deleted = deleted)
}

private fun HttpStatusCode.isSuccess() = value in 200..299

/** The payload of a price record as the app sends it (backup `BPrice`). */
fun JsonObjectBuilder.price(productId: String, storeId: String, cents: Long, recordedOn: LocalDate = TODAY, offerEnd: LocalDate? = null) {
    put("productId", productId); put("storeId", storeId); put("cents", cents); put("currency", "EUR")
    put("recordedOn", recordedOn.toEpochDay()); put("isOffer", offerEnd != null)
    offerEnd?.let { put("offerEnd", it.toEpochDay()) }
    put("source", "manual"); put("createdAt", 1_700_000_000_000L); put("updatedAt", 1_700_000_000_000L)
}
