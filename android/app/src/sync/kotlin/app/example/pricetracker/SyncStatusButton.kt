package app.example.pricetracker

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.example.pricetracker.sync.SyncController
import app.example.pricetracker.ui.CloudDoneIcon
import app.example.pricetracker.ui.CloudOffIcon
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.synckit.android.SyncStatus
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** What the status button shows. [OFF] = not signed in (no button). */
enum class SyncIndicator { OFF, SYNCING, OK, ERROR }

/** One indicator for all connections: syncing wins, then a problem (error, app too old, storage full), else OK. */
fun syncIndicator(signedIn: Boolean, syncing: Boolean, statuses: List<SyncStatus>): SyncIndicator = when {
    !signedIn -> SyncIndicator.OFF
    syncing || statuses.any { it.running } -> SyncIndicator.SYNCING
    statuses.any { it.lastError != null || it.updateRequired || it.quotaExceeded } -> SyncIndicator.ERROR
    else -> SyncIndicator.OK
}

@HiltViewModel
class SyncStatusViewModel @Inject constructor(private val sync: SyncController) : ViewModel() {
    @OptIn(ExperimentalCoroutinesApi::class)
    val indicator: StateFlow<SyncIndicator> = combine(sync.signedIn, sync.syncing, sync.servers) { signedIn, syncing, servers ->
        Triple(signedIn, syncing, servers)
    }.flatMapLatest { (signedIn, syncing, servers) ->
        val flows = servers.filter { it.signedIn }.map { sync.statusOf(it.id) }
        if (flows.isEmpty()) flowOf(syncIndicator(signedIn, syncing, emptyList()))
        else combine(flows) { syncIndicator(signedIn, syncing, it.toList()) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncIndicator.OFF)

    fun syncNow() = sync.requestSync()
}

/** Sync build: a small button in tab headers showing whether sync is running, fine or failing; tapping it syncs now. */
@Composable
fun SyncStatusAction(vm: SyncStatusViewModel = hiltViewModel()) {
    val state by vm.indicator.collectAsStateWithLifecycle()
    if (state == SyncIndicator.OFF) return
    val label = stringResource(when (state) {
        SyncIndicator.SYNCING -> R.string.sync_status_syncing
        SyncIndicator.ERROR -> R.string.sync_status_problem
        else -> R.string.sync_status_ok
    })
    IconButton(onClick = vm::syncNow, enabled = state != SyncIndicator.SYNCING) {
        when (state) {
            SyncIndicator.SYNCING -> {
                val angle by rememberInfiniteTransition(label = "sync").animateFloat(
                    0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart), label = "angle",
                )
                Icon(Icons.Filled.Refresh, label, Modifier.rotate(angle))
            }
            SyncIndicator.ERROR -> Icon(CloudOffIcon, label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Icon(CloudDoneIcon, label, tint = MaterialTheme.colorScheme.primary)
        }
    }
}
