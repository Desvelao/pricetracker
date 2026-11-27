package app.example.pricetracker

import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.ProductMerger
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncRepository
import app.example.pricetracker.protocol.LoginRequest
import app.example.pricetracker.protocol.RegisterRequest
import app.example.pricetracker.protocol.SpaceInfo
import app.example.pricetracker.protocol.SyncChange
import java.io.IOException
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

sealed interface SyncOutcome {
    data class Done(val pushed: Int, val pulled: Int) : SyncOutcome
    data object NotConfigured : SyncOutcome
    /** [retry] is true for network trouble and server errors, false for things only the user can fix. */
    data class Failed(val message: String, val retry: Boolean) : SyncOutcome
}

/**
 * Talks to the server: signs in, picks the space, and runs push-then-pull rounds. The merge rules and the outbox live
 * in [SyncRepository]; this class is the network loop around them. One round at a time ([mutex]).
 */
@Singleton
class SyncEngine @Inject constructor(
    private val repo: SyncRepository,
    private val store: SyncSettingsStore,
    private val photos: PhotoStore,
    private val receiptImages: ReceiptImageStore,
    private val merger: ProductMerger,
    private val time: TimeSource,
) {
    private val mutex = Mutex()

    // ---- account and spaces (used by the Settings screen) ----

    suspend fun signIn(serverUrl: String, username: String, password: String, register: Boolean, inviteCode: String?): List<SpaceInfo> {
        val url = SyncApi.normalise(serverUrl)
        val device = store.deviceId()
        val name = store.current().deviceName.ifBlank { "Android" }
        val anonymous = SyncApi(url, null)
        val auth = if (register) anonymous.register(RegisterRequest(username, password, name, device, inviteCode?.trim()?.ifBlank { null }))
        else anonymous.login(LoginRequest(username, password, name, device))
        store.signedIn(url, auth.token, auth.username)
        return SyncApi(url, auth.token).spaces()
    }

    private suspend fun api(): SyncApi {
        val cfg = store.current()
        if (!cfg.signedIn) throw SyncHttpException(401, "Not signed in")
        return SyncApi(cfg.serverUrl, cfg.token)
    }

    suspend fun spaces(): List<SpaceInfo> = api().spaces()
    suspend fun createSpace(name: String): SpaceInfo = api().createSpace(name)
    suspend fun joinSpace(code: String): SpaceInfo = api().accept(code.trim())
    suspend fun invite(spaceId: String) = api().invite(spaceId)

    /**
     * Makes [space] the one this phone syncs with. This phone keeps one dataset, so it is sent to the space and the
     * space's data is merged in; nothing is deleted on either side.
     */
    suspend fun selectSpace(space: SpaceInfo) {
        mutex.withLock {
            repo.enable()
            store.setSpace(space.id, space.name, space.role)
        }
    }

    /** Signs out of the server and stops queueing changes. Local data stays on the phone. */
    suspend fun signOut() {
        runCatching { api().logout() } // best effort: the token is dropped locally either way
        mutex.withLock {
            repo.disable()
            store.signOut()
        }
    }

    // ---- the sync round ----

    suspend fun syncOnce(): SyncOutcome = mutex.withLock {
        val cfg = store.current()
        val spaceId = cfg.spaceId
        if (!cfg.syncing || spaceId == null) return@withLock SyncOutcome.NotConfigured
        try {
            val api = SyncApi(cfg.serverUrl, cfg.token)
            var pushed = 0
            var rejected = 0
            while (true) {
                val batch = repo.nextBatch(BATCH, cfg.username, cfg.deviceName) ?: break
                if (batch.changes.isNotEmpty()) {
                    val response = api.push(spaceId, batch.changes)
                    pushed += response.accepted
                    rejected += response.rejected.size
                    uploadPhotos(api, spaceId, batch.changes)
                }
                repo.ack(batch.maxSeq)
            }
            var pulled = 0
            var cursor = repo.cursor()
            do {
                var page = api.pull(spaceId, cursor, BATCH)
                // A cursor above the server's newest sequence means the server was restored from an older backup:
                // start over (applying is idempotent, later updatedAt wins) or other devices' changes never arrive.
                val last = page.lastSeq
                if (last != null && cursor > last) {
                    repo.setCursor(0)
                    cursor = 0
                    page = api.pull(spaceId, cursor, BATCH)
                }
                val applied = repo.apply(page.changes.map { it.change })
                // Only after the rows are stored: a crash in between just fetches the page again.
                repo.setCursor(page.cursor)
                downloadPhotos(api, spaceId, applied.photos)
                pulled += applied.applied
                cursor = page.cursor
            } while (page.hasMore)
            // Rows another device added to a duplicate before it heard of a merge move to the kept product (and sync out).
            merger.repointMerged()
            // Remote deletes and merges leave photo files without a row that claims them.
            photos.sweepOrphans(); receiptImages.sweepOrphans()
            // A photo that failed to download (or whose upload came after the row) is not named by any later page,
            // so look for rows that claim a photo this phone does not have, a few per round.
            downloadPhotos(api, spaceId, repo.photoClaims().filter { (id, _) -> !photos.exists(id) }.take(MAX_PHOTO_RETRIES))
            store.markSynced(time.nowMillis(), rejected)
            SyncOutcome.Done(pushed, pulled)
        } catch (e: SyncHttpException) {
            if (e.status == 401) {
                store.tokenRejected()
                SyncOutcome.Failed("Signed out by the server. Sign in again.", retry = false)
            } else {
                store.markFailed(e.message ?: "Server error")
                SyncOutcome.Failed(e.message ?: "Server error", retry = e.status >= 500 || e.status == 408 || e.status == 429)
            }
        } catch (e: IOException) {
            store.markFailed("Cannot reach the server")
            SyncOutcome.Failed("Cannot reach the server", retry = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A page that is not the expected JSON (a captive portal), a database error, a bad photo: record it
            // instead of letting it crash the app or the worker. The text never includes the response body.
            store.markFailed("Unexpected response from the server")
            SyncOutcome.Failed("Unexpected response from the server", retry = true)
        }
    }

    private suspend fun uploadPhotos(api: SyncApi, spaceId: String, changes: List<SyncChange>) {
        val done = store.photosUp()
        val sent = mutableSetOf<String>()
        try {
            for (ch in changes) {
                if (ch.table != "product" || ch.deletedAt != null) continue
                val stamp = (ch.row["photoUpdatedAt"] as? JsonPrimitive)?.longOrNull ?: continue
                val key = "${ch.id}:$stamp"
                if (key in done) continue
                val base64 = photos.readBase64(ch.id) ?: continue
                val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
                try {
                    api.putPhoto(spaceId, ch.id, bytes); sent += key
                } catch (e: SyncHttpException) {
                    // A transient failure must not ack the batch: the row would leave the outbox and the photo
                    // would never be offered again. Only a permanent rejection (a bad photo) is skipped.
                    if (e.status == 401 || e.status >= 500 || e.status == 408 || e.status == 429) throw e
                }
            }
        } finally {
            if (sent.isNotEmpty()) store.addPhotosUp(sent)
        }
    }

    private suspend fun downloadPhotos(api: SyncApi, spaceId: String, wanted: List<Pair<String, Long>>) {
        if (wanted.isEmpty()) return
        val done = store.photosDown()
        val got = mutableSetOf<String>()
        for ((id, stamp) in wanted) {
            val key = "$id:$stamp"
            if (key in done && photos.exists(id)) continue
            val bytes = try { api.photo(spaceId, id) } catch (e: SyncHttpException) { if (e.status == 401) throw e else null } ?: continue
            if (photos.writeBase64(id, android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))) got += key
        }
        if (got.isNotEmpty()) store.addPhotosDown(got)
    }

    private companion object { const val BATCH = 500; const val MAX_PHOTO_RETRIES = 50 }
}
