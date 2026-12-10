package app.example.pricetracker.sync

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.synckit.android.EntityAdapter
import dev.synckit.android.LocalRecord
import dev.synckit.android.RemoteRecord
import dev.synckit.android.ServerRef
import dev.synckit.protocol.model.FeedVisibility
import dev.synckit.protocol.model.Space
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The app's view of the spaces this account can read (synckit does not tell adapters what kind of space a record comes
 * from): refreshed from `settings.spaces()`. A space is a *feed* when this account only follows it, or when it is
 * this account's own feed space (named by a feed rule, or published by this account). Records of feed spaces never go
 * into the app's tables ([FeedRecords]).
 */
object Spaces {
    /**
     * Replaces [server]'s part of the cache with [spaces], seen by [me] (that account's username). Known feed ids stay
     * feeds while they are listed. Other connections' spaces are left alone.
     */
    fun refresh(db: SupportSQLiteDatabase, spaces: List<Space>, me: String?, server: String = ServerRef.DEFAULT_ID) {
        val ownFeeds = Feeds.ownIds(db)
        db.execSQL("DELETE FROM pt_space WHERE server_id = ?", arrayOf(server))
        for (s in spaces) {
            val follows = s.subscribed && s.role == null
            val own = s.owner == me && s.kind.value == "shared" && (s.id in ownFeeds || s.feedVisibility != FeedVisibility.NONE)
            put(db, s, follows || own, server)
        }
    }

    /** Marks [space] as a feed before following it, so its first records already stay out of the app's tables. */
    fun markFeed(db: SupportSQLiteDatabase, space: Space, server: String = ServerRef.DEFAULT_ID) = put(db, space, true, server)

    /** Forgets a space (a public feed no longer followed). */
    fun forget(db: SupportSQLiteDatabase, spaceId: String) { db.execSQL("DELETE FROM pt_space WHERE id = ?", arrayOf(spaceId)) }

    /** The connection a cached space belongs to. */
    fun serverOf(db: SupportSQLiteDatabase, spaceId: String): String? =
        db.query("SELECT server_id FROM pt_space WHERE id = ?", arrayOf(spaceId)).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun put(db: SupportSQLiteDatabase, s: Space, feed: Boolean, server: String) {
        db.execSQL("DELETE FROM pt_space WHERE id = ?", arrayOf(s.id))
        db.insert("pt_space", SQLiteDatabase.CONFLICT_NONE, ContentValues().apply {
            put("id", s.id); put("kind", s.kind.value); put("name", s.name); put("role", s.role?.value); put("owner", s.owner)
            put("feed_visibility", s.feedVisibility.value); put("subscribed", s.subscribed); put("is_feed", feed); put("server_id", server)
        })
    }

    /** List id -> name of the household (a cached shared space that is not a feed) its record is in. */
    fun listHouseholds(db: SupportSQLiteDatabase): Map<String, String> =
        db.query(
            """SELECT m.id, s.name FROM pt_sync_meta m JOIN pt_space s ON s.id = m.space_id
               WHERE m.type = 'list' AND s.kind = 'shared' AND s.is_feed = 0""",
        ).use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }

    /** True for a known feed space. Unknown spaces (just joined) count as households. */
    fun isFeed(db: SupportSQLiteDatabase, spaceId: String): Boolean =
        db.query("SELECT is_feed FROM pt_space WHERE id = ?", arrayOf(spaceId)).use { it.moveToFirst() && it.getInt(0) == 1 }
}

/**
 * The feeds this account made (shared spaces it owns). A new feed has no rule and is not published yet, so the phone
 * remembers its id (`pt_state`) to tell it from a household; feeds that have rules count too, and so does the single
 * feed of older versions (`my_feed_space`).
 */
object Feeds {
    private const val OWN = "own_feed_spaces"
    private const val LEGACY = "my_feed_space"

    fun ownIds(db: SupportSQLiteDatabase): Set<String> =
        (stored(db) + listOfNotNull(SyncMeta.state(db, LEGACY)) + FeedRules.feedSpaceIds(db)).toSet()

    /** This account's feeds with their rules, from the cached spaces (offline-safe: no network). */
    fun setup(db: SupportSQLiteDatabase): app.example.pricetracker.domain.FeedSetup {
        val ids = ownIds(db)
        val feeds = db.query("SELECT id, name, feed_visibility FROM pt_space WHERE kind = 'shared' ORDER BY name COLLATE NOCASE").use { c ->
            buildList {
                while (c.moveToNext()) if (c.getString(0) in ids) add(app.example.pricetracker.domain.OwnFeed(c.getString(0), c.getString(1), c.getString(2) != "none"))
            }
        }
        val known = feeds.map { it.id }.toSet()
        val rules = FeedRules.all(db).filter { it.feedSpaceId in known }.map { app.example.pricetracker.domain.FeedRuleRef(it.feedSpaceId, it.kind, it.targetId) }
        return app.example.pricetracker.domain.FeedSetup(feeds, rules)
    }

    fun addOwn(db: SupportSQLiteDatabase, id: String) = SyncMeta.setState(db, OWN, (stored(db) + id).distinct().joinToString("\n"))

    fun removeOwn(db: SupportSQLiteDatabase, id: String) {
        SyncMeta.setState(db, OWN, (stored(db) - id).joinToString("\n").ifEmpty { null })
        if (SyncMeta.state(db, LEGACY) == id) SyncMeta.setState(db, LEGACY, null)
    }

    /** Sign-out of the home account: its feeds are not this phone's to remember any more. */
    fun forgetOwn(db: SupportSQLiteDatabase) { SyncMeta.setState(db, OWN, null); SyncMeta.setState(db, LEGACY, null) }

