package app.example.pricetracker

import android.app.Application
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.example.pricetracker.data.sync.SyncRepository

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SyncEntryPoint {
    fun engine(): SyncEngine
    fun repository(): SyncRepository
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val engine = EntryPointAccessors.fromApplication(applicationContext, SyncEntryPoint::class.java).engine()
        return when (val outcome = engine.syncOnce()) {
            is SyncOutcome.Failed -> if (outcome.retry && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
            else -> Result.success()
        }
    }

    private companion object { const val MAX_ATTEMPTS = 5 }
}

/**
 * Syncs when the app starts, shortly after a local edit, and periodically, only while the network is up. Does nothing
 * until sync is set up (the outbox stays empty while sync is off, so no edit trigger fires either).
 */
object SyncBootstrap {
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun start(app: Application) {
        val work = WorkManager.getInstance(app)
        // UPDATE (not KEEP) so a changed interval or constraint in a later release reaches installed apps
        // without resetting the period timer when nothing changed.
        work.enqueueUniquePeriodicWork(
            "sync-periodic", ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<SyncWorker>(3, TimeUnit.HOURS).setConstraints(constraints).build(),
        )
        work.enqueueUniqueWork("sync-on-start", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).build())

        // The outbox going from empty to non-empty means a local edit: push it after a short pause, so a burst of
        // edits (ticking a list) becomes one round and the other phone sees it in seconds instead of hours.
        val repo = EntryPointAccessors.fromApplication(app, SyncEntryPoint::class.java).repository()
        scope.launch {
            repo.observePending().map { it > 0 }.distinctUntilChanged().filter { it }.collect {
                work.enqueueUniqueWork(
                    "sync-after-edit", ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).setInitialDelay(EDIT_DELAY_SECONDS, TimeUnit.SECONDS).build(),
                )
            }
        }
    }

    private const val EDIT_DELAY_SECONDS = 20L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
}

@Module
@InstallIn(SingletonComponent::class)
object SyncGateModule {
    @Provides fun gate(store: SyncSettingsStore): SyncGate = object : SyncGate {
        override val active = store.config.map { it.syncing }
    }
}
