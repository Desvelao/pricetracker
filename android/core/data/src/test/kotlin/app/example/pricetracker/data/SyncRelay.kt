package app.example.pricetracker.data

import android.database.sqlite.SQLiteDatabase
import app.example.pricetracker.data.backup.RowLimits
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import app.example.pricetracker.data.sync.SyncRepository
import kotlinx.serialization.json.JsonObject

/** A record as it travels: its sync type, id and payload. */
data class SyncedRow(val type: String, val id: String, val payload: JsonObject)

/**
 * What the `sync` flavour does around the queue, without synckit or a server, so core/data tests can move rows between
 * simulated phones: [drain] reads the queued rows as payloads (like `OutboxDrain`), [apply] writes pulled payloads with
 * the triggers off (like `TableAdapter.applyRemote`).
 */
object SyncRelay {
    suspend fun drain(db: AppDatabase, sync: SyncRepository = SyncRepository(db, FakeTime())): List<SyncedRow> {
        val out = mutableListOf<SyncedRow>()
        while (true) {
            val batch = sync.pending(500)
            if (batch.isEmpty()) break
            val ids = batch.groupBy({ it.tbl }, { it.rowId })
            for (t in SyncCodec.tables) ids[t.type]?.let { t.load(db.sync(), it) }?.forEach { (id, p) -> out += SyncedRow(t.type, id, p) }
            sync.ack(batch.last().seq)
        }
        return out
    }

    /** Writes [rows] like a pull. Returns how many were usable. */
    fun apply(db: AppDatabase, time: TimeSource, rows: List<SyncedRow>): Int {
        val sdb = db.openHelper.writableDatabase
        var applied = 0
        sdb.beginTransaction()
        try {
            sdb.execSQL("UPDATE sync_state SET applying = 1 WHERE id = 1")
            for (r in rows) {
                val t = SyncCodec.byType[r.type] ?: continue
                val values = t.decode(r.id, r.payload, time.nowMillis() + RowLimits.TIME_TOLERANCE_MILLIS) ?: continue
                t.updatedAtOf(r.payload)?.let(time::observe)
                if (sdb.update(t.table, SQLiteDatabase.CONFLICT_NONE, values, "id = ?", arrayOf(r.id)) == 0) {
                    sdb.insert(t.table, SQLiteDatabase.CONFLICT_NONE, values)
                }
                applied++
            }
            sdb.execSQL("UPDATE sync_state SET applying = 0 WHERE id = 1")
            sdb.setTransactionSuccessful()
        } finally {
            sdb.endTransaction()
        }
        return applied
    }
}