    private fun stored(db: SupportSQLiteDatabase): List<String> =
        SyncMeta.state(db, OWN)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
}

/** Feed records as they arrive: type, id, space and payload, never interpreted as this account's data. */
object FeedRecords {
    fun put(db: SupportSQLiteDatabase, r: RemoteRecord, server: String = ServerRef.DEFAULT_ID) {
        val v = ContentValues().apply {
            put("type", r.type); put("id", r.id); put("space_id", r.spaceId); put("server_seq", r.serverSeq); put("payload", r.fields.toString())
            put("server_id", server)
        }
        if (db.update("pt_feed_record", SQLiteDatabase.CONFLICT_NONE, v, "type = ? AND id = ?", arrayOf(r.type, r.id)) == 0) {
            db.insert("pt_feed_record", SQLiteDatabase.CONFLICT_NONE, v)
        }
    }

    /** server_seq and space of a feed copy, of [server] only when given. */
    fun meta(db: SupportSQLiteDatabase, type: String, id: String, server: String? = null): Pair<Long, String?>? =
        db.query(
            "SELECT server_seq, space_id FROM pt_feed_record WHERE type = ? AND id = ?" + if (server != null) " AND server_id = ?" else "",
            listOfNotNull(type, id, server).toTypedArray(),
        ).use { if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null }

    fun delete(db: SupportSQLiteDatabase, type: String, id: String) {
        db.delete("pt_feed_record", "type = ? AND id = ?", arrayOf(type, id))
    }

    fun deleteSpace(db: SupportSQLiteDatabase, type: String, spaceId: String, server: String = ServerRef.DEFAULT_ID) {
        db.delete("pt_feed_record", "type = ? AND space_id = ? AND server_id = ?", arrayOf(type, spaceId, server))
    }
}

/** One feed rule: which of this account's prices go to its feed (`all`, or one `store` or `product`). */
data class FeedRule(val id: String, val feedSpaceId: String, val kind: String, val targetId: String?)

/** This account's feed rules (synced type `feed_rule`, personal space only), kept in `pt_feed_rule`. */
object FeedRules {
    fun all(db: SupportSQLiteDatabase): List<FeedRule> =
        db.query("SELECT id, feed_space_id, kind, target_id FROM pt_feed_rule WHERE deleted = 0").use { c ->
            buildList { while (c.moveToNext()) add(FeedRule(c.getString(0), c.getString(1), c.getString(2), c.getString(3))) }
        }

    fun feedSpaceIds(db: SupportSQLiteDatabase): Set<String> = all(db).map { it.feedSpaceId }.toSet()

    fun meta(db: SupportSQLiteDatabase, id: String): Pair<Long, String?>? =
        db.query("SELECT server_seq, space_id FROM pt_feed_rule WHERE id = ?", arrayOf(id)).use {
            if (it.moveToFirst()) it.getLong(0) to it.getString(1) else null
        }

    fun write(db: SupportSQLiteDatabase, rule: FeedRule, deleted: Boolean, serverSeq: Long?, spaceId: String?, server: String = ServerRef.DEFAULT_ID) {
        val old = meta(db, rule.id)
        val v = ContentValues().apply {
            put("id", rule.id); put("feed_space_id", rule.feedSpaceId); put("kind", rule.kind); put("target_id", rule.targetId)
            put("deleted", deleted); put("server_seq", serverSeq ?: old?.first ?: 0L); put("space_id", spaceId ?: old?.second)
            put("server_id", server)
        }
        if (db.update("pt_feed_rule", SQLiteDatabase.CONFLICT_NONE, v, "id = ?", arrayOf(rule.id)) == 0) {
            db.insert("pt_feed_rule", SQLiteDatabase.CONFLICT_NONE, v)
        }
    }
}

/** synckit adapter for `feed_rule`. */
class FeedRuleAdapter : EntityAdapter {
    override val type = "feed_rule"

    override fun applyRemote(db: SupportSQLiteDatabase, record: RemoteRecord) = applyRemote(db, ServerRef.DEFAULT, record)

    override fun applyRemote(db: SupportSQLiteDatabase, server: ServerRef, record: RemoteRecord) {
        fun s(k: String) = (record.fields[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val feed = s("feedSpaceId") ?: return
        val kind = s("kind") ?: return
        val deleted = record.fields["deletedAt"].let { it != null && it !is JsonNull }
        FeedRules.write(db, FeedRule(record.id, feed, kind, s("targetId")), deleted, record.serverSeq, record.spaceId, server.id)
    }

    override fun applyDelete(db: SupportSQLiteDatabase, id: String) { db.delete("pt_feed_rule", "id = ?", arrayOf(id)) }
    override fun deleteSpace(db: SupportSQLiteDatabase, spaceId: String) { db.delete("pt_feed_rule", "space_id = ?", arrayOf(spaceId)) }
    override fun unsynced(db: SupportSQLiteDatabase): List<LocalRecord> = emptyList()
    override fun meta(db: SupportSQLiteDatabase, id: String): Pair<Long, String?>? = FeedRules.meta(db, id)

    companion object {
        fun payload(rule: FeedRule, now: Long, deleted: Boolean): JsonObject = JsonObject(buildMap {
            put("id", JsonPrimitive(rule.id)); put("feedSpaceId", JsonPrimitive(rule.feedSpaceId)); put("kind", JsonPrimitive(rule.kind))
            put("targetId", JsonPrimitive(rule.targetId)); put("updatedAt", JsonPrimitive(now))
            put("createdAt", JsonPrimitive(now)); put("deletedAt", if (deleted) JsonPrimitive(now) else JsonNull)
        })
    }
}
