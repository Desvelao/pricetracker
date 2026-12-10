package app.example.pricetracker.sync

import android.content.Context
import android.os.Build
import androidx.work.WorkManager
import app.example.pricetracker.BuildConfig
import app.example.pricetracker.R
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.AfterTrip
import app.example.pricetracker.data.repo.ProductMerger
import app.example.pricetracker.data.repo.SettingsRepository
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import app.example.pricetracker.data.sync.SyncRepository
import dev.synckit.android.ConnectionMode
import dev.synckit.android.Outbox
import dev.synckit.android.ServerRef
import dev.synckit.android.SyncConnection
import dev.synckit.android.SyncSettingsController
import dev.synckit.android.SyncStatus
import dev.synckit.android.Synckit
import dev.synckit.android.inTransaction
import dev.synckit.gateway.SyncGateway
import dev.synckit.gateway.SyncOutcome
import dev.synckit.protocol.model.AttachmentRef
import dev.synckit.protocol.model.Feed
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Invite
import dev.synckit.protocol.model.Member
import dev.synckit.protocol.model.Role
import dev.synckit.protocol.model.Space
import dev.synckit.protocol.model.SpaceKind
import dev.synckit.protocol.model.StorageUsage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/** A server address the app refuses before asking the server ([resId] is the message). */
class SyncInputException(val resId: Int) : IllegalArgumentException()

/** The app's own check of a server address (synckit then asks the server). Release builds accept https only. */
object ServerAddress {
    fun normalise(input: String, allowHttp: Boolean = BuildConfig.DEBUG): String {
        val text = input.trim().trimEnd('/')
        val uri = runCatching { URI(text) }.getOrNull() ?: throw SyncInputException(R.string.sync_err_address)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && !(scheme == "http" && allowHttp)) throw SyncInputException(R.string.sync_err_https)
        if (uri.host.isNullOrBlank() || uri.userInfo != null || uri.query != null || uri.fragment != null) throw SyncInputException(R.string.sync_err_address)
        return text
    }
}

/**
 * One server this phone is connected to, as the screens show it. [home]: this account's own data (rows in no
 * household) syncs here; at most one connection is home.
 */
data class ServerEntry(
    val id: String,
    val mode: ConnectionMode,
    val url: String?,
    val username: String?,
    val signedIn: Boolean,
    val home: Boolean,
) {
    /** The host part of [url], for labels. */
    val host: String get() = url?.removePrefix("https://")?.removePrefix("http://").orEmpty()
}

/**
 * The app side of sync in the `sync` flavour: starts synckit, keeps the trigger queue drained into synckit's outbox,
 * signs in and out, and does the work after each sync (photos, merged products). Screens use this, never synckit's
 * classes directly, except for reading statuses.
 *
 * Several servers: synckit keeps one connection per server (the default one, plus any added). Each can be an
 * account (households, feeds) or public feeds only. One connection at most is *home*: rows in no household sync
 * there; each other row syncs with the server of its space ([OutboxDrain]).
 */
