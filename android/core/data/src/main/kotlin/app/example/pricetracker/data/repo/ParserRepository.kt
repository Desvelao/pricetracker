package app.example.pricetracker.data.repo

import androidx.room.withTransaction
import app.example.pricetracker.data.db.AppDatabase
import app.example.pricetracker.data.db.ParserDao
import app.example.pricetracker.data.db.ReceiptParserEntity
import app.example.pricetracker.data.db.StoreDao
import app.example.pricetracker.domain.receipt.DateOrder
import app.example.pricetracker.domain.receipt.DecimalMark
import app.example.pricetracker.domain.receipt.ParserConfig
import app.example.pricetracker.domain.receipt.ParserMode
import app.example.pricetracker.domain.receipt.ParserTemplate
import app.example.pricetracker.domain.receipt.PriceStyle
import app.example.pricetracker.domain.receipt.QuantityStyle
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A [ParserConfig] as the JSON stored in the `receipt_parser` table, in backups and in sync rows. This is a file
 * format: renaming a field changes it, new fields need defaults, and enums travel as text so an unknown value
 * (from a newer app) falls back to the default instead of failing.
 */
object ParserConfigCodec {
    /** Longest config text accepted from a backup or from sync. */
    const val MAX_JSON_CHARS = 20_000

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private class Dto(
        val mode: String = "FRIENDLY", val storeMatch: String = "", val quantity: String = "AUTO", val price: String = "AUTO",
        val decimal: String = "AUTO", val dateOrder: String = "AUTO", val startMarker: String = "", val endMarker: String = "",
        val ignoreWords: List<String> = emptyList(), val discountWords: List<String> = emptyList(), val totalWords: List<String> = emptyList(),
        val keepBuiltIn: Boolean = true, val itemRegex: String = "", val totalRegex: String = "", val dateRegex: String = "",
        val storeRegex: String = "", val ignoreRegex: String = "", val discountRegex: String = "",
    )

    fun encode(c: ParserConfig): String = json.encodeToString(
        Dto.serializer(),
        Dto(
            c.mode.name, c.storeMatch, c.quantity.name, c.price.name, c.decimal.name, c.dateOrder.name, c.startMarker, c.endMarker,
            c.ignoreWords, c.discountWords, c.totalWords, c.keepBuiltIn, c.itemRegex, c.totalRegex, c.dateRegex, c.storeRegex,
            c.ignoreRegex, c.discountRegex,
        ),
    )

    /** Null when [text] is not a config at all. */
    fun decodeOrNull(text: String): ParserConfig? {
        if (text.length > MAX_JSON_CHARS) return null
        val d = runCatching { json.decodeFromString(Dto.serializer(), text) }.getOrNull() ?: return null
        return ParserConfig(
            mode = enumOr(d.mode, ParserMode.FRIENDLY), storeMatch = d.storeMatch, quantity = enumOr(d.quantity, QuantityStyle.AUTO),
            price = enumOr(d.price, PriceStyle.AUTO), decimal = enumOr(d.decimal, DecimalMark.AUTO), dateOrder = enumOr(d.dateOrder, DateOrder.AUTO),
            startMarker = d.startMarker, endMarker = d.endMarker, ignoreWords = d.ignoreWords, discountWords = d.discountWords,
            totalWords = d.totalWords, keepBuiltIn = d.keepBuiltIn, itemRegex = d.itemRegex, totalRegex = d.totalRegex,
            dateRegex = d.dateRegex, storeRegex = d.storeRegex, ignoreRegex = d.ignoreRegex, discountRegex = d.discountRegex,
        ).sanitized()
    }

    /** A stored config, or the generic rules when it cannot be read. */
    fun decode(text: String): ParserConfig = decodeOrNull(text) ?: ParserConfig.GENERIC

    private inline fun <reified E : Enum<E>> enumOr(name: String, default: E): E = runCatching { enumValueOf<E>(name) }.getOrDefault(default)
}

internal fun ReceiptParserEntity.toDomain() = ParserTemplate(id, name, ParserConfigCodec.decode(config))

/** Receipt parsers and which store uses which. Deleting a parser releases the stores that used it. */
@Singleton
class ParserRepository @Inject constructor(
    private val db: AppDatabase,
    private val parsers: ParserDao,
    private val stores: StoreDao,
    private val time: TimeSource,
) {
    fun observeAll(): Flow<List<ParserTemplate>> = parsers.observeActive().map { rows -> rows.map { it.toDomain() } }

    suspend fun get(id: String): ParserTemplate? = parsers.get(id)?.takeIf { it.deletedAt == null }?.toDomain()

    /** Saves a new (blank [ParserTemplate.id]) or existing parser and returns its id. */
    suspend fun save(template: ParserTemplate): String {
        val now = time.nowMillis()
        val existing = if (template.id.isBlank()) null else parsers.get(template.id)
        val id = existing?.id ?: time.newId()
        val name = template.name.trim().take(MAX_NAME).ifBlank { "Parser" }
        parsers.upsert(ReceiptParserEntity(id, name, ParserConfigCodec.encode(template.config.sanitized()), existing?.createdAt ?: now, now, null))
        return id
    }

    suspend fun delete(id: String) {
        val now = time.nowMillis()
        db.withTransaction {
            parsers.softDelete(id, now)
            stores.clearParser(id, now)
        }
    }

    /** Makes [parserId] (or the generic parser when null) the one used at [storeId]. */
    suspend fun assign(storeId: String, parserId: String?) = stores.setParser(storeId, parserId, time.nowMillis())

    private companion object { const val MAX_NAME = 80 }
}
