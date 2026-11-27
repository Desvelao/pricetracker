package app.example.pricetracker.server

import app.example.pricetracker.protocol.*
import java.sql.Connection
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

class ApiException(val status: Int, message: String) : Exception(message)

data class Session(val accountId: String, val deviceId: String)

/** Every SQL statement of the server. Portable SQL (runs on PostgreSQL and on H2 in PostgreSQL mode for tests). */
class Store(private val ds: DataSource, private val now: () -> Long) {
    private val json = Json

    private fun <T> tx(block: (Connection) -> T): T = ds.connection.use { c ->
        c.autoCommit = false
        try { block(c).also { c.commit() } } catch (e: Throwable) { c.rollback(); throw e }
    }

    private inline fun <T> Connection.query(sql: String, vararg args: Any?, read: (java.sql.ResultSet) -> T): List<T> =
        prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs -> buildList { while (rs.next()) add(read(rs)) } }
        }

    private fun Connection.exec(sql: String, vararg args: Any?): Int =
        prepareStatement(sql).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }

    // ---- accounts and sessions ----

    /** Proves the database answers (used by /health). */
    fun ping() { tx { c -> c.query("SELECT 1") { 1 } } }

    fun accountCount(): Int = tx { c -> c.query("SELECT COUNT(*) FROM account") { it.getInt(1) }.first() }

    fun register(username: String, password: String, deviceId: String, deviceName: String, openSignUp: Boolean, inviteCode: String?): AuthResponse {
        val name = username.trim().lowercase()
        if (!Regex("[a-z0-9_.-]{3,32}").matches(name)) throw ApiException(400, "Username must be 3-32 letters, digits, '.', '_' or '-'")
        if (password.length < 8 || password.length > 200) throw ApiException(400, "Password must be 8 to 200 characters")
        validateDevice(deviceId, deviceName)
        // The slow password hash runs before a database connection is taken, so a burst of sign-ups cannot hold the pool.
        val hash = Security.hashPassword(password)
        // One sign-up at a time: the "first account" and "username taken" checks and the insert must not interleave
        // (the hash above is already computed, so this lock is held only for a few quick statements).
        return try {
            synchronized(registerLock) { tx { c -> registerIn(c, name, hash, deviceId, deviceName, openSignUp, inviteCode) } }
        } catch (e: java.sql.SQLException) {
            // Another server process won the race for the same name: the UNIQUE constraint says so.
            if (e.sqlState == "23505") throw ApiException(409, "Username already taken") else throw e
        }
    }

    private val registerLock = Any()

    private fun registerIn(c: Connection, name: String, hash: String, deviceId: String, deviceName: String, openSignUp: Boolean, inviteCode: String?): AuthResponse {
        val first = c.query("SELECT COUNT(*) FROM account") { it.getInt(1) }.first() == 0
        val invite = inviteCode?.takeIf { it.isNotBlank() }?.let { findInvite(c, it) }
        if (inviteCode != null && inviteCode.isNotBlank() && invite == null) throw ApiException(400, "Invalid or expired invite code")
        if (!first && !openSignUp && invite == null) throw ApiException(403, "Sign-up is closed: ask for an invite code")
        if (c.query("SELECT 1 FROM account WHERE username = ?", name) { 1 }.isNotEmpty()) throw ApiException(409, "Username already taken")
        val id = Security.newId()
        c.exec("INSERT INTO account (id, username, pw_hash, created_at) VALUES (?, ?, ?, ?)", id, name, hash, now())
        if (invite != null) consumeInvite(c, invite, id)
        return AuthResponse(openSession(c, id, deviceId, deviceName), id, name)
    }

    fun login(username: String, password: String, deviceId: String, deviceName: String): AuthResponse {
        validateDevice(deviceId, deviceName)
        val name = username.trim().lowercase()
        // Three short steps instead of one transaction: the connection is not held while the slow hash is checked.
        val row = tx { c -> c.query("SELECT id, pw_hash FROM account WHERE username = ?", name) { it.getString(1) to it.getString(2) }.firstOrNull() }
        // Hash even for an unknown user so the response time does not reveal which usernames exist.
        val ok = if (row != null) Security.verifyPassword(password, row.second) else { Security.verifyPassword(password, DUMMY_HASH); false }
        if (!ok || row == null) throw ApiException(401, "Wrong username or password")
        return tx { c -> AuthResponse(openSession(c, row.first, deviceId, deviceName), row.first, name) }
    }

    private fun validateDevice(deviceId: String, deviceName: String) {
        if (!Protocol.ID_REGEX.matches(deviceId)) throw ApiException(400, "Invalid device id")
        if (deviceName.isBlank() || deviceName.length > 100) throw ApiException(400, "Invalid device name")
    }

    private fun openSession(c: Connection, accountId: String, deviceId: String, deviceName: String): String {
        purgeExpired(c)
        // A device that signs in again replaces its old session instead of leaving a dead one behind.
        c.exec("DELETE FROM session WHERE account_id = ? AND device_id = ?", accountId, deviceId)
        val token = Security.newToken()
        c.exec("INSERT INTO session (token_hash, account_id, device_id, device_name, created_at) VALUES (?, ?, ?, ?, ?)",
            Security.sha256(token), accountId, deviceId, deviceName.trim(), now())
        return token
    }

    /** Sessions unused for [SESSION_TTL_MILLIS] stop working (sliding: use refreshes them), and are deleted. */
    fun sessionFor(token: String): Session? = tx { c ->
        val hash = Security.sha256(token)
        val row = c.query("SELECT account_id, device_id, created_at, last_used_at FROM session WHERE token_hash = ?", hash) {
            SessionRow(it.getString(1), it.getString(2), it.getLong(3), it.getObject(4)?.let { _ -> it.getLong(4) })
        }.firstOrNull() ?: return@tx null
        val lastUsed = row.lastUsed ?: row.created
        if (now() - lastUsed > SESSION_TTL_MILLIS) { c.exec("DELETE FROM session WHERE token_hash = ?", hash); return@tx null }
        if (now() - lastUsed > TOUCH_EVERY_MILLIS) c.exec("UPDATE session SET last_used_at = ? WHERE token_hash = ?", now(), hash)
        Session(row.accountId, row.deviceId)
    }

    private class SessionRow(val accountId: String, val deviceId: String, val created: Long, val lastUsed: Long?)

    /** Old sessions, and invite codes that expired or were used a while ago, are dropped whenever someone signs in. */
    private fun purgeExpired(c: Connection) {
        val cutoff = now() - SESSION_TTL_MILLIS
        c.exec("DELETE FROM session WHERE COALESCE(last_used_at, created_at) < ?", cutoff)
        c.exec("DELETE FROM invite WHERE expires_at < ? OR (used_at IS NOT NULL AND used_at < ?)", now() - INVITE_KEEP_MILLIS, now() - INVITE_KEEP_MILLIS)
    }

    /** Changes the password after checking the old one, and signs every other device out (the caller's session stays). */
    fun changePassword(token: String, oldPassword: String, newPassword: String) {
        val session = sessionFor(token) ?: throw ApiException(401, "Not signed in")
        if (newPassword.length < 8 || newPassword.length > 200) throw ApiException(400, "Password must be 8 to 200 characters")
        checkPassword(session.accountId, oldPassword)
        val hash = Security.hashPassword(newPassword)
        tx { c ->
            c.exec("UPDATE account SET pw_hash = ? WHERE id = ?", hash, session.accountId)
            c.exec("DELETE FROM session WHERE account_id = ? AND token_hash <> ?", session.accountId, Security.sha256(token))
        }
    }

    private fun checkPassword(accountId: String, password: String) {
        val stored = tx { c -> c.query("SELECT pw_hash FROM account WHERE id = ?", accountId) { it.getString(1) }.firstOrNull() }
        if (stored == null || !Security.verifyPassword(password, stored)) throw ApiException(401, "Wrong password")
    }

    /** Leaves a space. The last member takes the space's data with them; an owner leaving hands ownership on. */
    fun leaveSpace(accountId: String, spaceId: String) { tx { c ->
        requireMember(c, spaceId, accountId)
        removeMember(c, spaceId, accountId)
    } }

    /** Deletes the account, its sessions and its memberships (spaces nobody else is in are deleted with their data). */
    fun deleteAccount(token: String, password: String) {
        val session = sessionFor(token) ?: throw ApiException(401, "Not signed in")
        checkPassword(session.accountId, password)
        tx { c ->
            // The account's name stays out of the data it leaves behind: price rows it recorded lose "recordedBy"
            // (in place, no new seq: other phones keep the name until they next change that row).
            val username = c.query("SELECT username FROM account WHERE id = ?", session.accountId) { it.getString(1) }.firstOrNull()
            if (username != null) anonymise(c, username)
            c.query("SELECT space_id FROM membership WHERE account_id = ?", session.accountId) { it.getString(1) }.forEach { removeMember(c, it, session.accountId) }
            c.exec("DELETE FROM session WHERE account_id = ?", session.accountId)
            c.exec("DELETE FROM invite WHERE created_by = ?", session.accountId)
            c.exec("DELETE FROM account WHERE id = ?", session.accountId)
        }
    }

    private fun anonymise(c: Connection, username: String) {
        val rows = c.query("SELECT space_id, tbl, row_id, row_json FROM row_state WHERE tbl = 'price' AND row_json LIKE ?", "%\"recordedBy\"%") {
            arrayOf(it.getString(1), it.getString(2), it.getString(3), it.getString(4))
        }
        for ((space, tbl, id, text) in rows) {
            val row = json.decodeFromString(JsonObject.serializer(), text)
            if ((row["recordedBy"] as? JsonPrimitive)?.content != username) continue
            c.exec("UPDATE row_state SET row_json = ? WHERE space_id = ? AND tbl = ? AND row_id = ?",
                json.encodeToString(JsonObject.serializer(), JsonObject(row - "recordedBy")), space, tbl, id)
        }
    }

    private fun removeMember(c: Connection, spaceId: String, accountId: String) {
        val role = c.query("SELECT role FROM membership WHERE space_id = ? AND account_id = ?", spaceId, accountId) { it.getString(1) }.firstOrNull() ?: return
        c.exec("DELETE FROM membership WHERE space_id = ? AND account_id = ?", spaceId, accountId)
        val others = c.query("SELECT account_id FROM membership WHERE space_id = ? ORDER BY account_id", spaceId) { it.getString(1) }
        if (others.isEmpty()) {
            for (t in listOf("row_state", "photo", "invite")) c.exec("DELETE FROM $t WHERE space_id = ?", spaceId)
            c.exec("DELETE FROM space WHERE id = ?", spaceId)
        } else if (role == "owner" && c.query("SELECT 1 FROM membership WHERE space_id = ? AND role = 'owner'", spaceId) { 1 }.isEmpty()) {
            c.exec("UPDATE membership SET role = 'owner' WHERE space_id = ? AND account_id = ?", spaceId, others.first())
        }
    }

    fun logout(token: String) { tx { c -> c.exec("DELETE FROM session WHERE token_hash = ?", Security.sha256(token)) } }

    // ---- spaces and invites ----

    fun createSpace(accountId: String, name: String): SpaceInfo = tx { c ->
        val n = name.trim()
        if (n.isEmpty() || n.length > 100) throw ApiException(400, "Invalid space name")
        val id = Security.newId()
        c.exec("INSERT INTO space (id, name, last_seq, created_at) VALUES (?, ?, 0, ?)", id, n, now())
        c.exec("INSERT INTO membership (space_id, account_id, role) VALUES (?, ?, 'owner')", id, accountId)
        SpaceInfo(id, n, "owner")
    }

    fun spacesOf(accountId: String): List<SpaceInfo> = tx { c ->
        c.query("SELECT s.id, s.name, m.role FROM membership m JOIN space s ON s.id = m.space_id WHERE m.account_id = ? ORDER BY s.created_at", accountId) {
            SpaceInfo(it.getString(1), it.getString(2), it.getString(3))
        }
    }

    /** Throws 404 (not 403) for a non-member so a space id cannot be probed. Returns the role. */
    private fun requireMember(c: Connection, spaceId: String, accountId: String): String =
        c.query("SELECT role FROM membership WHERE space_id = ? AND account_id = ?", spaceId, accountId) { it.getString(1) }.firstOrNull()
            ?: throw ApiException(404, "Space not found")

    fun createInvite(accountId: String, spaceId: String): InviteResponse = tx { c ->
        if (requireMember(c, spaceId, accountId) != "owner") throw ApiException(403, "Only the owner can invite people")
        val code = Security.newInviteCode()
        val expires = now() + INVITE_TTL_MILLIS
        c.exec("INSERT INTO invite (code_hash, space_id, created_by, expires_at) VALUES (?, ?, ?, ?)", Security.sha256(code), spaceId, accountId, expires)
        InviteResponse(code, expires)
    }

    private fun requireOwner(c: Connection, spaceId: String, accountId: String, what: String) {
        if (requireMember(c, spaceId, accountId) != "owner") throw ApiException(403, "Only the owner can $what")
    }

    fun members(accountId: String, spaceId: String): List<MemberInfo> = tx { c ->
        requireOwner(c, spaceId, accountId, "see the members")
        c.query("SELECT a.id, a.username, m.role FROM membership m JOIN account a ON a.id = m.account_id WHERE m.space_id = ? ORDER BY a.username", spaceId) {
            MemberInfo(it.getString(1), it.getString(2), it.getString(3))
        }
    }

    /** The owner removes someone else (a lost phone, a person who left the household). Leaving yourself is [leaveSpace]. */
    fun removeMemberAsOwner(accountId: String, spaceId: String, memberId: String) { tx { c ->
        requireOwner(c, spaceId, accountId, "remove members")
        if (memberId == accountId) throw ApiException(400, "Use leave to remove yourself")
        if (c.query("SELECT 1 FROM membership WHERE space_id = ? AND account_id = ?", spaceId, memberId) { 1 }.isEmpty()) throw ApiException(404, "Member not found")
        removeMember(c, spaceId, memberId)
    } }

    fun renameSpace(accountId: String, spaceId: String, name: String): SpaceInfo = tx { c ->
        requireOwner(c, spaceId, accountId, "rename the space")
        val n = name.trim()
        if (n.isEmpty() || n.length > 100) throw ApiException(400, "Invalid space name")
        c.exec("UPDATE space SET name = ? WHERE id = ?", n, spaceId)
        SpaceInfo(spaceId, n, "owner")
    }

    /** Deletes the space with all its synced data and photos. Phones keep their own copy. */
    fun deleteSpace(accountId: String, spaceId: String) { tx { c ->
        requireOwner(c, spaceId, accountId, "delete the space")
        for (t in listOf("row_state", "photo", "invite", "membership")) c.exec("DELETE FROM $t WHERE space_id = ?", spaceId)
        c.exec("DELETE FROM space WHERE id = ?", spaceId)
    } }

    /** Revokes every invite of the space that has not been used yet. */
    fun revokeInvites(accountId: String, spaceId: String) { tx { c ->
        requireOwner(c, spaceId, accountId, "revoke invites")
        c.exec("DELETE FROM invite WHERE space_id = ? AND used_at IS NULL", spaceId)
    } }

    private class InviteRow(val hash: String, val spaceId: String)

    private fun findInvite(c: Connection, code: String): InviteRow? {
        val hash = Security.sha256(code.trim().uppercase())
        return c.query("SELECT code_hash, space_id FROM invite WHERE code_hash = ? AND used_at IS NULL AND expires_at > ?", hash, now()) { InviteRow(it.getString(1), it.getString(2)) }.firstOrNull()
    }

    private fun consumeInvite(c: Connection, invite: InviteRow, accountId: String) {
        if (c.query("SELECT 1 FROM membership WHERE space_id = ? AND account_id = ?", invite.spaceId, accountId) { 1 }.isEmpty())
            c.exec("INSERT INTO membership (space_id, account_id, role) VALUES (?, ?, 'member')", invite.spaceId, accountId)
        c.exec("UPDATE invite SET used_at = ? WHERE code_hash = ?", now(), invite.hash)
    }

    fun acceptInvite(accountId: String, code: String): SpaceInfo = tx { c ->
        val invite = findInvite(c, code) ?: throw ApiException(400, "Invalid or expired invite code")
        consumeInvite(c, invite, accountId)
        c.query("SELECT s.id, s.name, m.role FROM space s JOIN membership m ON m.space_id = s.id WHERE s.id = ? AND m.account_id = ?", invite.spaceId, accountId) {
            SpaceInfo(it.getString(1), it.getString(2), it.getString(3))
        }.first()
    }

    // ---- sync ----

    /** Validates a change from an untrusted client. Returns an error text, or null when it is acceptable. */
    fun validate(ch: SyncChange): String? {
        if (ch.table !in Protocol.TABLES) return "${ch.id}: unknown table '${ch.table}'"
        if (!Protocol.ID_REGEX.matches(ch.id)) return "${ch.id}: invalid id"
        if (ch.updatedAt <= 0 || ch.updatedAt > now() + MAX_FUTURE_MILLIS) return "${ch.id}: updatedAt is not a plausible time"
        if (ch.deletedAt != null && ch.deletedAt!! <= 0) return "${ch.id}: invalid deletedAt"
        val row = ch.row
        if ((row["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content != ch.id) return "${ch.id}: row id does not match"
        if ((row["updatedAt"] as? JsonPrimitive)?.longOrNull != ch.updatedAt) return "${ch.id}: row updatedAt does not match"
        if (row.toString().length > MAX_ROW_CHARS) return "${ch.id}: row too large"
        // The server picks the winner from the change's deletedAt, clients apply the row's own: they must agree.
        val rowDeleted = row["deletedAt"]?.takeUnless { it is JsonNull }
        if ((rowDeleted?.let { (it as? JsonPrimitive)?.longOrNull ?: return "${ch.id}: invalid row deletedAt" }) != ch.deletedAt) return "${ch.id}: row deletedAt does not match"
        fun long(key: String): Long? = (row[key] as? JsonPrimitive)?.longOrNull
        fun badDay(key: String): Boolean = row[key]?.takeUnless { it is JsonNull }?.let { v -> long(key).let { it == null || it !in MIN_DAY..MAX_DAY } } ?: false
        fun badCurrency(): Boolean = row["currency"]?.takeUnless { it is JsonNull }?.let { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.length != 3 } ?: false
        when (ch.table) {
            "price" -> {
                val cents = long("cents")
                if (cents == null || cents !in 1..MAX_CENTS) return "${ch.id}: price needs cents between 1 and $MAX_CENTS"
                if (badDay("recordedOn") || badDay("offerEnd")) return "${ch.id}: date out of range"
                if (badCurrency()) return "${ch.id}: invalid currency"
            }
            "purchase" -> {
                val total = long("totalCents")
                if (total != null && total !in 0..MAX_CENTS) return "${ch.id}: total out of range"
                if (badDay("dateEpochDay")) return "${ch.id}: date out of range"
                if (badCurrency()) return "${ch.id}: invalid currency"
            }
            "purchase_line" -> for (k in listOf("unitCents", "lineCents")) long(k)?.let { if (it !in 0..MAX_CENTS) return "${ch.id}: $k out of range" }
        }
        return null
    }

    /**
     * Applies a push in one transaction. A change wins when it is newer than the stored row (equal timestamps: a delete
     * wins over a live row). So a delete beats an older edit, a newer edit beats an older delete, and replaying a push
     * changes nothing.
     */
    fun push(session: Session, spaceId: String, changes: List<SyncChange>): PushResponse = tx { c ->
        requireMember(c, spaceId, session.accountId)
        var accepted = 0
        var ignored = 0
        val rejected = mutableListOf<String>()
        val who by lazy { author(c, session) }
        // A no-op update takes the space's row lock, so concurrent pushes to one space run one after another.
        c.exec("UPDATE space SET last_seq = last_seq WHERE id = ?", spaceId)
        for (ch in changes) {
            val error = validate(ch)
            if (error != null) { rejected += error; continue }
            val existingRow = c.query("SELECT updated_at, deleted_at, row_json FROM row_state WHERE space_id = ? AND tbl = ? AND row_id = ?", spaceId, ch.table, ch.id) {
                Triple(it.getLong(1), it.getObject(2) != null, it.getString(3))
            }.firstOrNull()
            val existing = existingRow?.let { it.first to it.second }
            val wins = existing == null || ch.updatedAt > existing.first ||
                (ch.updatedAt == existing.first && ch.deletedAt != null && !existing.second)
            if (!wins) { ignored++; continue }
            c.exec("UPDATE space SET last_seq = last_seq + 1 WHERE id = ?", spaceId)
            val seq = c.query("SELECT last_seq FROM space WHERE id = ?", spaceId) { it.getLong(1) }.first()
            val text = json.encodeToString(JsonObject.serializer(), if (ch.table == "price") attributed(ch.row, existingRow?.third, who) else ch.row)
            if (existing == null) {
                c.exec("INSERT INTO row_state (space_id, tbl, row_id, seq, device_id, account_id, updated_at, deleted_at, row_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    spaceId, ch.table, ch.id, seq, session.deviceId, session.accountId, ch.updatedAt, ch.deletedAt, text)
            } else {
                c.exec("UPDATE row_state SET seq = ?, device_id = ?, account_id = ?, updated_at = ?, deleted_at = ?, row_json = ? WHERE space_id = ? AND tbl = ? AND row_id = ?",
                    seq, session.deviceId, session.accountId, ch.updatedAt, ch.deletedAt, text, spaceId, ch.table, ch.id)
            }
            // A deleted product, or one that no longer claims a photo, keeps no photo on the server.
            if (ch.table == "product" && (ch.deletedAt != null || ch.row["photoUpdatedAt"].let { it == null || it is JsonNull })) {
                c.exec("DELETE FROM photo WHERE space_id = ? AND product_id = ?", spaceId, ch.id)
            }
            accepted++
        }
        val cursor = c.query("SELECT last_seq FROM space WHERE id = ?", spaceId) { it.getLong(1) }.first()
        PushResponse(accepted, ignored, rejected, cursor)
    }

    /** The account name and device name of a session: what the server writes into new price rows. */
    private fun author(c: Connection, session: Session): Pair<String, String> {
        val name = c.query("SELECT username FROM account WHERE id = ?", session.accountId) { it.getString(1) }.firstOrNull() ?: ""
        val device = c.query("SELECT device_name FROM session WHERE account_id = ? AND device_id = ? ORDER BY created_at DESC", session.accountId, session.deviceId) { it.getString(1) }.firstOrNull() ?: ""
        return name to device
    }

    /**
     * Price attribution is the server's to say, not the client's: a new price row gets the pushing account and device,
     * and a later change to the row keeps the attribution it first had.
     */
    private fun attributed(row: JsonObject, previousJson: String?, who: Pair<String, String>): JsonObject {
        val previous = previousJson?.let { json.decodeFromString(JsonObject.serializer(), it) }
        val by = if (previous != null) previous["recordedBy"] else JsonPrimitive(who.first)
        val device = if (previous != null) previous["deviceName"] else JsonPrimitive(who.second)
        return JsonObject(row.toMutableMap().also { m ->
            m.remove("recordedBy"); m.remove("deviceName")
            by?.let { m["recordedBy"] = it }; device?.let { m["deviceName"] = it }
        })
    }

    fun pull(accountId: String, spaceId: String, after: Long, limit: Int): PullResponse = tx { c ->
        requireMember(c, spaceId, accountId)
        val max = limit.coerceIn(1, 1000)
        val rows = c.query("SELECT seq, device_id, tbl, row_id, updated_at, deleted_at, row_json FROM row_state WHERE space_id = ? AND seq > ? ORDER BY seq LIMIT ?", spaceId, after, max + 1) {
            val deleted = it.getObject(6)?.let { _ -> it.getLong(6) }
            PulledChange(
                it.getLong(1), it.getString(2),
                SyncChange(it.getString(3), it.getString(4), it.getLong(5), deleted, json.decodeFromString(JsonObject.serializer(), it.getString(7))),
            )
        }
        val page = rows.take(max)
        val lastSeq = c.query("SELECT last_seq FROM space WHERE id = ?", spaceId) { it.getLong(1) }.first()
        PullResponse(page, page.lastOrNull()?.seq ?: after, rows.size > max, lastSeq)
    }

    fun putPhoto(accountId: String, spaceId: String, productId: String, data: ByteArray) = tx { c ->
        requireMember(c, spaceId, accountId)
        if (!Protocol.ID_REGEX.matches(productId)) throw ApiException(400, "Invalid product id")
        if (data.isEmpty() || data.size > Protocol.MAX_PHOTO_BYTES) throw ApiException(413, "Photo must be 1 byte to 300 KB")
        // Only a JPEG is accepted (that is all the app produces).
        if (data.size < 3 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte()) throw ApiException(415, "Photo must be a JPEG")
        // Only for a product that exists in this space (a live row), so ids cannot be made up to fill storage.
        if (c.query("SELECT 1 FROM row_state WHERE space_id = ? AND tbl = 'product' AND row_id = ? AND deleted_at IS NULL", spaceId, productId) { 1 }.isEmpty())
            throw ApiException(404, "Unknown product")
        val updated = c.exec("UPDATE photo SET data = ?, updated_at = ? WHERE space_id = ? AND product_id = ?", data, now(), spaceId, productId)
        if (updated == 0) {
            val (count, bytes) = c.query("SELECT COUNT(*), COALESCE(SUM(OCTET_LENGTH(data)), 0) FROM photo WHERE space_id = ?", spaceId) { it.getLong(1) to it.getLong(2) }.first()
            if (count >= MAX_PHOTOS_PER_SPACE || bytes + data.size > MAX_PHOTO_BYTES_PER_SPACE) throw ApiException(413, "This space has reached its photo storage limit")
        }
        if (updated == 0) c.exec("INSERT INTO photo (space_id, product_id, data, updated_at) VALUES (?, ?, ?, ?)", spaceId, productId, data, now())
    }

    /** Removes a product's photo (a member can clear it; a deleted product's photo goes with its row, see [push]). */
    fun deletePhoto(accountId: String, spaceId: String, productId: String) { tx { c ->
        requireMember(c, spaceId, accountId)
        c.exec("DELETE FROM photo WHERE space_id = ? AND product_id = ?", spaceId, productId)
    } }

    fun photo(accountId: String, spaceId: String, productId: String): ByteArray? = tx { c ->
        requireMember(c, spaceId, accountId)
        c.query("SELECT data FROM photo WHERE space_id = ? AND product_id = ?", spaceId, productId) { it.getBytes(1) }.firstOrNull()
    }

    companion object {
        const val INVITE_TTL_MILLIS = 7 * 24 * 3600_000L
        const val MAX_FUTURE_MILLIS = 24 * 3600_000L
        const val MAX_ROW_CHARS = 64 * 1024
        const val SESSION_TTL_MILLIS = 90L * 24 * 3600_000
        const val TOUCH_EVERY_MILLIS = 3600_000L
        const val INVITE_KEEP_MILLIS = 7L * 24 * 3600_000
        const val MAX_PHOTOS_PER_SPACE = 5_000L
        const val MAX_PHOTO_BYTES_PER_SPACE = 500L * 1024 * 1024
        /** Bounds the app also applies when it reads rows: a date outside them would crash `LocalDate.ofEpochDay`. */
        const val MIN_DAY = -1_000_000L
        const val MAX_DAY = 1_000_000L
        const val MAX_CENTS = 100_000_000_000L
        // A valid hash of a random password, used to equalise login timing for unknown usernames.
        private val DUMMY_HASH = Security.hashPassword("dummy-password-for-timing")
    }
}