@Singleton
class SyncController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: AppDatabase,
    private val repo: SyncRepository,
    private val photos: PhotoStore,
    private val merger: ProductMerger,
    private val gateway: Provider<SyncGateway>,
    private val receiptImages: ReceiptImageStore,
    private val settingsRepo: SettingsRepository,
    private val scopeStore: SyncScopeStore,
    private val time: TimeSource,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val kit: Synckit get() = gateway.get() as Synckit
    private val started = MutableStateFlow(false)
    private val afterSyncLock = Mutex()
    private val sdb get() = db.openHelper.writableDatabase

    /** The home connection, if it is signed in with an account. */
    private fun homeConnection(): SyncConnection? =
        SyncMeta.home(sdb)?.let { kit.connection(it) }?.takeIf { it.mode == ConnectionMode.ACCOUNT && it.sessions.session != null }

    private fun accounts(): List<SyncConnection> = kit.connections.filter { it.mode == ConnectionMode.ACCOUNT && it.sessions.session != null }

    private val host = object : SyncHost {
        override val personalSpaceId: String? get() = homeConnection()?.sessions?.session?.personalSpaceId
        override val homeServer: String? get() = homeConnection()?.id
        override val anyAccount: Boolean get() = accounts().isNotEmpty()
        override val deviceName: String = Build.MODEL?.takeIf { it.isNotBlank() }?.take(100) ?: "Android"
        override val scope: SyncScope get() = scopeStore.current
        override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String): AttachmentRef =
            kit.attachments.save(bytes.inputStream(), mimeType, name) // one file store for every connection
        override fun notifyChanged() = kit.notifyChanged("", "")
    }
    val drain = OutboxDrain(db, repo, photos, host, receiptImages)

    /** What this phone syncs (device-local; Settings > Sync). */
    val syncScope: StateFlow<SyncScope> get() = scopeStore.flow

    /** Followed feeds' prices for the app (bound as its RemoteCatalog). */
    val remote = SyncRemoteCatalog()

    private val _listHouseholds = MutableStateFlow<Map<String, String>>(emptyMap())
    /** List id -> household name (see [Spaces.listHouseholds]); refreshed with the space cache and after each sync. */
    val listHouseholds: StateFlow<Map<String, String>> = _listHouseholds

    private val _feedSetup = MutableStateFlow(app.example.pricetracker.domain.FeedSetup.EMPTY)
    /** This account's feeds and rules (for the "in feed" marks on Products); refreshed with the space cache. */
    val feedSetup: StateFlow<app.example.pricetracker.domain.FeedSetup> = _feedSetup

    private fun refreshListHouseholds() { _listHouseholds.value = Spaces.listHouseholds(sdb); _feedSetup.value = Feeds.setup(sdb) }
    private fun refreshRemote() = remote.refresh(sdb, kit.connections.associate { it.id to it.sessions.session?.username })

    private val _syncing = MutableStateFlow(false)
    /** True while a sync this app asked for (pull to refresh, app start) or a background one is running. */
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    /** Syncs in the background (pull to refresh, the app coming to the foreground). Ignored with nothing connected. */
    fun requestSync() {
        if (kit.connections.none { it.isActive } || _syncing.value) return
        scope.launch {
            _syncing.value = true
            try { runCatching { syncNow() } } finally { _syncing.value = false }
        }
    }

    private val _signedIn = MutableStateFlow(false)
    /** True while signed in to at least one server with an account. */
    val signedIn: StateFlow<Boolean> = _signedIn.asStateFlow()

    private val _servers = MutableStateFlow<List<ServerEntry>>(emptyList())
    /** Every connection, the default one first. */
    val servers: StateFlow<List<ServerEntry>> = _servers.asStateFlow()

    /** The default connection's status (last sync, errors, "update the app"). Only valid after [start]. */
    val status: StateFlow<SyncStatus> get() = kit.settings.status
    fun statusOf(serverId: String): StateFlow<SyncStatus> = settings(serverId).status
    val username: String? get() = kit.settings.session?.username
    val serverUrl: String? get() = kit.settings.serverUrl ?: kit.settings.session?.serverUrl

    private fun settings(serverId: String): SyncSettingsController = (kit.connection(serverId) ?: kit.default).settings

    /** The connection of a cached space; unknown spaces are the home's (or the default one's). */
    private fun settingsForSpace(spaceId: String): SyncSettingsController =
        settings(Spaces.serverOf(sdb, spaceId) ?: homeConnection()?.id ?: ServerRef.DEFAULT_ID)

    /** Called from the Application: tables, one-time cleanup of the old sync client, then synckit and the drain. */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started.value) return
        started.value = true
        scope.launch {
            withContext(Dispatchers.IO) {
                val sdb = db.openHelper.writableDatabase
                SyncMeta.create(sdb)
                if (!SyncMeta.flag(sdb, CLEANUP_V1)) {
                    cleanUpOldClient()
                    repo.clearQueue()
                    SyncMeta.setFlag(sdb, CLEANUP_V1)
                }
                scopeStore.current // loaded now that pt_state exists
            }
            repo.enable()
            repo.seedClock()
            refreshServers() // creates synckit (Synckit.init) once its tables exist
            if (_signedIn.value) {
                withContext(Dispatchers.IO) { refreshRemote(); refreshListHouseholds() }
                drain.backfill(); drain.drain()
                runCatching { refreshSpaces() }
            }
            launch {
                // A local edit queues a row: hand it to synckit shortly after (a burst of ticks becomes one drain).
                repo.observePending().filter { it > 0 }.debounce(DRAIN_DELAY_MS).collect { runCatching { drain.drain() } }
            }
            launch { kit.connectionsFlow.collect { conns -> conns.forEach { watch(it) }; refreshServers() } }
            launch {
                // A change of a shared setting (currency, stale days, default after-trip) goes to the home server.
                settingsRepo.settings.map(SharedSettings::of).distinctUntilChanged().collect { runCatching { pushPrefs(it) } }
            }
        }
    }

    private val watched = ConcurrentHashMap.newKeySet<String>()

    /** Follows one connection's status: sign-in changes, background syncs (shown as syncing), work after each sync. */
    private fun watch(c: SyncConnection) {
        if (!watched.add(c.id)) return
        val st = c.settings.status
        scope.launch { st.map { it.signedIn }.distinctUntilChanged().collect { refreshServers() } }
        scope.launch { st.map { it.running }.distinctUntilChanged().collect { if (!it || !_syncing.value) _syncing.value = it } }
        scope.launch { st.mapNotNull { it.lastSyncAt }.distinctUntilChanged().collect { runCatching { afterSync() } } }
    }

    private fun refreshServers() {
        val home = runCatching { SyncMeta.home(sdb) }.getOrNull()
        _servers.value = kit.connections.map { c ->
            ServerEntry(
                c.id, c.mode, c.sessions.session?.serverUrl ?: c.sessions.serverUrl, c.sessions.session?.username,
                c.sessions.session != null, c.id == home && c.mode == ConnectionMode.ACCOUNT,
            )
        }
        _signedIn.value = accounts().isNotEmpty()
    }

    /**
     * Signs in (or creates the account) on [server]. [connectionId] null: the default connection when it is free, else
     * a new one. The home connection then sends everything this phone has; others only sync their households and feeds.
     * Returns the connection id.
     */
    suspend fun signIn(
        server: String, username: String, password: String, register: Boolean, inviteCode: String?, connectionId: String? = null,
    ): String {
        val url = ServerAddress.normalise(server)
        val c = when {
            connectionId != null -> kit.connection(connectionId) ?: kit.default
            kit.default.sessions.session == null -> kit.default
            else -> kit.addConnection(ConnectionMode.ACCOUNT)
        }
        val fresh = c.id != ServerRef.DEFAULT_ID && c.sessions.session == null && c.sessions.serverUrl == null
        try {
            c.settings.setServer(url)
            if (register) c.settings.register(username.trim(), password, host.deviceName, inviteCode?.trim()?.takeIf { it.isNotEmpty() })
            else c.settings.login(username.trim(), password, host.deviceName)
        } catch (e: Exception) {
            if (fresh) runCatching { kit.removeConnection(c.id) }
            throw e
        }
        refreshServers()
        runCatching { refreshSpaces(c) }
        if (c.id == homeConnection()?.id) drain.backfill()
        drain.drain()
        syncNow()
        return c.id
    }

    /** Adds a server without an account: only its public feeds, followed from the feeds screen. Returns the connection id. */
    suspend fun addPublicServer(server: String): String {
        val url = ServerAddress.normalise(server)
        val c = kit.addConnection(ConnectionMode.PUBLIC)
        try {
            c.settings.setServer(url)
        } catch (e: Exception) {
            runCatching { kit.removeConnection(c.id) }
            throw e
        }
        refreshServers()
        return c.id
    }

    /**
     * Signs out of one server (the default connection when [serverId] is null; another connection is removed). Local data
     * stays, but the phone forgets what it knew about that server (spaces, versions, pending changes, feed copies), so a
     * later sign-in sends everything again as that account's.
     */
    suspend fun signOut(serverId: String? = null) {
        val id = serverId ?: ServerRef.DEFAULT_ID
        val c = kit.connection(id) ?: return
        val wasHome = withContext(Dispatchers.IO) { SyncMeta.home(sdb) } == id
        if (id == ServerRef.DEFAULT_ID) c.settings.logout() else kit.removeConnection(id)
        withContext(Dispatchers.IO) {
            sdb.inTransaction {
                Outbox.pending(this, Int.MAX_VALUE, id).forEach { Outbox.drop(this, it.type, it.id, id) }
                // A followed public feed's copies go with it (synckit removed them through the adapters already).
                execSQL("DELETE FROM pt_feed_record WHERE server_id = ?", arrayOf(id))
                SyncMeta.forgetServer(this, id)
                if (wasHome) { Feeds.forgetOwn(this); Prefs.forget(this) }
                if (id != ServerRef.DEFAULT_ID) execSQL("DELETE FROM pt_server WHERE server_id = ?", arrayOf(id))
            }
        }
        if (accounts().isEmpty()) repo.clearQueue()
        withContext(Dispatchers.IO) { refreshRemote(); refreshListHouseholds() }
        refreshServers()
    }

    /**
     * Makes [serverId] home (null: none). The old home keeps its copy of this account's own data but the phone stops
     * syncing it there (as after a sign-out); the new home gets everything, as on a first sign-in. Households stay on
     * their own servers.
     */
    suspend fun setHome(serverId: String?) {
        val old = withContext(Dispatchers.IO) { SyncMeta.home(sdb) }
        if (old == serverId) return
        val oldPersonal = old?.let { kit.connection(it)?.sessions?.session?.personalSpaceId }
        withContext(Dispatchers.IO) {
            sdb.inTransaction {
                if (old != null) {
                    if (oldPersonal != null) {
                        Outbox.pending(this, Int.MAX_VALUE, old).filter { it.spaceId == oldPersonal }.forEach { Outbox.drop(this, it.type, it.id, old) }
                        execSQL(
                            "DELETE FROM pt_photo_pending WHERE server_id = ? AND product_id IN (SELECT id FROM pt_sync_meta WHERE type = 'product' AND server_id = ? AND space_id = ?)",
                            arrayOf(old, old, oldPersonal),
                        )
                        execSQL(
                            "DELETE FROM pt_receipt_pending WHERE server_id = ? AND purchase_id IN (SELECT id FROM pt_sync_meta WHERE type = 'purchase' AND server_id = ? AND space_id = ?)",
                            arrayOf(old, old, oldPersonal),
                        )
                        execSQL("DELETE FROM pt_sync_meta WHERE server_id = ? AND space_id = ?", arrayOf(old, oldPersonal))
                    }
                    // Feed rules and this account's feed belong to the home account.
                    execSQL("DELETE FROM pt_feed_rule WHERE server_id = ?", arrayOf(old))
                    Feeds.forgetOwn(this)
                }
                Prefs.forget(this) // the new home's account has its own settings (or gets this phone's)
                SyncMeta.setHome(this, serverId)
            }
        }
        refreshServers()
        drain.backfill()
        drain.drain()
        syncNow()
    }

    suspend fun syncNow(): SyncOutcome {
        runCatching { refreshSpaces() }
        runCatching { drain.drain() }
        return kit.syncNow().also { runCatching { afterSync() } }
    }

    /** Storage an account uses on its server (its data, its households' data, photos) and its quota. */
    suspend fun usage(serverId: String = ServerRef.DEFAULT_ID): StorageUsage = settings(serverId).usage()

    // ---- spaces ---------------------------------------------------------------------------------------------

    /** Reloads every account's space cache (which spaces are feeds) from its server. Returns them all. */
    suspend fun refreshSpaces(): List<Space> = accounts().flatMap { c -> runCatching { refreshSpaces(c) }.getOrDefault(emptyList()) }

    private suspend fun refreshSpaces(c: SyncConnection): List<Space> {
        val spaces = c.settings.spaces()
        withContext(Dispatchers.IO) { sdb.inTransaction { Spaces.refresh(this, spaces, c.sessions.session?.username, c.id) }; refreshListHouseholds() }
        return spaces
    }

    /** Households: shared spaces that are not feeds, on every account. */
    suspend fun households(): List<Space> {
        val all = refreshSpaces()
        val feeds = withContext(Dispatchers.IO) { all.filter { Spaces.isFeed(sdb, it.id) }.map { it.id }.toSet() }
        return all.filter { it.kind == SpaceKind.SHARED && it.id !in feeds }
    }

    /** The server a cached space is on, for labels (empty when unknown). */
    fun serverHost(spaceId: String): String {
        val id = Spaces.serverOf(sdb, spaceId) ?: return ""
        return _servers.value.firstOrNull { it.id == id }?.host.orEmpty()
    }

    /** Accounts this phone is signed in to (where a household can be created or joined). */
    fun accountServers(): List<ServerEntry> = _servers.value.filter { it.mode == ConnectionMode.ACCOUNT && it.signedIn }

    private fun defaultAccount(): String = homeConnection()?.id ?: accounts().firstOrNull()?.id ?: ServerRef.DEFAULT_ID

    suspend fun createHousehold(name: String, serverId: String = defaultAccount()): Space =
        settings(serverId).createSpace(name.trim()).also { refreshSpaces() }
    suspend fun join(code: String, serverId: String = defaultAccount()): Space =
        settings(serverId).join(code.trim()).also { refreshSpaces(); syncNow() }
    suspend fun leave(spaceId: String) { settingsForSpace(spaceId).leave(spaceId); syncNow(); refreshSpaces() }
    suspend fun members(spaceId: String): List<Member> = settingsForSpace(spaceId).members(spaceId)
    suspend fun addMember(spaceId: String, username: String, role: Role = Role.EDITOR): Member = settingsForSpace(spaceId).addMember(spaceId, username.trim(), role)
    suspend fun removeMember(spaceId: String, userId: String) = settingsForSpace(spaceId).removeMember(spaceId, userId)
    suspend fun invite(spaceId: String): Invite = settingsForSpace(spaceId).invite(spaceId)

    /** Moves every record of the home personal space (as of the last sync) into [spaceId]. Returns how many. */
    suspend fun moveEverything(spaceId: String): Int = moveRoots(spaceId) { personal -> Sharing.personalRecords(sdb, personal) }

    /** Moves a list (with its items, their products, those products' prices and stores...) into [spaceId]. */
    suspend fun shareList(listId: String, spaceId: String): Int = moveRoots(spaceId) { listOf("list" to listId) }

    private suspend fun moveRoots(spaceId: String, roots: (personal: String) -> List<Pair<String, String>>): Int {
        val home = homeConnection() ?: return 0
        val personal = home.sessions.session?.personalSpaceId ?: return 0
        val target = withContext(Dispatchers.IO) { Spaces.serverOf(sdb, spaceId) } ?: home.id
        // Everything must have been handed to synckit first, so every row has its space on file.
        drain.backfill(); drain.drain()
        val moved = withContext(Dispatchers.IO) {
            // A paused kind of data stays where it is (it is not sent while paused).
            val scope = scopeStore.current
            val all = Sharing.closure(sdb, roots(personal)).filter { (type, _) -> scope.syncs(type) }
            Sharing.move(sdb, all, personal, spaceId, home.id, target)
        }
        drain.drain() // rows moved to another server were queued again: send them whole
        syncNow()
        return moved
    }

    // ---- feeds ----------------------------------------------------------------------------------------------

    /** This account's feeds (on the home server): shared spaces it owns that it made as feeds, or that have rules. */
    suspend fun myFeeds(): List<Space> {
        val home = homeConnection() ?: return emptyList()
        val ids = withContext(Dispatchers.IO) { Feeds.ownIds(sdb) }
        val me = home.sessions.session?.username
        return refreshSpaces(home).filter { it.id in ids && it.owner == me && it.kind == SpaceKind.SHARED }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun myFeed(id: String): Space? = myFeeds().firstOrNull { it.id == id }

    /** Creates an (unpublished, empty) feed named [name] on the home server. */
    suspend fun createFeed(name: String): Space? {
        val home = homeConnection() ?: return null
        val feed = home.settings.createSpace(name.trim())
        withContext(Dispatchers.IO) { Feeds.addOwn(sdb, feed.id) } // before the next refresh: it must not look like a household
        refreshSpaces()
        return feed
    }

    suspend fun renameFeed(feedId: String, name: String) {
        homeConnection()?.settings?.renameSpace(feedId, name.trim()) ?: return
        refreshSpaces()
    }

    /** Publishes feed [feedId] with [visibility]; NONE stops sharing but keeps its rules (the server drops the copies). */
    suspend fun publish(feedId: String, visibility: FeedVisibility): Space? {
        val home = homeConnection() ?: return null
        val published = home.settings.publishFeed(feedId, visibility)
        refreshSpaces()
        syncNow()
        return published
    }

    /**
     * Deletes a shared space this account owns, with all its records: a household (its data leaves every member's
     * phone, this one too) or this account's feed (followers lose it; its rules are switched off by the server).
     */
    suspend fun deleteSpace(spaceId: String) {
        settingsForSpace(spaceId).deleteSpace(spaceId)
        withContext(Dispatchers.IO) { Feeds.removeOwn(sdb, spaceId) }
        syncNow()
        refreshSpaces()
    }

    suspend fun rules(): List<FeedRule> = withContext(Dispatchers.IO) { FeedRules.all(sdb) }

    /** Turns one rule of feed [feedId] on or off: `all`, or a store or product [targetId]. */
    suspend fun setRule(feedId: String, kind: String, targetId: String?, on: Boolean) = setRules(feedId, kind, listOf(targetId), on)

    /** Turns the rules of one [kind] for every id of [targetIds] on or off in one go (bulk "add to feed"). */
    suspend fun setRules(feedId: String, kind: String, targetIds: List<String?>, on: Boolean) {
        if (myFeed(feedId) == null) return
        val current = rules().filter { it.feedSpaceId == feedId && it.kind == kind }
        for (target in targetIds.distinct()) {
            val existing = current.filter { it.targetId == target }
            if (on && existing.isEmpty()) writeRule(FeedRule(java.util.UUID.randomUUID().toString(), feedId, kind, target), deleted = false)
            if (!on) existing.forEach { writeRule(it, deleted = true) }
        }
        refreshSpaces()
        kit.notifyChanged("feed_rule", "")
    }

    private suspend fun writeRule(rule: FeedRule, deleted: Boolean) {
        val home = homeConnection() ?: return
        val personal = home.sessions.session?.personalSpaceId ?: return
        withContext(Dispatchers.IO) {
            sdb.inTransaction {
                val meta = FeedRules.meta(this, rule.id)
                FeedRules.write(this, rule, deleted, null, personal, home.id)
                Outbox.record(
                    this, "feed_rule", rule.id, personal, FeedRuleAdapter.payload(rule, System.currentTimeMillis(), deleted), meta?.first ?: 0,
                    server = home.id,
                )
            }
        }
    }

    /** Which connection each listed feed came from (feed ids are UUIDs, unique across servers). */
    private val feedServers = ConcurrentHashMap<String, String>()

    /** The server a listed feed is on, for labels. */
    fun feedHost(spaceId: String): String = feedServers[spaceId]?.let { id -> _servers.value.firstOrNull { it.id == id }?.host }.orEmpty()

    /** Feeds this phone can follow (published by others), from every connection: accounts and public servers. */
    suspend fun availableFeeds(): List<Feed> {
        val out = mutableListOf<Feed>()
        for (c in kit.connections) {
            val active = c.sessions.session != null || (c.mode == ConnectionMode.PUBLIC && c.sessions.serverUrl != null)
            if (!active) continue
            val me = c.sessions.session?.username
            val list = runCatching { c.settings.feeds() }.getOrDefault(emptyList()).filter { it.owner != me }
            list.forEach { feedServers[it.spaceId] = c.id }
            out += list
        }
        return out
    }

    /** Whether a feed is followed by a public connection (without an account). */
    fun followsPublicly(spaceId: String): Boolean =
        kit.connections.any { it.mode == ConnectionMode.PUBLIC && spaceId in it.settings.followedPublic() }

    suspend fun follow(feed: Feed) {
        val c = feedServers[feed.spaceId]?.let { kit.connection(it) } ?: kit.default
        val space = Space(id = feed.spaceId, kind = SpaceKind.SHARED, name = feed.name, feedVisibility = feed.visibility, owner = feed.owner, subscribed = true)
        withContext(Dispatchers.IO) { Spaces.markFeed(sdb, space, c.id) }
        if (c.mode == ConnectionMode.PUBLIC) c.settings.followPublic(feed.spaceId) else c.settings.follow(feed.spaceId)
        syncNow()
    }

    suspend fun unfollow(spaceId: String) {
        val id = withContext(Dispatchers.IO) { Spaces.serverOf(sdb, spaceId) } ?: feedServers[spaceId]
        val c = id?.let { kit.connection(it) } ?: kit.default
        if (c.mode == ConnectionMode.PUBLIC) {
            c.settings.unfollowPublic(spaceId)
            withContext(Dispatchers.IO) { Spaces.forget(sdb, spaceId) }
        } else {
            c.settings.unfollow(spaceId)
        }
        syncNow()
        refreshSpaces()
        withContext(Dispatchers.IO) { refreshRemote() }
    }

    /** The Wi-Fi-only setting is one for the phone: every connection follows it. */
    fun setPhotosOnWifiOnly(value: Boolean) = kit.connections.forEach { it.settings.setAttachmentsUnmeteredOnly(value) }
    val photosOnWifiOnly: Boolean get() = kit.sessions.attachmentsUnmeteredOnly

    /**
     * Turns one kind of data on or off for this phone ([SyncScope]). Off pauses it: nothing is sent, and what other
     * phones send is parked ([Paused]); the server keeps what it had. On catches up both ways: the parked records are
     * applied (fields edited here meanwhile kept), then the whole table is queued, so the drain sends what changed here.
     */
    suspend fun setSyncGroup(group: SyncGroup, on: Boolean) {
        val changed = scopeStore.set(time, group, on)
        if (_signedIn.value && changed) runCatching { syncNow() }
    }

    /** Sends the shared settings that changed (see [Prefs]) to the home server, once its first sync is done. */
    private suspend fun pushPrefs(current: SharedSettings) {
        val home = homeConnection() ?: return
        val session = home.sessions.session ?: return
        val queued = withContext(Dispatchers.IO) {
            Prefs.recordLocal(sdb, Prefs.idFor(session.userId), session.personalSpaceId, home.id, current, System.currentTimeMillis())
        }
        if (queued) kit.notifyChanged(Prefs.TYPE, "")
    }

    /** Applies the settings pulled from the home server, then marks it ready to receive this phone's changes. */
    private suspend fun syncPrefs() {
        val home = homeConnection() ?: return
        if (home.settings.status.value.lastSyncAt == null) return
        val remote = withContext(Dispatchers.IO) { Prefs.takeRemote(sdb) }
        if (remote != null) {
            try {
                (remote["currency"] as? JsonPrimitive)?.content?.let { settingsRepo.setCurrency(it) }
                (remote["staleDays"] as? JsonPrimitive)?.content?.toIntOrNull()?.let { settingsRepo.setStaleDays(it) }
                (remote["defaultAfterTrip"] as? JsonPrimitive)?.content?.let { settingsRepo.setDefaultAfterTrip(AfterTrip.of(it)) }
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { Prefs.keepRemote(sdb, remote) }
                throw e
            }
        }
        withContext(Dispatchers.IO) { SyncMeta.setFlag(sdb, Prefs.READY) }
        pushPrefs(SharedSettings.of(settingsRepo.settings.first()))
    }

    /** After a sync: fetch receipt photos (when on), drop files nobody claims. */
    private suspend fun syncReceipts() {
        if (scopeStore.current.receiptPhotos) {
            val pending = withContext(Dispatchers.IO) {
                sdb.query("SELECT purchase_id, sha256, size, mime_type, server_id FROM pt_receipt_pending").use { c ->
                    buildList {
                        while (c.moveToNext()) add(Triple(c.getString(0), AttachmentRef(c.getString(1), TableAdapter.RECEIPT, if (c.isNull(2)) null else c.getLong(2), c.getString(3)), c.getString(4)))
                    }
                }
            }
            for ((purchaseId, ref, serverId) in pending) {
                val ok = runCatching {
                    val file = (kit.connection(serverId) ?: kit.default).attachments.file(ref)
                    receiptImages.writeDownloaded(purchaseId, withContext(Dispatchers.IO) { file.readBytes() })
                }.getOrDefault(false)
                if (ok) withContext(Dispatchers.IO) {
                    sdb.inTransaction {
                        // The stamp and the bookkeeping move together, so the photo is neither queued nor sent back.
                        val stamp = System.currentTimeMillis()
                        SyncMeta.applying(this) {
                            execSQL("UPDATE purchase SET photoUpdatedAt = ? WHERE id = ? AND deletedAt IS NULL", arrayOf<Any?>(stamp, purchaseId))
                        }
                        execSQL("UPDATE pt_sync_meta SET photo_stamp = ? WHERE type = 'purchase' AND id = ?", arrayOf<Any?>(stamp, purchaseId))
                        execSQL("DELETE FROM pt_receipt_pending WHERE purchase_id = ? AND sha256 = ?", arrayOf(purchaseId, ref.sha256))
                    }
                }
            }
        }
        receiptImages.sweepOrphans()
    }

    /**
     * After a sync: fetch new product photos (while they sync), drop photo files nobody claims, move rows of merged-away
     * products, fetch receipt photos (while they sync), apply the shared settings.
     */
    suspend fun afterSync() = afterSyncLock.withLock {
        withContext(Dispatchers.IO) { refreshRemote(); refreshListHouseholds() }
        // Product photos wait in pt_photo_pending while their sync is off.
        val pending = if (!scopeStore.current.productPhotos) emptyList() else withContext(Dispatchers.IO) {
            db.openHelper.writableDatabase.query("SELECT product_id, sha256, size, mime_type, server_id FROM pt_photo_pending").use { c ->
                buildList {
                    while (c.moveToNext()) add(Triple(c.getString(0), AttachmentRef(c.getString(1), TableAdapter.PHOTO, if (c.isNull(2)) null else c.getLong(2), c.getString(3)), c.getString(4)))
                }
            }
        }
        for ((productId, ref, serverId) in pending) {
            val ok = runCatching {
                // Downloaded from the server the product syncs with.
                val file = (kit.connection(serverId) ?: kit.default).attachments.file(ref)
                photos.writeBytes(productId, withContext(Dispatchers.IO) { file.readBytes() })
            }.getOrDefault(false)
            if (ok) withContext(Dispatchers.IO) {
                db.openHelper.writableDatabase.execSQL("DELETE FROM pt_photo_pending WHERE product_id = ? AND sha256 = ?", arrayOf(productId, ref.sha256))
            }
        }
        merger.repointMerged()
        photos.sweepOrphans()
        runCatching { syncReceipts() }
        runCatching { syncPrefs() }
    }

    /** The `/v1` client kept its account in a DataStore and scheduled its own workers; both are gone now. */
    private fun cleanUpOldClient() {
        File(context.filesDir, "datastore/sync.preferences_pb").delete()
        val work = WorkManager.getInstance(context)
        listOf("sync-periodic", "sync-on-start", "sync-after-edit").forEach(work::cancelUniqueWork)
    }

    private companion object {
        const val CLEANUP_V1 = "cleanup_v1_client"
        const val DRAIN_DELAY_MS = 2_000L
    }
}
