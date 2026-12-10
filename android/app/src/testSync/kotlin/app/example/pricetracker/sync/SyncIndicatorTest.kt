package app.example.pricetracker.sync

import app.example.pricetracker.SyncIndicator
import app.example.pricetracker.syncIndicator
import dev.synckit.android.SyncStatus
import org.junit.Test
import org.junit.Assert.assertEquals

class SyncIndicatorTest {
    private val ok = SyncStatus(signedIn = true, lastSyncAt = 1L)

    @Test fun signedOutShowsNothing() { assertEquals(SyncIndicator.OFF, syncIndicator(false, false, listOf(ok))) }
    @Test fun syncingWinsOverErrors() =
        assertEquals(SyncIndicator.SYNCING, syncIndicator(true, true, listOf(ok.copy(lastError = "x"))))
    @Test fun runningServerCountsAsSyncing() = assertEquals(SyncIndicator.SYNCING, syncIndicator(true, false, listOf(ok.copy(running = true))))
    @Test fun errorUpdateAndQuotaAreProblems() {
        assertEquals(SyncIndicator.ERROR, syncIndicator(true, false, listOf(ok, ok.copy(lastError = "unreachable"))))
        assertEquals(SyncIndicator.ERROR, syncIndicator(true, false, listOf(ok.copy(updateRequired = true))))
        assertEquals(SyncIndicator.ERROR, syncIndicator(true, false, listOf(ok.copy(quotaExceeded = true))))
    }
    @Test fun healthyIsOk() = assertEquals(SyncIndicator.OK, syncIndicator(true, false, listOf(ok)))
}
