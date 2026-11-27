package app.example.pricetracker

import android.app.Application
import androidx.compose.runtime.Composable
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** The offline flavour: no sync, no network. These stubs keep the shared code identical in both flavours. */
object SyncBootstrap {
    fun start(app: Application) = Unit
}

@Composable
fun SyncSettingsSection() = Unit

@Module
@InstallIn(SingletonComponent::class)
object SyncGateModule {
    @Provides fun gate(): SyncGate = object : SyncGate { override val active: Flow<Boolean> = flowOf(false) }
}
