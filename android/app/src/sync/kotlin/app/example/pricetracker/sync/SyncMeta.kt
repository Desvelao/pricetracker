package app.example.pricetracker.sync

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.synckit.android.ServerRef
import dev.synckit.android.SynckitSchema
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The sync flavour's own bookkeeping tables, next to synckit's. They are plain SQL, not Room entities, so the shared
 * Room schema (and the offline flavour) never see them, and nothing that upserts app rows can reset them.
 *
 * - `pt_sync_meta`: per synced record, the server sequence and space it was last seen at, the payload the server last
 *   confirmed or sent (`shadow`: the drain pushes only fields that differ from it), and for products (and purchases:
 *   their receipt photo) the photo stamp and attachment hash already on the server.
 * - `pt_photo_pending`: product photos to download after a sync; `pt_receipt_pending`: receipt photos (purchase
 *   attachment `receipt`, only fetched while receipt photo sync is on).
 * - `pt_paused_record`: records pulled while their type is paused ([SyncScope]), applied when it is back on ([Paused]).
 * - `pt_state`: one-time flags, and settings of the sync flavour (what this phone syncs, the shared settings record).
 * - `pt_server`: which connection is the *home* server (`sync_mine = 1`, at most one): the one this account's own data
 *   (rows in no household) syncs with. With no home, such rows stay on the phone.
 *
 * Several servers: every row of these tables carries the `server_id` of the connection it came from or goes to
 * ([ServerRef.DEFAULT_ID] for the first one). Record and space ids are
 * UUIDs, so each record lives on one server and the keys stay `(type, id)`.
 */
object SyncMeta {
    private val json = Json { ignoreUnknownKeys = true }

    private val statements = listOf(
        """CREATE TABLE IF NOT EXISTS pt_sync_meta (type TEXT NOT NULL, id TEXT NOT NULL, server_seq INTEGER NOT NULL DEFAULT 0,
           space_id TEXT, shadow TEXT, photo_stamp INTEGER, photo_sha TEXT,
           server_id TEXT NOT NULL DEFAULT '${ServerRef.DEFAULT_ID}', PRIMARY KEY (type, id))""",
        "CREATE INDEX IF NOT EXISTS pt_sync_meta_space ON pt_sync_meta (type, space_id)",
        """CREATE TABLE IF NOT EXISTS pt_photo_pending (product_id TEXT PRIMARY KEY NOT NULL, sha256 TEXT NOT NULL,
           size INTEGER, mime_type TEXT, server_id TEXT NOT NULL DEFAULT '${ServerRef.DEFAULT_ID}')""",
        // Receipt photos (purchase attachment `receipt`) to download after a sync, when receipt photo sync is on.
        """CREATE TABLE IF NOT EXISTS pt_receipt_pending (purchase_id TEXT PRIMARY KEY NOT NULL, sha256 TEXT NOT NULL,
           size INTEGER, mime_type TEXT, server_id TEXT NOT NULL DEFAULT '${ServerRef.DEFAULT_ID}')""",
        // Records pulled while their type is paused (SyncScope), applied when it is turned back on (Paused).
        """CREATE TABLE IF NOT EXISTS pt_paused_record (type TEXT NOT NULL, id TEXT NOT NULL, server_id TEXT NOT NULL,
           space_id TEXT, server_seq INTEGER NOT NULL, payload TEXT, attachments TEXT, updated_by TEXT,
           deleted INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (type, id))""",
        "CREATE TABLE IF NOT EXISTS pt_state (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)",
        // The spaces this account can read, as of the last refresh (see Spaces); is_feed: its records are feed copies.
        """CREATE TABLE IF NOT EXISTS pt_space (id TEXT PRIMARY KEY NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL,
           role TEXT, owner TEXT NOT NULL, feed_visibility TEXT NOT NULL, subscribed INTEGER NOT NULL, is_feed INTEGER NOT NULL,
           server_id TEXT NOT NULL DEFAULT '${ServerRef.DEFAULT_ID}')""",
        // Records of followed (and own) feeds: kept apart from the app's tables, read by SyncRemoteCatalog.
        """CREATE TABLE IF NOT EXISTS pt_feed_record (type TEXT NOT NULL, id TEXT NOT NULL, space_id TEXT NOT NULL,
           server_seq INTEGER NOT NULL, payload TEXT NOT NULL, server_id TEXT NOT NULL DEFAULT '${ServerRef.DEFAULT_ID}', PRIMARY KEY (type, id))""",
        "CREATE INDEX IF NOT EXISTS pt_feed_record_space ON pt_feed_record (space_id)",
        // This account's feed rules (synced type feed_rule, personal space).
        """CREATE TABLE IF NOT EXISTS pt_feed_rule (id TEXT PRIMARY KEY NOT NULL, feed_space_id TEXT NOT NULL, kind TEXT NOT NULL,
           target_id TEXT, deleted INTEGER NOT NULL DEFAULT 0, server_seq INTEGER NOT NULL DEFAULT 0, space_id TEXT,
           server_id TEXT NOT NULL DEFAULT '${ServerRef.DEFAULT_ID}')""",
    )

