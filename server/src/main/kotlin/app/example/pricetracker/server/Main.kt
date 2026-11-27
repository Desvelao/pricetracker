package app.example.pricetracker.server

import app.example.pricetracker.protocol.*
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.DefaultJson
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.server.application.*
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import javax.sql.DataSource
import kotlinx.serialization.SerializationException
import org.flywaydb.core.Flyway

data class Config(
    val jdbcUrl: String,
    val dbUser: String,
    val dbPassword: String,
    val port: Int,
    /** When false (the default), only the first account and people holding an invite code can register. */
    val openSignUp: Boolean,
    /**
     * Name of the header a trusted reverse proxy sets with the real client address (for example `X-Forwarded-For`).
     * Unset means connections are not proxied and the socket address is used. Only set it behind a proxy that
     * overwrites the header, or clients could pick their own address.
     */
    val proxyHeader: String? = null,
) {
    /** True for the well-known defaults: an empty password or the compose file's `change-me`. */
    val weakDatabasePassword: Boolean get() = dbPassword.isBlank() || dbPassword == "change-me"

    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()) = Config(
            jdbcUrl = env["DATABASE_URL"] ?: "jdbc:postgresql://localhost:5432/pricetracker",
            dbUser = env["DATABASE_USER"] ?: "pricetracker",
            dbPassword = env["DATABASE_PASSWORD"] ?: "",
            port = env["PORT"]?.toIntOrNull() ?: 8080,
            openSignUp = env["OPEN_SIGN_UP"]?.lowercase() == "true",
            proxyHeader = env["TRUSTED_PROXY_HEADER"]?.trim()?.ifBlank { null },
        )
    }
}

fun dataSource(config: Config): DataSource = HikariDataSource(HikariConfig().apply {
    jdbcUrl = config.jdbcUrl
    username = config.dbUser
    password = config.dbPassword
    maximumPoolSize = 10
    connectionTimeout = 5_000          // fail a request fast instead of waiting 30 s for a connection
    leakDetectionThreshold = 30_000    // log a connection held longer than this
})

fun migrate(ds: DataSource) { Flyway.configure().dataSource(ds).load().migrate() }

fun main() {
    val config = Config.fromEnv()
    if (config.weakDatabasePassword) {
        org.slf4j.LoggerFactory.getLogger("config").warn("The database password is empty or the default 'change-me'. Set POSTGRES_PASSWORD to something private.")
    }
    val ds = dataSource(config)
    migrate(ds)
    embeddedServer(Netty, port = config.port, host = "0.0.0.0") { module(Store(ds) { System.currentTimeMillis() }, config.openSignUp, config.proxyHeader) { System.currentTimeMillis() } }.start(wait = true)
}

/** Request bodies are small except photos; refuse anything larger than this. */
private const val MAX_BODY_BYTES = 2L * 1024 * 1024

/**
 * Reads the body, but never more than [max] bytes: the Content-Length header is checked first, and the bytes actually
 * read are counted too, because a chunked request has no length and a client can lie about it.
 */
internal suspend fun ApplicationCall.readBody(max: Long): ByteArray {
    val declared = request.header(HttpHeaders.ContentLength)?.toLongOrNull()
    if (declared != null && declared > max) throw ApiException(413, "Request too large")
    val bytes = receiveChannel().readRemaining(max + 1).readByteArray()
    if (bytes.size > max) throw ApiException(413, "Request too large")
    return bytes
}

/** A JSON request body, read with the size limit; invalid JSON is a 400 through the SerializationException handler. */
internal suspend inline fun <reified T : Any> ApplicationCall.receiveJson(): T =
    DefaultJson.decodeFromString(readBody(MAX_BODY_BYTES).decodeToString())

