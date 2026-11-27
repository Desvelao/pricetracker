package app.example.pricetracker

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Everything the sync client remembers. The token is a bearer secret kept in app-private storage (not in backups). */
data class SyncConfig(
    val serverUrl: String = "",
    val token: String? = null,
    val username: String = "",
    val deviceId: String = "",
    val deviceName: String = "",
    val spaceId: String? = null,
    val spaceName: String? = null,
    val spaceRole: String? = null,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    /** Rows the server refused in the last sync (invalid), so the user can be told something was not shared. */
    val lastRejected: Int = 0,
) {
    val signedIn: Boolean get() = token != null && serverUrl.isNotBlank()
    val syncing: Boolean get() = signedIn && spaceId != null
}

private val Context.syncStore: DataStore<Preferences> by preferencesDataStore("sync")

@Singleton
class SyncSettingsStore @Inject constructor(@ApplicationContext private val context: Context) {
    private object K {
        val serverUrl = stringPreferencesKey("server_url")
        val token = stringPreferencesKey("token")
        val username = stringPreferencesKey("username")
        val deviceId = stringPreferencesKey("device_id")
        val deviceName = stringPreferencesKey("device_name")
        val spaceId = stringPreferencesKey("space_id")
        val spaceName = stringPreferencesKey("space_name")
        val spaceRole = stringPreferencesKey("space_role")
        val lastSync = longPreferencesKey("last_sync")
        val lastError = stringPreferencesKey("last_error")
        val lastRejected = intPreferencesKey("last_rejected")
        val photosUp = stringSetPreferencesKey("photos_up")
        val photosDown = stringSetPreferencesKey("photos_down")
    }

    val config: Flow<SyncConfig> = context.syncStore.data.map { p ->
        SyncConfig(
            serverUrl = p[K.serverUrl].orEmpty(), token = p[K.token], username = p[K.username].orEmpty(),
            deviceId = p[K.deviceId].orEmpty(), deviceName = p[K.deviceName] ?: Build.MODEL.orEmpty(),
            spaceId = p[K.spaceId], spaceName = p[K.spaceName], spaceRole = p[K.spaceRole],
            lastSyncAt = p[K.lastSync], lastError = p[K.lastError], lastRejected = p[K.lastRejected] ?: 0,
        )
    }

    suspend fun current(): SyncConfig = config.first()

    /** A stable id for this installation, created the first time it is needed. */
    suspend fun deviceId(): String {
        var id = ""
        context.syncStore.edit { p ->
            id = p[K.deviceId] ?: UUID.randomUUID().toString().also { p[K.deviceId] = it }
        }
        return id
    }

    suspend fun signedIn(serverUrl: String, token: String, username: String) = context.syncStore.edit {
        it[K.serverUrl] = serverUrl; it[K.token] = token; it[K.username] = username
        it.remove(K.lastError)
    }

    suspend fun setSpace(id: String, name: String, role: String) = context.syncStore.edit {
        it[K.spaceId] = id; it[K.spaceName] = name; it[K.spaceRole] = role
        // A different space needs every photo sent and fetched again.
        it.remove(K.photosUp); it.remove(K.photosDown)
    }

    suspend fun signOut() = context.syncStore.edit {
        it.remove(K.token); it.remove(K.spaceId); it.remove(K.spaceName); it.remove(K.spaceRole)
        it.remove(K.lastError); it.remove(K.photosUp); it.remove(K.photosDown)
    }

    /** The server no longer accepts the token: keep the server and user so signing in again is quick. */
    suspend fun tokenRejected() = context.syncStore.edit {
        it.remove(K.token)
        it[K.lastError] = "Signed out by the server. Sign in again."
    }

    suspend fun markSynced(millis: Long, rejected: Int) = context.syncStore.edit {
        it[K.lastSync] = millis; it.remove(K.lastError); it[K.lastRejected] = rejected
    }

    suspend fun markFailed(message: String) = context.syncStore.edit { it[K.lastError] = message }

    suspend fun photosUp(): Set<String> = context.syncStore.data.first()[K.photosUp].orEmpty()
    suspend fun photosDown(): Set<String> = context.syncStore.data.first()[K.photosDown].orEmpty()
    suspend fun addPhotosUp(keys: Set<String>) = context.syncStore.edit { it[K.photosUp] = it[K.photosUp].orEmpty() + keys }
    suspend fun addPhotosDown(keys: Set<String>) = context.syncStore.edit { it[K.photosDown] = it[K.photosDown].orEmpty() + keys }
}