    private val serverTables = listOf("pt_sync_meta", "pt_photo_pending", "pt_receipt_pending", "pt_paused_record", "pt_space", "pt_feed_record", "pt_feed_rule")

    /**
     * synckit's tables and ours. Idempotent: runs on every start. No released version had these tables in another shape
     * (v0.1.0 had none), so they are only created; a later column change needs a real upgrade step here.
     */
    fun create(db: SupportSQLiteDatabase) {
        SynckitSchema.create(db)
        statements.forEach(db::execSQL)
        db.execSQL("CREATE TABLE IF NOT EXISTS pt_server (server_id TEXT PRIMARY KEY NOT NULL, sync_mine INTEGER NOT NULL DEFAULT 0)")
        // The first connection is home until the user picks another ("no home" is kept: the row then exists with 0).
        if (db.query("SELECT 1 FROM pt_server").use { !it.moveToFirst() }) {
            db.execSQL("INSERT INTO pt_server (server_id, sync_mine) VALUES (?, 1)", arrayOf(ServerRef.DEFAULT_ID))
        }
    }

    /** The home connection's id (where this account's own data syncs), or null when there is none. */
    fun home(db: SupportSQLiteDatabase): String? =
        db.query("SELECT server_id FROM pt_server WHERE sync_mine = 1 LIMIT 1").use { if (it.moveToFirst()) it.getString(0) else null }

    /** Makes [serverId] the home connection, or none when null. */
    fun setHome(db: SupportSQLiteDatabase, serverId: String?) {
        db.execSQL("UPDATE pt_server SET sync_mine = 0")
        if (serverId != null) {
            db.execSQL("INSERT OR IGNORE INTO pt_server (server_id, sync_mine) VALUES (?, 0)", arrayOf(serverId))
            db.execSQL("UPDATE pt_server SET sync_mine = 1 WHERE server_id = ?", arrayOf(serverId))
        }
    }

    /** Drops everything these tables know about [serverId] (sign-out or removal). Local data stays. */
    fun forgetServer(db: SupportSQLiteDatabase, serverId: String) {
        for (t in serverTables) db.execSQL("DELETE FROM $t WHERE server_id = ?", arrayOf(serverId))
    }

    class Meta(
        val serverSeq: Long, val spaceId: String?, val shadow: JsonObject?,
        val photoStamp: Long?, val photoSha: String?,
        /** The connection this record syncs with. */
        val serverId: String = ServerRef.DEFAULT_ID,
    )

    fun get(db: SupportSQLiteDatabase, type: String, id: String): Meta? =
        db.query("SELECT server_seq, space_id, shadow, photo_stamp, photo_sha, server_id FROM pt_sync_meta WHERE type = ? AND id = ?", arrayOf(type, id)).use { c ->
            if (!c.moveToFirst()) null else Meta(
                c.getLong(0), c.getString(1),
                c.getString(2)?.let { runCatching { json.parseToJsonElement(it) as JsonObject }.getOrNull() },
                if (c.isNull(3)) null else c.getLong(3), c.getString(4), c.getString(5),
            )
        }

    /** Writes the whole meta row (update, else insert: SQLite on API 26 has no upsert). */
    fun put(db: SupportSQLiteDatabase, type: String, id: String, m: Meta) {
        val v = ContentValues().apply {
            put("type", type); put("id", id); put("server_seq", m.serverSeq); put("space_id", m.spaceId)
            put("shadow", m.shadow?.toString()); put("photo_stamp", m.photoStamp); put("photo_sha", m.photoSha)
            put("server_id", m.serverId)
        }
        if (db.update("pt_sync_meta", SQLiteDatabase.CONFLICT_NONE, v, "type = ? AND id = ?", arrayOf(type, id)) == 0) {
            db.insert("pt_sync_meta", SQLiteDatabase.CONFLICT_NONE, v)
        }
    }

    fun state(db: SupportSQLiteDatabase, key: String): String? =
        db.query("SELECT value FROM pt_state WHERE key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun setState(db: SupportSQLiteDatabase, key: String, value: String?) {
        db.execSQL("DELETE FROM pt_state WHERE key = ?", arrayOf(key))
        if (value != null) db.execSQL("INSERT INTO pt_state (key, value) VALUES (?, ?)", arrayOf(key, value))
    }

    fun delete(db: SupportSQLiteDatabase, type: String, id: String) {
        db.delete("pt_sync_meta", "type = ? AND id = ?", arrayOf(type, id))
    }

    fun flag(db: SupportSQLiteDatabase, key: String): Boolean =
        db.query("SELECT 1 FROM pt_state WHERE key = ?", arrayOf(key)).use { it.moveToFirst() }

    fun setFlag(db: SupportSQLiteDatabase, key: String) {
        db.execSQL("INSERT OR IGNORE INTO pt_state (key, value) VALUES (?, '1')", arrayOf(key))
    }

    /** Runs [block] with the sync triggers off, so rows written from the server are not queued to be sent back. */
    inline fun <T> applying(db: SupportSQLiteDatabase, block: () -> T): T {
        db.execSQL("UPDATE sync_state SET applying = 1 WHERE id = 1")
        try { return block() } finally { db.execSQL("UPDATE sync_state SET applying = 0 WHERE id = 1") }
    }
}
