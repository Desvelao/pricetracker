package app.example.pricetracker

import kotlinx.coroutines.flow.Flow

/**
 * What the rest of the app needs to know about sync, so the same screens work in both flavours. The `offline` flavour
 * binds [active] to "never" and has no network code at all; the `sync` flavour binds it to "signed in to a space".
 * Each flavour also provides `SyncBootstrap` (started from the Application) and `SyncSettingsSection` (Settings UI)
 * in its own source set (src/offline, src/sync).
 */
interface SyncGate {
    /** True while this phone is syncing with a server (Replace-import is unavailable then: see SettingsScreen). */
    val active: Flow<Boolean>
}
