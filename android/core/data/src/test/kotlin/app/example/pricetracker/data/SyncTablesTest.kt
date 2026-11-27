package app.example.pricetracker.data

import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncTablesTest {
    @Test fun everyProtocolTableHasASyncTriggerAndViceVersa() {
        assertEquals(Protocol.TABLES, AppDatabase.SYNC_TABLES.values.toSet())
    }

    @Test fun photoLimitIsTheProtocolLimit() {
        assertEquals(Protocol.MAX_PHOTO_BYTES, PhotoStore.MAX_BYTES)
    }
}
