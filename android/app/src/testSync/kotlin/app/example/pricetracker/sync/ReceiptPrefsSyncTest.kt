package app.example.pricetracker.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.PurchaseEntity
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.TimeSource
import app.example.pricetracker.data.sync.SyncCodec
import app.example.pricetracker.data.sync.SyncRepository
import dev.synckit.android.Outbox
import dev.synckit.android.RemoteRecord
import dev.synckit.protocol.model.AttachmentRef
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

private class ClockTime(var now: Long = 1_000) : TimeSource {
    override fun nowMillis() = now++
    override fun today(): LocalDate = LocalDate.of(2026, 12, 5)
}

private class ReceiptHost(var receipts: Boolean = false) : SyncHost {
    val saved = mutableListOf<ByteArray>()
    override val personalSpaceId get() = "personal"
    override val deviceName = "Pixel Test"
    override val scope get() = SyncScope.DEFAULT.with(SyncGroup.RECEIPT_PHOTOS, receipts)
    override suspend fun saveAttachment(bytes: ByteArray, mimeType: String, name: String): AttachmentRef {
        saved += bytes
        return AttachmentRef("%064x".format(saved.size), name, bytes.size.toLong(), mimeType)
    }
    override fun notifyChanged() = Unit
}

/** Receipt photos (opt-in `receipt` attachment) and the shared settings record (`prefs`), without a server. */
@RunWith(RobolectricTestRunner::class)
class ReceiptPrefsSyncTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val time = ClockTime()
    private val host = ReceiptHost()
    private lateinit var repo: SyncRepository
    private lateinit var drain: OutboxDrain
    private val sdb get() = db.openHelper.writableDatabase

    @Before fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).addCallback(AppDatabase.CALLBACK).allowMainThreadQueries().build()
        SyncMeta.create(sdb)
        repo = SyncRepository(db, time)
        drain = OutboxDrain(db, repo, PhotoStore(context, db.products(), time), host, ReceiptImageStore(context, db.purchases(), time))
        repo.enable()
    }

    @After fun tearDown() {
        db.close()
        File(context.filesDir, "receipts").deleteRecursively()
    }

    private val purchases = TableAdapter(SyncCodec.purchase, time)
    private fun outbox() = Outbox.pending(sdb).associateBy { it.type to it.id }
    private fun pending(): List<Pair<String, String>> =
        sdb.query("SELECT purchase_id, sha256 FROM pt_receipt_pending").use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
    private fun photoStamp(id: String): Long? =
        sdb.query("SELECT photoUpdatedAt FROM purchase WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }

    private fun localPurchase(id: String, photoAt: Long?, updated: Long = 100) {
        sdb.execSQL(
            "INSERT INTO purchase (id, storeId, dateEpochDay, totalCents, currency, source, photoUpdatedAt, createdAt, updatedAt) VALUES (?, 's1', 20000, 500, 'EUR', 'receipt', ?, 1, ?)",
            arrayOf<Any?>(id, photoAt, updated),
        )
        if (photoAt != null) File(context.filesDir, "receipts").apply { mkdirs() }.resolve("$id.jpg").writeBytes(byteArrayOf(9, 8, 7))
    }

    private fun purchaseFields(id: String, updated: Long = 100): JsonObject =
        SyncCodec.purchase.encode(PurchaseEntity(id, "s1", 20000, 500, "EUR", "receipt", null, null, 1, updated, null))

    private fun remote(id: String, seq: Long, attachments: List<AttachmentRef>, updated: Long = 100) =
        RemoteRecord("purchase", id, "personal", seq, purchaseFields(id, updated), attachments, "bob")

    @Test fun receiptPhotosAreSentOnlyWhileTurnedOn() = runBlocking {
        localPurchase("u1", photoAt = 40)
        drain.drain()
        assertNull(outbox().getValue("purchase" to "u1").attachments) // off: the record goes, its photo does not
        assertTrue(host.saved.isEmpty())

        host.receipts = true
        sdb.execSQL("INSERT INTO sync_outbox (tbl, rowId) VALUES ('purchase', 'u1')") // what turning it on queues
        drain.drain()
        assertEquals(listOf(AttachmentRef("%064x".format(1), "receipt", 3, "image/jpeg")), outbox().getValue("purchase" to "u1").attachments)
        // Unchanged: not sent again.
        sdb.execSQL("UPDATE purchase SET totalCents = 600, updatedAt = 200 WHERE id = 'u1'")
        drain.drain()
        assertEquals(1, host.saved.size)
        // The server's echo of this upload is not downloaded again.
        purchases.applyRemote(sdb, remote("u1", 2, listOf(AttachmentRef("%064x".format(1), "receipt", 3, "image/jpeg"))))
        assertTrue(pending().isEmpty())
        // Removed here: the attachment list is emptied.
        sdb.execSQL("UPDATE purchase SET photoUpdatedAt = NULL, updatedAt = 300 WHERE id = 'u1'")
        drain.drain()
        assertEquals(emptyList<AttachmentRef>(), outbox().getValue("purchase" to "u1").attachments)
    }

    @Test fun aPulledReceiptWaitsForItsDownloadAndARemovalOnTheServerClearsIt() = runBlocking {
        host.receipts = true
        val ref = AttachmentRef("b".repeat(64), "receipt", 10, "image/jpeg")
        purchases.applyRemote(sdb, remote("r1", 3, listOf(ref)))
        assertEquals(listOf("r1" to "b".repeat(64)), pending())
        // Not downloaded yet: an edit here never removes the server's photo.
        sdb.execSQL("UPDATE purchase SET totalCents = 700, updatedAt = 150 WHERE id = 'r1'")
        drain.drain()
        assertNull(outbox().getValue("purchase" to "r1").attachments)

        // What afterSync does once the file is written: stamp and bookkeeping together, nothing queued.
        SyncMeta.applying(sdb) { sdb.execSQL("UPDATE purchase SET photoUpdatedAt = 5 WHERE id = 'r1'") }
        sdb.execSQL("UPDATE pt_sync_meta SET photo_stamp = 5 WHERE type = 'purchase' AND id = 'r1'")
        sdb.execSQL("DELETE FROM pt_receipt_pending")
        assertEquals(0, repo.pendingCount())

        // Another phone removed it: the stamp goes (the file is swept after the sync), updatedAt stays, nothing is queued.
        purchases.applyRemote(sdb, remote("r1", 4, emptyList(), updated = 150))
        assertNull(photoStamp("r1"))
        assertEquals(150L, db.purchases().get("r1")!!.updatedAt)
        assertEquals(0, repo.pendingCount())
        assertTrue(pending().isEmpty())
    }

    @Test fun anOlderLocalReceiptNeverReplacesOneWaitingForDownload() = runBlocking {
        host.receipts = true
        localPurchase("w1", photoAt = 40)
        purchases.applyRemote(sdb, remote("w1", 2, listOf(AttachmentRef("c".repeat(64), "receipt", 10, "image/jpeg"))))
        sdb.execSQL("UPDATE purchase SET totalCents = 800, updatedAt = 200 WHERE id = 'w1'")
        drain.drain()
        assertTrue(host.saved.isEmpty())
    }

    @Test fun sharedSettingsArePulledThenOnlyRealChangesArePushed() = runBlocking {
        val id = Prefs.idFor("user-1")
        val mine = SharedSettings("EUR", 60, "SKIP")
        // Before the first sync with the home server nothing is pushed.
        assertFalse(Prefs.recordLocal(sdb, id, "personal", SyncMeta.home(sdb)!!, mine, 10))

        // The account's settings arrive (an invalid field is dropped) and wait to be applied.
        val fields = JsonObject(mapOf("currency" to JsonPrimitive("USD"), "staleDays" to JsonPrimitive(99), "defaultAfterTrip" to JsonPrimitive("LATER")))
        PrefsAdapter().applyRemote(sdb, RemoteRecord("prefs", id, "personal", 7, fields, emptyList(), "alice"))
        assertEquals(setOf("currency", "staleDays"), Prefs.takeRemote(sdb)!!.keys)
        assertNull(Prefs.takeRemote(sdb))
        assertEquals(7L to "personal", PrefsAdapter().meta(sdb, id))

        // Applied here (currency and stale days now match): only the field the server lacks is pushed, on its version.
        SyncMeta.setFlag(sdb, Prefs.READY)
        val applied = SharedSettings("USD", 99, "SKIP")
        assertTrue(Prefs.recordLocal(sdb, id, "personal", SyncMeta.home(sdb)!!, applied, 20))
        val entry = Outbox.pending(sdb).single { it.type == "prefs" }
        assertEquals(setOf("defaultAfterTrip", "updatedAt"), entry.fields.keys)
        assertEquals(7L, entry.baseSeq)
        // No change, nothing more.
        assertFalse(Prefs.recordLocal(sdb, id, "personal", SyncMeta.home(sdb)!!, applied, 30))

        // A new home forgets it all: that account starts as a first sign-in.
        Prefs.forget(sdb)
        assertNull(PrefsAdapter().meta(sdb, id))
        assertFalse(Prefs.recordLocal(sdb, id, "personal", SyncMeta.home(sdb)!!, applied, 40))
    }
}
