package app.example.pricetracker

import android.app.Application
import androidx.compose.runtime.Composable
import app.example.pricetracker.data.sync.SyncRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** The offline flavour: no sync, no network. These stubs keep the shared code identical in both flavours. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface OfflineSyncEntryPoint {
    fun repository(): SyncRepository
}

object SyncBootstrap {
    /** A phone moved from the sync build to this one would keep queueing changed rows forever: stop that. */
    fun start(app: Application) {
        val repo = EntryPointAccessors.fromApplication(app, OfflineSyncEntryPoint::class.java).repository()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { if (repo.isEnabled() || repo.pendingCount() > 0) repo.disable() }
    }
}

@Composable
@Suppress("UNUSED_PARAMETER")
fun SyncSettingsSection(onNavigate: (String) -> Unit) = Unit

/** No sharing offline. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun ShareListAction(listId: String) = Unit

/** No sync status offline. */
@Composable
fun SyncStatusAction() = Unit

/** No sync screens offline. */
@Suppress("UNUSED_PARAMETER", "UnusedReceiverParameter")
fun androidx.navigation.NavGraphBuilder.syncRoutes(nav: androidx.navigation.NavController) = Unit

@Module
@InstallIn(SingletonComponent::class)
object SyncGateModule {
    @Provides fun gate(): SyncGate = object : SyncGate {
        override val active: Flow<Boolean> = flowOf(false)
        override val syncing: Flow<Boolean> = flowOf(false)
        override fun requestSync() = Unit
        override val listHouseholds: Flow<Map<String, String>> = flowOf(emptyMap())
        override val feedSetup: Flow<app.example.pricetracker.domain.FeedSetup> = flowOf(app.example.pricetracker.domain.FeedSetup.EMPTY)
        override suspend fun setProductsInFeed(feedId: String, productIds: Collection<String>, on: Boolean) = Unit
    }

    /** No followed feeds offline. */
    @Provides fun remote(): RemoteCatalog = object : RemoteCatalog {
        override val state: Flow<app.example.pricetracker.domain.RemoteState> = flowOf(app.example.pricetracker.domain.RemoteState.EMPTY)
    }
}
