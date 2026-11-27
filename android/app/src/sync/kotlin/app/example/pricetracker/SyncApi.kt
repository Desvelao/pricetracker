package app.example.pricetracker

import app.example.pricetracker.protocol.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** The server answered with an error. [status] 401 means the token is no longer valid. */
/** A bad input the user can fix; [resId] is shown in the app language. */
class SyncInputException(@androidx.annotation.StringRes val resId: Int) : IllegalArgumentException("invalid server address")

class SyncHttpException(val status: Int, message: String) : IOException(message)

/** Plain HttpURLConnection client for the sync server (no HTTP library, so no extra dependency). */
class SyncApi(baseUrl: String, private val token: String?) {
    private val base = normalise(baseUrl)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private suspend fun <T> request(
        method: String, path: String, body: ByteArray? = null, contentType: String = "application/json",
        read: (ByteArray) -> T,
    ): T = withContext(Dispatchers.IO) {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false // a redirect could carry the token to another host
            conn.setRequestProperty("Accept", "application/json")
            token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType)
                // No streaming mode: with it HttpURLConnection throws on a 401 instead of returning the status.
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { readLimited(it) } ?: ByteArray(0)
            if (status !in 200..299) {
                val message = runCatching { json.decodeFromString(ErrorResponse.serializer(), String(bytes)).error }.getOrNull()
                throw SyncHttpException(status, message ?: "Server error ($status)")
            }
            read(bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(stream: java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_RESPONSE) throw IOException("Response too large")
        }
        return out.toByteArray()
    }

    private suspend fun <T, R> call(method: String, path: String, bodySer: KSerializer<T>?, body: T?, respSer: KSerializer<R>): R =
        request(method, path, if (bodySer != null && body != null) json.encodeToString(bodySer, body).toByteArray() else null) {
            json.decodeFromString(respSer, String(it))
        }

    suspend fun register(r: RegisterRequest) = call("POST", "/v1/auth/register", RegisterRequest.serializer(), r, AuthResponse.serializer())
    suspend fun login(r: LoginRequest) = call("POST", "/v1/auth/login", LoginRequest.serializer(), r, AuthResponse.serializer())
    suspend fun logout() = request("POST", "/v1/auth/logout") { }
    suspend fun spaces(): List<SpaceInfo> = call("GET", "/v1/spaces", null, null as Unit?, SpacesResponse.serializer()).spaces
    suspend fun createSpace(name: String) = call("POST", "/v1/spaces", CreateSpaceRequest.serializer(), CreateSpaceRequest(name), SpaceInfo.serializer())
    suspend fun invite(spaceId: String) = call("POST", "/v1/spaces/$spaceId/invites", null, null as Unit?, InviteResponse.serializer())
    suspend fun accept(code: String) = call("POST", "/v1/invites/accept", AcceptInviteRequest.serializer(), AcceptInviteRequest(code), SpaceInfo.serializer())
    suspend fun push(spaceId: String, changes: List<SyncChange>) =
        call("POST", "/v1/spaces/$spaceId/push", PushRequest.serializer(), PushRequest(changes), PushResponse.serializer())
    suspend fun pull(spaceId: String, after: Long, limit: Int) =
        call("GET", "/v1/spaces/$spaceId/pull?after=$after&limit=$limit", null, null as Unit?, PullResponse.serializer())
    suspend fun putPhoto(spaceId: String, productId: String, jpeg: ByteArray) =
        request("PUT", "/v1/spaces/$spaceId/photos/$productId", jpeg, "image/jpeg") { }
    /** Null when the server has no photo for the product. */
    suspend fun photo(spaceId: String, productId: String): ByteArray? = try {
        request("GET", "/v1/spaces/$spaceId/photos/$productId") { it }
    } catch (e: SyncHttpException) { if (e.status == 404) null else throw e }

    companion object {
        private const val MAX_RESPONSE = 8 * 1024 * 1024

        /**
         * Accepts https URLs (and http only in debug builds, whose network config allows just the emulator host). The
         * address must be a bare server address: no user info, query or fragment.
         */
        fun normalise(input: String): String {
            val text = input.trim().trimEnd('/')
            val uri = runCatching { URI(text) }.getOrNull() ?: throw SyncInputException(R.string.sync_err_address)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "https" && !(scheme == "http" && BuildConfig.DEBUG)) throw SyncInputException(R.string.sync_err_https)
            if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.query != null || uri.fragment != null) throw SyncInputException(R.string.sync_err_address)
            return text
        }
    }
}
