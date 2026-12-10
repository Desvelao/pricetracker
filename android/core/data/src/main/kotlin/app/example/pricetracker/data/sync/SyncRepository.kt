package app.example.pricetracker.data.sync

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.SyncOutboxEntity
import app.example.pricetracker.data.db.SyncStateEntity
import app.example.pricetracker.data.repo.TimeSource
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The database side of sync, with no network: the queue of changed rows. While `sync_state.enabled = 1` and
 * `applying = 0`, SQLite triggers (`AppDatabase.createSyncTriggers`) add every inserted or updated row of a synced table
 * to `sync_outbox` as (type, id), so repositories never know about sync. The `sync` flavour drains that queue into
 * synckit's outbox ([SyncCodec] turns the rows into payloads); writes of pulled rows set `applying = 1`.
 */
@Singleton
class SyncRepository @Inject constructor(private val db: AppDatabase, private val time: TimeSource) {
    private val dao get() = db.sync()

    suspend fun isEnabled(): Boolean = dao.state()?.enabled == 1
    suspend fun pendingCount(): Int = dao.outboxCount()

    /** Number of queued rows, live: sync drains them soon after a local edit. */
    fun observePending(): Flow<Int> = dao.observeOutboxCount()

    /** The oldest queued rows, as (sequence, type, id). */
    suspend fun pending(limit: Int): List<SyncOutboxEntity> = dao.outboxHead(limit)

    /** Removes the queued rows up to [maxSeq]: they were handed on. Rows edited since were queued again. */
    suspend fun ack(maxSeq: Long) = dao.ackOutbox(maxSeq)

    /** Starts queueing changed rows. Nothing already in the database is queued (a first upload covers it). */
    suspend fun enable() = db.withTransaction {
        dao.upsertState((dao.state() ?: SyncStateEntity(enabled = 0, applying = 0, cursor = 0)).copy(enabled = 1, applying = 0))
    }

    /** Stops queueing and forgets the queue. Local data is untouched. */
    suspend fun disable() = db.withTransaction {
        dao.setEnabled(0, 0)
        dao.clearOutbox()
    }

    /** Forgets the queue (sign-out: the next first upload sends everything anyway). */
    suspend fun clearQueue() = dao.clearOutbox()

    /** Local edits must never get an `updatedAt` older than a row already in the database (once per process). */
    suspend fun seedClock() { dao.maxUpdatedAt()?.let(time::observe) }
}
