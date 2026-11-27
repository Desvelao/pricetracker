package app.example.pricetracker.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The sync wire format (API version 1, paths under `/v1`). Shared by the server and the Android `sync` flavour.
 * Rows travel as opaque JSON objects: the server only reads `id`, `updatedAt` and `deletedAt` from them, so adding a
 * column to an app table never needs a server change. New fields here need defaults.
 */
object Protocol {
    const val API_VERSION = 1
    /** Tables that sync. Anything else is rejected by the server. */
    val TABLES = setOf(
        "product", "store", "price", "barcode", "tag", "list", "item",
        "purchase", "purchase_line", "alias", "parser",
    )
    const val MAX_CHANGES_PER_PUSH = 500
    const val MAX_PHOTO_BYTES = 300 * 1024
    val ID_REGEX = Regex("[A-Za-z0-9_-]{1,64}")
}

@Serializable data class SyncChange(
    val table: String,
    val id: String,
    val updatedAt: Long,
    val deletedAt: Long? = null,
    val row: JsonObject,
)

/** [inviteCode] lets a new person register on a server closed to open sign-up; they join that space. */
@Serializable data class RegisterRequest(val username: String, val password: String, val deviceName: String, val deviceId: String, val inviteCode: String? = null)
@Serializable data class LoginRequest(val username: String, val password: String, val deviceName: String, val deviceId: String)
@Serializable data class ChangePasswordRequest(val oldPassword: String, val newPassword: String)
/** Asks to delete the signed-in account; the password confirms it. */
@Serializable data class DeleteAccountRequest(val password: String)
@Serializable data class AuthResponse(val token: String, val accountId: String, val username: String)

@Serializable data class SpaceInfo(val id: String, val name: String, val role: String)
@Serializable data class CreateSpaceRequest(val name: String)
@Serializable data class SpacesResponse(val spaces: List<SpaceInfo>)
@Serializable data class MemberInfo(val accountId: String, val username: String, val role: String)
@Serializable data class MembersResponse(val members: List<MemberInfo>)
@Serializable data class RenameSpaceRequest(val name: String)
@Serializable data class InviteResponse(val code: String, val expiresAt: Long)
@Serializable data class AcceptInviteRequest(val code: String)

@Serializable data class PushRequest(val changes: List<SyncChange>)
/** [accepted] won or were new; [ignored] lost to a newer row already on the server; [rejected] were invalid. */
@Serializable data class PushResponse(val accepted: Int, val ignored: Int, val rejected: List<String> = emptyList(), val cursor: Long)

/** [changes] are the rows after the requested cursor, each carrying who wrote it. */
@Serializable data class PulledChange(val seq: Long, val deviceId: String, val change: SyncChange)
/** [lastSeq] is the space's newest sequence number; a client cursor above it means the server was restored from an older backup. Null from older servers. */
@Serializable data class PullResponse(val changes: List<PulledChange>, val cursor: Long, val hasMore: Boolean, val lastSeq: Long? = null)

@Serializable data class ErrorResponse(val error: String)
