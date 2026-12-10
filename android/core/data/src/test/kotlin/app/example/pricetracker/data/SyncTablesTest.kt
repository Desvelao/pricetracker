package app.example.pricetracker.data

import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.sync.SyncCodec
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncTablesTest {
    /** Every table with a sync trigger has a payload codec, under the same sync type name, and vice versa. */
    @Test fun everyTriggeredTableHasACodecAndViceVersa() {
        assertEquals(AppDatabase.SYNC_TABLES, SyncCodec.tables.associate { it.table to it.type })
    }
}