fun Application.module(store: Store, openSignUp: Boolean, proxyHeader: String? = null, now: () -> Long) {
    val limiter = LoginLimiter(now)                                              // failed logins per username + address
    val ipLimiter = LoginLimiter(now, maxFailures = 50)                          // failed logins per address, any username
    val signUpLimiter = LoginLimiter(now, maxFailures = 20, windowMillis = 3_600_000L) // register / invite attempts per address
    install(ContentNegotiation) { json() }
    install(StatusPages) {
        exception<ApiException> { call, e -> call.respond(HttpStatusCode.fromValue(e.status), ErrorResponse(e.message ?: "error")) }
        exception<SerializationException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorResponse("Malformed request")) }
        exception<io.ktor.server.plugins.BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, ErrorResponse("Malformed request")) }
        exception<Throwable> { call, e ->
            call.application.environment.log.error("Unhandled error", e)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse("Server error"))
        }
    }

    fun ApplicationCall.token(): String =
        request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith("Bearer ") }?.removePrefix("Bearer ")?.trim()
            ?: throw ApiException(401, "Not signed in")
    fun ApplicationCall.session(): Session = store.sessionFor(token()) ?: throw ApiException(401, "Not signed in")
    /** The caller's address: the proxy's header (last entry, the one the proxy added) when configured, else the socket. */
    fun ApplicationCall.clientIp(): String =
        proxyHeader?.let { request.header(it) }?.split(',')?.lastOrNull()?.trim()?.ifBlank { null } ?: request.local.remoteAddress
    /** A stolen bearer token must not allow unlimited password guesses: wrong passwords count per account and per address. */
    fun <T> ApplicationCall.guessLimited(block: () -> T): T {
        val ip = clientIp()
        val key = "pw|" + session().accountId
        if (limiter.blocked(key) || ipLimiter.blocked(ip)) throw ApiException(429, "Too many failed attempts, try again later")
        try {
            return block().also { limiter.succeed(key) }
        } catch (e: ApiException) {
            if (e.status == 401 && e.message == "Wrong password") { limiter.fail(key); ipLimiter.fail(ip) }
            throw e
        }
    }
    fun ApplicationCall.spaceId(): String = parameters["id"] ?: throw ApiException(400, "Missing space id")

    routing {
        get("/health") { store.ping(); call.respondText("ok") } // 500 when the database cannot be reached
        route("/v1") {
            post("/auth/register") {
                val ip = call.clientIp()
                if (signUpLimiter.blocked(ip)) throw ApiException(429, "Too many attempts, try again later")
                signUpLimiter.fail(ip) // every attempt counts, successful or not
                val r = call.receiveJson<RegisterRequest>()
                call.respond(store.register(r.username, r.password, r.deviceId, r.deviceName, openSignUp, r.inviteCode))
            }
            post("/auth/login") {
                val r = call.receiveJson<LoginRequest>()
                val ip = call.clientIp()
                val key = r.username.trim().lowercase() + "|" + ip
                if (limiter.blocked(key) || ipLimiter.blocked(ip)) throw ApiException(429, "Too many failed attempts, try again later")
                try {
                    call.respond(store.login(r.username, r.password, r.deviceId, r.deviceName)).also { limiter.succeed(key) }
                } catch (e: ApiException) {
                    if (e.status == 401) { limiter.fail(key); ipLimiter.fail(ip) }
                    throw e
                }
            }
            post("/auth/password") {
                val r = call.receiveJson<ChangePasswordRequest>()
                call.guessLimited { store.changePassword(call.token(), r.oldPassword, r.newPassword) }
                call.respond(HttpStatusCode.NoContent)
            }
            post("/auth/delete-account") {
                val r = call.receiveJson<DeleteAccountRequest>()
                call.guessLimited { store.deleteAccount(call.token(), r.password) }
                call.respond(HttpStatusCode.NoContent)
            }
            post("/spaces/{id}/leave") { store.leaveSpace(call.session().accountId, call.spaceId()); call.respond(HttpStatusCode.NoContent) }
            post("/auth/logout") { store.logout(call.token()); call.respond(HttpStatusCode.NoContent) }
            get("/spaces") { call.respond(SpacesResponse(store.spacesOf(call.session().accountId))) }
            post("/spaces") {
                call.respond(HttpStatusCode.Created, store.createSpace(call.session().accountId, call.receiveJson<CreateSpaceRequest>().name))
            }
            get("/spaces/{id}/members") { call.respond(MembersResponse(store.members(call.session().accountId, call.spaceId()))) }
            delete("/spaces/{id}/members/{accountId}") {
                val member = call.parameters["accountId"] ?: throw ApiException(400, "Missing account id")
                store.removeMemberAsOwner(call.session().accountId, call.spaceId(), member)
                call.respond(HttpStatusCode.NoContent)
            }
            patch("/spaces/{id}") {
                call.respond(store.renameSpace(call.session().accountId, call.spaceId(), call.receiveJson<RenameSpaceRequest>().name))
            }
            delete("/spaces/{id}") { store.deleteSpace(call.session().accountId, call.spaceId()); call.respond(HttpStatusCode.NoContent) }
            delete("/spaces/{id}/invites") { store.revokeInvites(call.session().accountId, call.spaceId()); call.respond(HttpStatusCode.NoContent) }
            post("/spaces/{id}/invites") { call.respond(store.createInvite(call.session().accountId, call.spaceId())) }
            post("/invites/accept") {
                val ip = call.clientIp()
                if (signUpLimiter.blocked(ip)) throw ApiException(429, "Too many attempts, try again later")
                signUpLimiter.fail(ip)
                call.respond(store.acceptInvite(call.session().accountId, call.receiveJson<AcceptInviteRequest>().code))
            }
            post("/spaces/{id}/push") {
                val s = call.session()
                val req = call.receiveJson<PushRequest>()
                if (req.changes.size > Protocol.MAX_CHANGES_PER_PUSH) throw ApiException(413, "At most ${Protocol.MAX_CHANGES_PER_PUSH} changes per push")
                call.respond(store.push(s, call.spaceId(), req.changes))
            }
            get("/spaces/{id}/pull") {
                val s = call.session()
                val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0L
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 500
                call.respond(store.pull(s.accountId, call.spaceId(), after, limit))
            }
            put("/spaces/{id}/photos/{productId}") {
                val s = call.session()
                val len = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
                if (len == null || len > Protocol.MAX_PHOTO_BYTES) throw ApiException(413, "Photo must be at most 300 KB")
                store.putPhoto(s.accountId, call.spaceId(), call.parameters["productId"].orEmpty(), call.readBody(Protocol.MAX_PHOTO_BYTES.toLong()))
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/spaces/{id}/photos/{productId}") {
                val s = call.session()
                store.deletePhoto(s.accountId, call.spaceId(), call.parameters["productId"].orEmpty())
                call.respond(HttpStatusCode.NoContent)
            }
            get("/spaces/{id}/photos/{productId}") {
                val s = call.session()
                val data = store.photo(s.accountId, call.spaceId(), call.parameters["productId"].orEmpty())
                    ?: throw ApiException(404, "No photo")
                call.respondBytes(data, ContentType.Image.JPEG)
            }
        }
    }
}
