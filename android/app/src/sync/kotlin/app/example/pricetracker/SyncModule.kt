package app.example.pricetracker

import android.app.Application
import android.content.Context
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.sync.SyncController
import app.example.pricetracker.sync.SyncScopeStore
import app.example.pricetracker.sync.TableAdapter
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.synckit.android.Synckit
import dev.synckit.android.SynckitConfig
import dev.synckit.gateway.SyncGateway
import javax.inject.Singleton

/** The sync flavour: synckit, created once per process (its background workers need the instance). */
@Module
@InstallIn(SingletonComponent::class)
object SyncModule {
    /** Same as the server's `schemaVersion` (docs/synckit-app.md). */
    private const val APP_SCHEMA = 1

    @Provides @Singleton
    fun gateway(@ApplicationContext context: Context, db: AppDatabase, time: TimeSource, scope: SyncScopeStore): SyncGateway =
        Synckit.init(context, SynckitConfig(
            appSchema = APP_SCHEMA,
            adapters = TableAdapter.all(time) { scope.current },
            database = { db.openHelper.writableDatabase },
        ))

    @Provides fun gate(controller: SyncController): SyncGate = object : SyncGate {
        override val active = controller.signedIn
        override val syncing = controller.syncing
        override fun requestSync() = controller.requestSync()
        override val listHouseholds = controller.listHouseholds
        override val feedSetup = controller.feedSetup
        override suspend fun setProductsInFeed(feedId: String, productIds: Collection<String>, on: Boolean) =
            controller.setRules(feedId, "product", productIds.toList(), on)
    }

    /** Followed feeds' prices, for PriceBook. */
    @Provides fun remote(controller: SyncController): RemoteCatalog = controller.remote
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SyncEntryPoint {
    fun controller(): SyncController
}

/**
 * Started from the Application: synckit and the outbox drain run from process start (workers may start the process),
 * and the app syncs whenever it comes to the foreground, so followed prices are fresh when it is opened.
 */
object SyncBootstrap {
    fun start(app: Application) {
        val controller = EntryPointAccessors.fromApplication(app, SyncEntryPoint::class.java).controller()
        controller.start()
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(activity: android.app.Activity) { if (started++ == 0) controller.requestSync() }
            override fun onActivityStopped(activity: android.app.Activity) { started = (started - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) = Unit
            override fun onActivityResumed(activity: android.app.Activity) = Unit
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) = Unit
        })
    }
}
