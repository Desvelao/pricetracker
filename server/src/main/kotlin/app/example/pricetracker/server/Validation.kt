package app.example.pricetracker.server

import dev.synckit.server.dsl.RecordData
import dev.synckit.server.dsl.ValidationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * What the server enforces on pushed records (the client is never trusted). Validators see the merged record.
 * Payloads are the app's backup `B*` rows as JSON. `updatedAt` and `deletedAt` are app fields (backup merge,
 * soft delete); synckit's own merge decides conflicts.
 */
object Validation {
    const val MAX_CENTS = 100_000_000_000L
    const val MAX_PAYLOAD_CHARS = 64 * 1024
    const val MAX_FUTURE_MILLIS = 24 * 3_600_000L
    /** Epoch days, about ±2700 years: anything outside is a broken client. */
    val DAY_RANGE = -1_000_000L..1_000_000L

    /** Every type. `updatedAt` is optional so generic clients (the conformance suite) can push. */
    fun common(r: RecordData, now: Long = System.currentTimeMillis()) {
        check(r.fields.toString().length <= MAX_PAYLOAD_CHARS, r, "record too large")
        optionalLong(r, "updatedAt")?.let { check(it > 0 && it <= now + MAX_FUTURE_MILLIS, r, "updatedAt is not a plausible time") }
        optionalLong(r, "deletedAt")?.let { check(it > 0, r, "invalid deletedAt") }
    }

    fun price(r: RecordData) {
        val cents = r.longOrNull("cents")
        check(cents != null && cents in 1..MAX_CENTS, r, "cents must be between 1 and $MAX_CENTS")
        day(r, "recordedOn")
        day(r, "offerEnd")
        currency(r)
    }

    fun purchase(r: RecordData) {
        optionalLong(r, "totalCents")?.let { check(it in 0..MAX_CENTS, r, "totalCents out of range") }
        day(r, "dateEpochDay")
        currency(r)
    }

    fun purchaseLine(r: RecordData) {
        for (k in listOf("unitCents", "lineCents")) optionalLong(r, k)?.let { check(it in 0..MAX_CENTS, r, "$k out of range") }
    }

    /** A link from a local product to a followed feed's product. */
    fun productLink(r: RecordData) {
        if (has(r, "deletedAt")) return
        for (k in listOf("localProductId", "remoteProductId")) {
            val v = r.stringOrNull(k)
            check(v != null && ID.matches(v), r, "$k must be an id")
        }
        r.stringOrNull("sourceUser")?.let { check(it.length <= 64, r, "sourceUser too long") }
    }

    private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    private fun has(r: RecordData, key: String) = r[key].let { it != null && it !is JsonNull }

    /** A present, non-null field must be a whole number (null when absent or null). */
    private fun optionalLong(r: RecordData, key: String): Long? {
        val v = r[key] ?: return null
        if (v is JsonNull) return null
        return r.longOrNull(key) ?: fail(r, "$key must be an integer")
    }

    /** The account's shared settings (type `prefs`, one record per account in its personal space). */
    fun prefs(r: RecordData) {
        r["currency"]?.takeIf { it !is JsonNull }?.let { v ->
            val code = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
            check(code != null && CURRENCY.matches(code), r, "currency must be a 3-letter code")
        }
        optionalLong(r, "staleDays")?.let { check(it in 1..3650, r, "staleDays out of range") }
        r["defaultAfterTrip"]?.takeIf { it !is JsonNull }?.let { v ->
            check((v as? JsonPrimitive)?.takeIf { it.isString }?.content in AFTER_TRIP, r, "defaultAfterTrip must be KEEP, SKIP or DELETE")
        }
    }
    private val CURRENCY = Regex("^[A-Z]{3}$")
    private val AFTER_TRIP = setOf("KEEP", "SKIP", "DELETE")

    private fun day(r: RecordData, key: String) {
        optionalLong(r, key)?.let { check(it in DAY_RANGE, r, "$key out of range") }
    }

    private fun currency(r: RecordData) {
        val v = r["currency"] ?: return
        if (v is JsonNull) return
        check((v as? JsonPrimitive)?.takeIf { it.isString }?.content?.length == 3, r, "currency must be a 3-letter code")
    }

    private fun check(ok: Boolean, r: RecordData, message: String) { if (!ok) fail(r, message) }

    private fun fail(r: RecordData, message: String): Nothing = throw ValidationException("${r.type}.${r.id}: $message")
}
