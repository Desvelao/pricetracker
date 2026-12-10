package app.example.pricetracker

import kotlinx.coroutines.flow.Flow

/**
 * What the rest of the app needs to know about sync, so the same screens work in both flavours. The `offline` flavour
 * binds [active] to "never" and has no network code at all; the `sync` flavour binds it to "signed in to a space".
 * Each flavour also provides, in its own source set (src/offline, src/sync): `SyncBootstrap` (started from the
 * Application), `SyncSettingsSection(onNavigate)` (Settings UI), `ShareListAction(listId)` (list detail top bar),
 * `NavGraphBuilder.syncRoutes(nav)` (its screens) and a [RemoteCatalog] binding (followed feeds' prices; empty offline).
 */
interface SyncGate {
    /** True while this phone is syncing with a server (Replace-import is unavailable then: see SettingsScreen). */
    val active: Flow<Boolean>

    /** True while a sync is running (pull to refresh shows it). Always false offline. */
    val syncing: Flow<Boolean>

    /** Syncs now (pull to refresh). Does nothing offline or signed out. */
    fun requestSync()

    /** List id -> name of the household it is shared in (lists in the personal space are absent). Empty offline. */
    val listHouseholds: Flow<Map<String, String>>

    /** This account's own price feeds and rules (which products are shared in which feed). Empty offline. */
    val feedSetup: Flow<app.example.pricetracker.domain.FeedSetup>

    /** Adds products to one of this account's feeds, or removes them (product rules). Does nothing offline. */
    suspend fun setProductsInFeed(feedId: String, productIds: Collection<String>, on: Boolean)
}

/** The sync flavour's price feeds screen (follow and publish feeds); the Products tab links to it. */
const val FEEDS_ROUTE = "sync/feeds"

/** The sync flavour's screen of one feed of this account (its rules and products). */
fun feedRoute(id: String) = "sync/feed/$id"
