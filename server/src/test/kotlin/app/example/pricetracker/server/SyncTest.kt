package app.example.pricetracker.server

import app.example.pricetracker.protocol.*
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.writeFully
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

/**
 * Runs against H2 in PostgreSQL mode by default; set TEST_JDBC_URL (plus TEST_JDBC_USER/PASSWORD) to run the same
 * tests against a real PostgreSQL, for example the compose `db` service.
 */
class SyncTest {
    private var clock = 1_800_000_000_000L
    private val dbCounter = AtomicInteger()
    private lateinit var store: Store
    private lateinit var pool: HikariDataSource

    @BeforeTest fun setUp() {
        val url = System.getenv("TEST_JDBC_URL")
        val ds = HikariDataSource(HikariConfig().apply {
            if (url != null) {
                jdbcUrl = url; username = System.getenv("TEST_JDBC_USER"); password = System.getenv("TEST_JDBC_PASSWORD")
            } else {
                jdbcUrl = "jdbc:h2:mem:t${dbCounter.incrementAndGet()}${System.nanoTime()};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
            }
            maximumPoolSize = 4
        })
        if (url != null) ds.connection.use { c -> c.createStatement().use { it.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;") } }
        migrate(ds)
        pool = ds
        store = Store(ds) { clock }
    }

    // Each test opens its own pool: close it, or PostgreSQL runs out of connections as the suite grows.
    @kotlin.test.AfterTest fun tearDown() { pool.close() }

    private fun row(table: String, id: String, updatedAt: Long, deletedAt: Long? = null, name: String = "n") = SyncChange(
        table, id, updatedAt, deletedAt,
        buildJsonObject {
            put("id", id); put("updatedAt", updatedAt); put("name", name)
            if (table == "price") put("cents", 199)
            if (deletedAt != null) put("deletedAt", deletedAt)
        },
    )

    private class Two(val a: AuthResponse, val b: AuthResponse, val space: SpaceInfo)

    private fun twoMembers(): Two {
        val a = store.register("alice", "password1", "dev-a", "Phone A", openSignUp = false, inviteCode = null)
        val space = store.createSpace(a.accountId, "Home")
        val invite = store.createInvite(a.accountId, space.id)
        val b = store.register("bob", "password2", "dev-b", "Phone B", openSignUp = false, inviteCode = invite.code)
        return Two(a, b, space)
    }

    private fun session(a: AuthResponse) = store.sessionFor(a.token)!!

    @Test fun firstAccountRegistersThenSignUpClosesUntilInvite() {
        store.register("alice", "password1", "d1", "A", false, null)
        val e = assertFailsWith<ApiException> { store.register("mallory", "password1", "d2", "M", false, null) }
        assertEquals(403, e.status)
        assertEquals(400, assertFailsWith<ApiException> { store.register("mallory", "password1", "d2", "M", false, "WRONGCODE1") }.status)
        store.register("open1", "password1", "d3", "O", true, null)
    }

    @Test fun inviteIsSingleUseExpiresAndNeedsOwner() {
        val t = twoMembers()
        assertEquals(listOf("Home"), store.spacesOf(t.b.accountId).map { it.name })
        val code = store.createInvite(t.a.accountId, t.space.id).code
        store.register("carol", "password3", "dc", "C", false, code)
        assertEquals(400, assertFailsWith<ApiException> { store.register("dave", "password4", "dd", "D", false, code) }.status)
        assertEquals(403, assertFailsWith<ApiException> { store.createInvite(t.b.accountId, t.space.id) }.status)
        val old = store.createInvite(t.a.accountId, t.space.id).code
        clock += Store.INVITE_TTL_MILLIS + 1
        assertEquals(400, assertFailsWith<ApiException> { store.acceptInvite(t.b.accountId, old) }.status)
    }

    @Test fun loginChecksPassword() {
        store.register("alice", "password1", "d1", "A", false, null)
        assertEquals(401, assertFailsWith<ApiException> { store.login("alice", "nope-nope", "d1", "A") }.status)
        assertEquals(401, assertFailsWith<ApiException> { store.login("nobody", "password1", "d1", "A") }.status)
        assertNotNull(store.sessionFor(store.login("Alice", "password1", "d1", "A").token))
        assertNull(store.sessionFor("not-a-token"))
    }

    @Test fun twoDevicesConverge() {
        val t = twoMembers()
        store.push(session(t.a), t.space.id, listOf(row("product", "p1", 100, name = "milk"), row("price", "r1", 100)))
        store.push(session(t.b), t.space.id, listOf(row("store", "s1", 110)))
        val pulled = store.pull(t.b.accountId, t.space.id, 0, 100)
        assertEquals(setOf("p1", "r1", "s1"), pulled.changes.map { it.change.id }.toSet())
        assertFalse(pulled.hasMore)
        assertEquals("dev-a", pulled.changes.first { it.change.id == "p1" }.deviceId)
        // Nothing new after the cursor.
        assertTrue(store.pull(t.a.accountId, t.space.id, pulled.cursor, 100).changes.isEmpty())
    }

    @Test fun newerEditWinsOlderEditIgnoredAndReplayIsIdempotent() {
        val t = twoMembers()
        val s = session(t.a)
        assertEquals(1, store.push(s, t.space.id, listOf(row("product", "p1", 100, name = "old"))).accepted)
        assertEquals(1, store.push(s, t.space.id, listOf(row("product", "p1", 200, name = "new"))).accepted)
        val r = store.push(s, t.space.id, listOf(row("product", "p1", 150, name = "mid")))
        assertEquals(0, r.accepted); assertEquals(1, r.ignored)
        assertEquals(1, store.push(s, t.space.id, listOf(row("product", "p1", 200, name = "new"))).ignored)
        val final = store.pull(t.a.accountId, t.space.id, 0, 10).changes.single().change
        assertEquals("new", (final.row["name"] as JsonPrimitive).content)
    }

    @Test fun deleteBeatsOlderEditButNotNewerOne() {
        val t = twoMembers()
        val s = session(t.a)
        store.push(s, t.space.id, listOf(row("product", "p1", 100)))
        store.push(s, t.space.id, listOf(row("product", "p1", 300, deletedAt = 300)))
        // An edit made offline before the delete arrives late and loses.
        assertEquals(1, store.push(session(t.b), t.space.id, listOf(row("product", "p1", 250, name = "edited"))).ignored)
        assertNotNull(store.pull(t.a.accountId, t.space.id, 0, 10).changes.single().change.deletedAt)
        // A genuinely newer edit brings it back, same rule as the app's merge import.
        assertEquals(1, store.push(session(t.b), t.space.id, listOf(row("product", "p1", 400))).accepted)
        assertNull(store.pull(t.a.accountId, t.space.id, 0, 10).changes.single().change.deletedAt)
        // Equal timestamps: the delete wins.
        store.push(s, t.space.id, listOf(row("product", "p2", 500)))
        assertEquals(1, store.push(s, t.space.id, listOf(row("product", "p2", 500, deletedAt = 500))).accepted)
    }

    @Test fun pullPagesByCursor() {
        val t = twoMembers()
        store.push(session(t.a), t.space.id, (1..5).map { row("product", "p$it", 100L + it) })
        val first = store.pull(t.a.accountId, t.space.id, 0, 2)
        assertEquals(2, first.changes.size); assertTrue(first.hasMore)
        val second = store.pull(t.a.accountId, t.space.id, first.cursor, 2)
        val third = store.pull(t.a.accountId, t.space.id, second.cursor, 2)
        assertEquals(1, third.changes.size); assertFalse(third.hasMore)
        assertEquals(5, (first.changes + second.changes + third.changes).map { it.change.id }.toSet().size)
    }

    @Test fun invalidChangesAreRejectedNotStored() {
        val t = twoMembers()
        val s = session(t.a)
        val bad = listOf(
            row("secrets", "x1", 100),
            row("product", "../etc", 100),
            row("product", "p1", clock + Store.MAX_FUTURE_MILLIS + 1),
            row("price", "r1", 100).copy(row = buildJsonObject { put("id", "r1"); put("updatedAt", 100); put("cents", -5) }),
            row("product", "p2", 100).copy(row = buildJsonObject { put("id", "other"); put("updatedAt", 100) }),
            row("product", "p3", 100).copy(row = JsonObject(mapOf("id" to JsonPrimitive("p3"), "updatedAt" to JsonPrimitive(100), "blob" to JsonPrimitive("x".repeat(70_000))))),
        )
        fun priceRow(id: String, vararg extra: Pair<String, JsonPrimitive>) = row("price", id, 100).copy(row = buildJsonObject {
            put("id", id); put("updatedAt", 100); put("cents", 199); extra.forEach { (k, v) -> put(k, v) }
        })
        val moreBad = listOf(
            priceRow("zero", "cents" to JsonPrimitive(0)).let { it.copy(row = buildJsonObject { put("id", "zero"); put("updatedAt", 100); put("cents", 0) }) },
            priceRow("huge").let { it.copy(row = buildJsonObject { put("id", "huge"); put("updatedAt", 100); put("cents", Long.MAX_VALUE) }) },
            priceRow("farday", "recordedOn" to JsonPrimitive(Long.MAX_VALUE)),
            priceRow("cur", "currency" to JsonPrimitive("EUROS")),
            priceRow("del", "deletedAt" to JsonPrimitive(50)),          // row says deleted, the change does not
            row("purchase", "u1", 100).copy(row = buildJsonObject { put("id", "u1"); put("updatedAt", 100); put("dateEpochDay", Long.MIN_VALUE) }),
        )
        val r = store.push(s, t.space.id, bad + moreBad)
        assertEquals(0, r.accepted); assertEquals(12, r.rejected.size)
        assertTrue(store.pull(t.a.accountId, t.space.id, 0, 10).changes.isEmpty())
    }

    @Test fun priceAttributionIsStampedByTheServerAndKeptOnLaterChanges() {
        val t = twoMembers()
        fun price(updatedAt: Long, cents: Int, by: String) = SyncChange("price", "r1", updatedAt, null, buildJsonObject {
            put("id", "r1"); put("updatedAt", updatedAt); put("cents", cents); put("recordedBy", by); put("deviceName", "Forged")
        })
        store.push(session(t.b), t.space.id, listOf(price(100, 199, "alice")))
        store.push(session(t.a), t.space.id, listOf(price(200, 250, "carol"))) // another member edits it later
        val row = store.pull(t.a.accountId, t.space.id, 0, 10).changes.single().change.row
        assertEquals("bob", (row["recordedBy"] as JsonPrimitive).content)      // the first pusher, not what the client claimed
        assertEquals("Phone B", (row["deviceName"] as JsonPrimitive).content)
        assertEquals(250, (row["cents"] as JsonPrimitive).content.toInt())
    }

    @Test fun otherSpacesAreInvisible() {
        val t = twoMembers()
        val c = store.register("carol", "password3", "dc", "C", true, null)
        store.push(session(t.a), t.space.id, listOf(row("product", "p1", 100)))
        assertEquals(404, assertFailsWith<ApiException> { store.pull(c.accountId, t.space.id, 0, 10) }.status)
        assertEquals(404, assertFailsWith<ApiException> { store.push(session(c), t.space.id, listOf(row("product", "p9", 100))) }.status)
        assertEquals(404, assertFailsWith<ApiException> { store.createInvite(c.accountId, t.space.id) }.status)
        assertEquals(404, assertFailsWith<ApiException> { store.photo(c.accountId, t.space.id, "p1") }.status)
        // The same row id in two spaces is two rows.
        val mine = store.createSpace(c.accountId, "Mine")
        store.push(session(c), mine.id, listOf(row("product", "p1", 100, name = "carol")))
        assertEquals("n", (store.pull(t.a.accountId, t.space.id, 0, 10).changes.single().change.row["name"] as JsonPrimitive).content)
    }

    @Test fun photosAreJpegOnlyAndLimited() {
        val t = twoMembers()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        store.push(session(t.a), t.space.id, listOf(row("product", "p1", 100)))
        store.putPhoto(t.a.accountId, t.space.id, "p1", jpeg)
        assertContentEquals(jpeg, store.photo(t.b.accountId, t.space.id, "p1"))
        store.putPhoto(t.b.accountId, t.space.id, "p1", jpeg + 4)
        assertEquals(6, store.photo(t.a.accountId, t.space.id, "p1")!!.size)
        assertEquals(415, assertFailsWith<ApiException> { store.putPhoto(t.a.accountId, t.space.id, "p1", byteArrayOf(1, 2, 3)) }.status)
        assertEquals(413, assertFailsWith<ApiException> { store.putPhoto(t.a.accountId, t.space.id, "p1", ByteArray(Protocol.MAX_PHOTO_BYTES + 1)) }.status)
        assertEquals(400, assertFailsWith<ApiException> { store.putPhoto(t.a.accountId, t.space.id, "../x", jpeg) }.status)
        assertNull(store.photo(t.a.accountId, t.space.id, "none"))
    }

    @Test fun photosNeedALiveProductAndGoWhenItIsDeletedOrCleared() {
        val t = twoMembers()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3)
        // A made-up product id cannot be used to store photos.
        assertEquals(404, assertFailsWith<ApiException> { store.putPhoto(t.a.accountId, t.space.id, "made-up", jpeg) }.status)
        store.push(session(t.a), t.space.id, listOf(row("product", "p1", 100), row("product", "p2", 100)))
        store.putPhoto(t.a.accountId, t.space.id, "p1", jpeg)
        store.putPhoto(t.a.accountId, t.space.id, "p2", jpeg)
        // Deleting the product removes its photo with it.
        store.push(session(t.a), t.space.id, listOf(row("product", "p1", 200, deletedAt = 200)))
        assertNull(store.photo(t.a.accountId, t.space.id, "p1"))
        assertEquals(404, assertFailsWith<ApiException> { store.putPhoto(t.a.accountId, t.space.id, "p1", jpeg) }.status)
        // A member can clear a photo explicitly; a non-member cannot.
        store.deletePhoto(t.b.accountId, t.space.id, "p2")
        assertNull(store.photo(t.a.accountId, t.space.id, "p2"))
        val outsider = store.register("dave", "password4", "dd", "D", true, null)
        assertEquals(404, assertFailsWith<ApiException> { store.deletePhoto(outsider.accountId, t.space.id, "p2") }.status)
    }

    @Test fun limiterForgetsExpiredKeysSoRandomKeysCannotFillMemory() {
        val l = LoginLimiter({ clock }, maxFailures = 3, windowMillis = 1000)
        repeat(1_500) { l.fail("user$it|1.2.3.4") }
        clock += 1001
        l.blocked("anything") // the table is large, so expired entries are purged
        assertEquals(0, l.size())
    }

    @Test fun signUpAndLoginAreLimitedPerAddressAndProxyHeaderIsHonoured() = testApplication {
        application { module(store, openSignUp = true, proxyHeader = "X-Forwarded-For") { clock } }
        val client = createClient { install(ContentNegotiation) { json() } }
        // Many different usernames from one address (spraying): blocked after 50 failures, whatever the username.
        suspend fun login(user: String, ip: String) = client.post("/v1/auth/login") {
            header("X-Forwarded-For", "9.9.9.9, $ip"); contentType(ContentType.Application.Json); setBody(LoginRequest(user, "wrong-pass", "d", "n"))
        }.status
        repeat(50) { assertEquals(HttpStatusCode.Unauthorized, login("user$it", "5.5.5.5")) }
        assertEquals(HttpStatusCode.TooManyRequests, login("another", "5.5.5.5"))
        // A different address (the proxy's last entry) is not affected.
        assertEquals(HttpStatusCode.Unauthorized, login("another", "6.6.6.6"))
        // Registering is limited per address too: 20 attempts an hour.
        suspend fun register(i: Int) = client.post("/v1/auth/register") {
            header("X-Forwarded-For", "7.7.7.7"); contentType(ContentType.Application.Json); setBody(RegisterRequest("person$i", "password1", "dev$i", "Phone"))
        }.status
        repeat(20) { assertEquals(HttpStatusCode.OK, register(it)) }
        assertEquals(HttpStatusCode.TooManyRequests, register(99))
    }

    @Test fun changePasswordAndDeleteAccountLimitWrongPasswordGuesses() = testApplication {
        application { module(store, openSignUp = true) { clock } }
        val client = createClient { install(ContentNegotiation) { json() } }
        val session = client.post("/v1/auth/register") {
            contentType(ContentType.Application.Json); setBody(RegisterRequest("guessme", "password1", "dg", "Phone"))
        }.body<AuthResponse>()
        suspend fun change(old: String) = client.post("/v1/auth/password") {
            header("Authorization", "Bearer ${session.token}"); contentType(ContentType.Application.Json)
            setBody(ChangePasswordRequest(old, "password2"))
        }.status
        repeat(10) { assertEquals(HttpStatusCode.Unauthorized, change("wrong-pass-$it")) }
        // Blocked now, even with the right password, and on the other endpoint too.
        assertEquals(HttpStatusCode.TooManyRequests, change("password1"))
        assertEquals(HttpStatusCode.TooManyRequests, client.post("/v1/auth/delete-account") {
            header("Authorization", "Bearer ${session.token}"); contentType(ContentType.Application.Json)
            setBody(DeleteAccountRequest("password1"))
        }.status)
    }

    @Test fun pullReportsTheSpacesLastSeqSoClientsCanSpotARestoredServer() {
        val t = twoMembers()
        store.push(session(t.a), t.space.id, listOf(row("store", "s1", 100)))
        val page = store.pull(t.a.accountId, t.space.id, 0, 10)
        assertEquals(page.cursor, page.lastSeq)
        // A cursor beyond lastSeq (restored server) still answers with the real last sequence.
        assertEquals(page.lastSeq, store.pull(t.a.accountId, t.space.id, page.cursor + 50, 10).lastSeq)
    }

    @Test fun ownerManagesMembersNameInvitesAndSpace() {
        val t = twoMembers()
        assertEquals(listOf("alice" to "owner", "bob" to "member"), store.members(t.a.accountId, t.space.id).map { it.username to it.role })
        // Members are not owners (403) and outsiders see nothing (404).
        assertEquals(403, assertFailsWith<ApiException> { store.members(t.b.accountId, t.space.id) }.status)
        assertEquals(403, assertFailsWith<ApiException> { store.renameSpace(t.b.accountId, t.space.id, "x") }.status)
        assertEquals(403, assertFailsWith<ApiException> { store.deleteSpace(t.b.accountId, t.space.id) }.status)
        val outsider = store.register("carol", "password3", "dc", "C", true, null)
        assertEquals(404, assertFailsWith<ApiException> { store.members(outsider.accountId, t.space.id) }.status)
        assertEquals("Flat", store.renameSpace(t.a.accountId, t.space.id, " Flat ").name)
        // Revoked invites no longer work.
        val code = store.createInvite(t.a.accountId, t.space.id).code
        store.revokeInvites(t.a.accountId, t.space.id)
        assertEquals(400, assertFailsWith<ApiException> { store.acceptInvite(outsider.accountId, code) }.status)
        // The owner cannot remove themselves this way, but can remove bob, who then loses access.
        assertEquals(400, assertFailsWith<ApiException> { store.removeMemberAsOwner(t.a.accountId, t.space.id, t.a.accountId) }.status)
        store.removeMemberAsOwner(t.a.accountId, t.space.id, t.b.accountId)
        assertEquals(404, assertFailsWith<ApiException> { store.pull(t.b.accountId, t.space.id, 0, 10) }.status)
        store.deleteSpace(t.a.accountId, t.space.id)
        assertEquals(404, assertFailsWith<ApiException> { store.pull(t.a.accountId, t.space.id, 0, 10) }.status)
    }

    @Test fun deletingAnAccountRemovesItsNameFromPriceRows() {
        val t = twoMembers()
        store.push(session(t.b), t.space.id, listOf(row("price", "r1", 100)))
        store.push(session(t.a), t.space.id, listOf(row("price", "r2", 100)))
        val before = store.pull(t.a.accountId, t.space.id, 0, 10).changes.associate { it.change.id to it.change.row["recordedBy"] }
        assertEquals("bob", (before["r1"] as JsonPrimitive).content)
        store.deleteAccount(t.b.token, "password2")
        val after = store.pull(t.a.accountId, t.space.id, 0, 10).changes.associate { it.change.id to it.change.row["recordedBy"] }
        assertNull(after["r1"])
        assertEquals("alice", (after["r2"] as JsonPrimitive).content)
    }

    @Test fun limiterBlocksAfterRepeatedFailures() {
        val l = LoginLimiter({ clock }, maxFailures = 3, windowMillis = 1000)
        repeat(3) { l.fail("k") }
        assertTrue(l.blocked("k"))
        clock += 1001
        assertFalse(l.blocked("k"))
        l.fail("k"); l.succeed("k"); repeat(2) { l.fail("k") }
        assertFalse(l.blocked("k"))
    }

    @Test fun httpFlowRequiresTokenAndRoundTrips() = testApplication {
        application { module(store, openSignUp = false) { clock } }
        val client = createClient { install(ContentNegotiation) { json() } }
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/spaces").status)
        val auth: AuthResponse = client.post("/v1/auth/register") {
            contentType(ContentType.Application.Json)
            setBody(RegisterRequest("alice", "password1", "dev-a", "Phone"))
        }.body()
        val space: SpaceInfo = client.post("/v1/spaces") {
            bearerAuth(auth.token); contentType(ContentType.Application.Json); setBody(CreateSpaceRequest("Home"))
        }.body()
        val push: PushResponse = client.post("/v1/spaces/${space.id}/push") {
            bearerAuth(auth.token); contentType(ContentType.Application.Json); setBody(PushRequest(listOf(row("product", "p1", 100))))
        }.body()
        assertEquals(1, push.accepted)
        val pull: PullResponse = client.get("/v1/spaces/${space.id}/pull?after=0") { bearerAuth(auth.token) }.body()
        assertEquals("p1", pull.changes.single().change.id)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/spaces/nope/pull") { bearerAuth(auth.token) }.status)
        assertEquals(HttpStatusCode.OK, client.get("/health").status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/v1/auth/login") { contentType(ContentType.Application.Json); setBody("{bad") }.status)
    }

    /** A body without a Content-Length header (chunked), as a client that wants to dodge the size check would send. */
    private class Chunked(private val bytes: Int, override val contentType: ContentType = ContentType.Application.Json) :
        io.ktor.http.content.OutgoingContent.WriteChannelContent() {
        override suspend fun writeTo(channel: io.ktor.utils.io.ByteWriteChannel) {
            channel.writeFully(ByteArray(bytes) { ' '.code.toByte() })
        }
    }

    @Test fun oversizedBodiesAreRefusedEvenWithoutAContentLength() = testApplication {
        application { module(store, openSignUp = true) { clock } }
        val client = createClient { }
        // 3 MB of spaces, no length header: refused on the bytes actually read.
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/v1/auth/register") { setBody(Chunked(3 * 1024 * 1024)) }.status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/v1/auth/login") { setBody(Chunked(3 * 1024 * 1024)) }.status)
        // A small body is still read normally (and invalid JSON stays a 400).
        assertEquals(HttpStatusCode.BadRequest, client.post("/v1/auth/login") { setBody(Chunked(10)) }.status)
        // Photos: the declared length must be present and small, and the bytes read are bounded too.
        val auth = store.register("alice", "password1", "dev-a", "Phone", openSignUp = true, inviteCode = null)
        val space = store.createSpace(auth.accountId, "Home")
        val big = client.put("/v1/spaces/${space.id}/photos/p1") { bearerAuth(auth.token); setBody(ByteArray(Protocol.MAX_PHOTO_BYTES + 1)) }
        assertEquals(HttpStatusCode.PayloadTooLarge, big.status)
    }

    private fun <T> inParallel(n: Int, block: (Int) -> T): List<Result<T>> {
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(n)
        val futures = (0 until n).map { i -> pool.submit<Result<T>> { start.await(); runCatching { block(i) } } }
        start.countDown()
        return futures.map { it.get() }.also { pool.shutdown() }
    }

    @Test fun simultaneousSignUpsOfOneNameGiveOneAccountAndConflictsNotServerErrors() {
        val results = inParallel(6) { store.register("same-name", "password1", "dev-$it", "Phone", openSignUp = true, inviteCode = null) }
        assertEquals(1, results.count { it.isSuccess })
        results.filter { it.isFailure }.forEach { assertEquals(409, (it.exceptionOrNull() as ApiException).status) }
    }

    @Test fun twoSimultaneousSignUpsOnAnEmptyClosedServerCreateOnlyOneFirstAccount() {
        val results = inParallel(6) { store.register("person$it", "password1", "dev-$it", "Phone", openSignUp = false, inviteCode = null) }
        assertEquals(1, results.count { it.isSuccess })
        results.filter { it.isFailure }.forEach { assertEquals(403, (it.exceptionOrNull() as ApiException).status) }
        assertEquals(1, store.accountCount())
    }

    @Test fun sessionsExpireWhenUnusedAndSlideWhenUsed() {
        val a = store.register("alice", "password1", "dev-a", "Phone", openSignUp = false, inviteCode = null)
        clock += Store.SESSION_TTL_MILLIS - 1_000
        assertNotNull(store.sessionFor(a.token))        // still valid, and now refreshed
        clock += Store.SESSION_TTL_MILLIS - 1_000
        assertNotNull(store.sessionFor(a.token))        // slid forward by the use above
        clock += Store.SESSION_TTL_MILLIS + 1
        assertNull(store.sessionFor(a.token))           // unused for too long
    }

    @Test fun signingInAgainReplacesThatDevicesOldSession() {
        val a = store.register("alice", "password1", "dev-a", "Phone", openSignUp = false, inviteCode = null)
        val again = store.login("alice", "password1", "dev-a", "Phone")
        assertNull(store.sessionFor(a.token))
        assertNotNull(store.sessionFor(again.token))
        val other = store.login("alice", "password1", "dev-b", "Tablet")
        assertNotNull(store.sessionFor(again.token)); assertNotNull(store.sessionFor(other.token))
    }

    @Test fun changingThePasswordChecksTheOldOneAndSignsOtherDevicesOut() {
        val a = store.register("alice", "password1", "dev-a", "Phone", openSignUp = false, inviteCode = null)
        val tablet = store.login("alice", "password1", "dev-b", "Tablet")
        assertEquals(401, assertFailsWith<ApiException> { store.changePassword(a.token, "wrong-old", "password2") }.status)
        assertEquals(400, assertFailsWith<ApiException> { store.changePassword(a.token, "password1", "short") }.status)
        store.changePassword(a.token, "password1", "password2")
        assertNotNull(store.sessionFor(a.token)); assertNull(store.sessionFor(tablet.token))
        assertEquals(401, assertFailsWith<ApiException> { store.login("alice", "password1", "dev-c", "X") }.status)
        store.login("alice", "password2", "dev-c", "X")
    }

    @Test fun leavingAndDeletingAccountsHandOnOrRemoveSharedSpaces() {
        val t = twoMembers()
        store.push(session(t.a), t.space.id, listOf(row("product", "p1", 100)))
        store.leaveSpace(t.a.accountId, t.space.id)                       // the owner leaves: bob becomes owner
        assertEquals("owner", store.spacesOf(t.b.accountId).single().role)
        assertTrue(store.spacesOf(t.a.accountId).isEmpty())
        assertEquals(404, assertFailsWith<ApiException> { store.pull(t.a.accountId, t.space.id, 0, 10) }.status)
        assertEquals(1, store.pull(t.b.accountId, t.space.id, 0, 10).changes.size)  // the data stays with bob
        assertEquals(401, assertFailsWith<ApiException> { store.deleteAccount(t.b.token, "wrong") }.status)
        store.deleteAccount(t.b.token, "password2")                       // the last member: the space goes too
        assertNull(store.sessionFor(t.b.token))
        assertEquals(0, store.accountCount() - 1)                         // only alice is left
        val c = store.register("carol", "password3", "dc", "C", true, null)
        assertTrue(store.spacesOf(c.accountId).isEmpty())
    }

    @Test fun defaultDatabasePasswordsAreFlaggedAndHealthChecksTheDatabase() {
        assertTrue(Config.fromEnv(emptyMap()).weakDatabasePassword)
        assertTrue(Config.fromEnv(mapOf("DATABASE_PASSWORD" to "change-me")).weakDatabasePassword)
        assertFalse(Config.fromEnv(mapOf("DATABASE_PASSWORD" to "a-long-private-secret")).weakDatabasePassword)
        store.ping() // the in-memory database answers
    }

    @Test fun httpValidationAndAccessRules() = testApplication {
        application { module(store, openSignUp = true) { clock } }
        val client = createClient { install(ContentNegotiation) { json() } }
        suspend fun register(user: String, password: String, device: String = "dev1", name: String = "Phone") = client.post("/v1/auth/register") {
            contentType(ContentType.Application.Json); setBody(RegisterRequest(user, password, name, device)) // the request takes deviceName first, then deviceId
        }
        // Registration input is validated.
        assertEquals(HttpStatusCode.BadRequest, register("ab", "password1").status)               // username too short
        assertEquals(HttpStatusCode.BadRequest, register("Bad Name!", "password1").status)        // characters
        assertEquals(HttpStatusCode.BadRequest, register("alice", "short").status)                // password too short
        assertEquals(HttpStatusCode.BadRequest, register("alice", "password1", device = "../x").status)
        assertEquals(HttpStatusCode.BadRequest, register("alice", "password1", name = " ").status)
        val alice: AuthResponse = register("alice", "password1").body()
        val bob: AuthResponse = register("bob", "password2", device = "dev2").body()
        assertEquals(HttpStatusCode.Conflict, register("alice", "password9", device = "dev3").status)

        // Spaces: name validated, non-members see 404 on everything including photos.
        assertEquals(HttpStatusCode.BadRequest, client.post("/v1/spaces") { bearerAuth(alice.token); contentType(ContentType.Application.Json); setBody(CreateSpaceRequest(" ")) }.status)
        val space: SpaceInfo = client.post("/v1/spaces") { bearerAuth(alice.token); contentType(ContentType.Application.Json); setBody(CreateSpaceRequest("Home")) }.body()
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/spaces/${space.id}/photos/p1") { bearerAuth(bob.token) }.status)
        assertEquals(HttpStatusCode.NotFound, client.put("/v1/spaces/${space.id}/photos/p1") { bearerAuth(bob.token); setBody(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)) }.status)

        // Pushes: at most MAX_CHANGES_PER_PUSH.
        val tooMany = (1..Protocol.MAX_CHANGES_PER_PUSH + 1).map { row("product", "p$it", 100) }
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/v1/spaces/${space.id}/push") { bearerAuth(alice.token); contentType(ContentType.Application.Json); setBody(PushRequest(tooMany)) }.status)
        client.post("/v1/spaces/${space.id}/push") { bearerAuth(alice.token); contentType(ContentType.Application.Json); setBody(PushRequest((1..5).map { row("product", "q$it", 100) })) }

        // Pull: limit and cursor are clamped, never an error.
        val one: PullResponse = client.get("/v1/spaces/${space.id}/pull?after=-5&limit=0") { bearerAuth(alice.token) }.body()
        assertEquals(1, one.changes.size)
        val all: PullResponse = client.get("/v1/spaces/${space.id}/pull?after=0&limit=99999") { bearerAuth(alice.token) }.body()
        assertEquals(5, all.changes.size); assertFalse(all.hasMore)

        // Photos over HTTP: a non-JPEG is refused, a JPEG for a live product is accepted.
        assertEquals(HttpStatusCode.UnsupportedMediaType, client.put("/v1/spaces/${space.id}/photos/q1") { bearerAuth(alice.token); setBody(byteArrayOf(1, 2, 3)) }.status)
        assertEquals(HttpStatusCode.NoContent, client.put("/v1/spaces/${space.id}/photos/q1") { bearerAuth(alice.token); setBody(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1)) }.status)

        // Logout really ends the session.
        assertEquals(HttpStatusCode.NoContent, client.post("/v1/auth/logout") { bearerAuth(alice.token) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/spaces") { bearerAuth(alice.token) }.status)
    }

    @Test fun concurrentPushesToOneSpaceAllLandWithDistinctSequenceNumbers() {
        val t = twoMembers()
        val results = inParallel(8) { i ->
            store.push(if (i % 2 == 0) session(t.a) else session(t.b), t.space.id, (1..10).map { row("product", "c$i-$it", 100) })
        }
        results.forEach { assertTrue(it.isSuccess, it.exceptionOrNull()?.toString()) }
        assertEquals(80, results.sumOf { it.getOrThrow().accepted })
        val pulled = store.pull(t.a.accountId, t.space.id, 0, 1000).changes
        assertEquals(80, pulled.size)
        assertEquals(80, pulled.map { it.seq }.toSet().size)
    }
}
