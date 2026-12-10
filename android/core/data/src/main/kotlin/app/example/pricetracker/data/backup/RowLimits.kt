package app.example.pricetracker.data.backup

/**
 * Bounds for numbers in rows that come from outside (backup files, sync). A date outside the range makes
 * `LocalDate.ofEpochDay` throw while reading rows back, and a huge amount overflows totals, so such rows are dropped
 * on the way in. Backup `clean()` and sync (`SyncCodec`) share these.
 */
object RowLimits {
    const val MIN_DAY = -1_000_000L
    const val MAX_DAY = 1_000_000L
    /** 1 000 000 000.00 in cents: far above any shelf price, far below a Long overflow when summed. */
    const val MAX_CENTS = 100_000_000_000L
    const val MAX_QUANTITY = 1_000_000.0
    /** How far ahead of this phone's clock a row's time may be (the same 24 h the server allows). */
    const val TIME_TOLERANCE_MILLIS = 24 * 3600_000L
    /** Ids the sync server accepts, and the only ones safe as file names (photos). */
    val ID_REGEX = Regex("[A-Za-z0-9_-]{1,64}")

    /** Rows per table accepted from one backup file. */
    const val MAX_ROWS = 200_000

    /** A safe id (the server's rule) and plausible times, all in epoch millis up to [maxTime]. */
    fun row(id: String, created: Long, updated: Long, deleted: Long?, maxTime: Long) =
        ID_REGEX.matches(id) && updated in 1..maxTime && created in 0..maxTime && (deleted?.let { it in 0..maxTime } ?: true)

    fun safeId(id: String) = ID_REGEX.matches(id)

    fun day(d: Long) = d in MIN_DAY..MAX_DAY
    fun cents(c: Long) = c in 0..MAX_CENTS

    fun price(b: BPrice) =
        b.cents in 1..MAX_CENTS && day(b.recordedOn) && (b.offerEnd?.let(::day) ?: true) &&
            (b.packSize?.let { it.isFinite() && it > 0 } ?: true)

    fun purchase(b: BPurchase) = cents(b.totalCents) && day(b.dateEpochDay)

    fun purchaseLine(b: BPurchaseLine) =
        b.quantity.isFinite() && b.quantity in 0.0..MAX_QUANTITY && cents(b.unitCents) && cents(b.lineCents)
}

/**
 * The merge rule of backup merge (sync merges per field on the server instead): the later `updatedAt` wins, and with equal
 * timestamps a delete beats a live row. [localUpdated] is null when the row does not exist locally.
 */
fun mergeWins(newUpdated: Long, newDeleted: Boolean, localUpdated: Long?, localDeleted: Boolean): Boolean =
    localUpdated == null || newUpdated > localUpdated || (newUpdated == localUpdated && newDeleted && !localDeleted)
