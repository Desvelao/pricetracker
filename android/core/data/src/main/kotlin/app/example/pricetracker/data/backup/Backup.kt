package app.example.pricetracker.data.backup

import app.example.pricetracker.data.repo.AfterTrip
import app.example.pricetracker.data.repo.withAfterTrip
import androidx.room.withTransaction
import app.example.pricetracker.data.db.*
import app.example.pricetracker.data.photo.PhotoStore
import app.example.pricetracker.data.photo.ReceiptImageStore
import app.example.pricetracker.data.repo.ParserConfigCodec
import app.example.pricetracker.data.repo.TimeSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.Writer
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The backup file format. These classes ARE the file: renaming a field changes the file. New fields must have
 * defaults so older files still parse; bump [CURRENT_VERSION] when the meaning changes. Treat a file as untrusted.
 *
 * Version 1: products, stores, prices, barcodes, lists, items.
 * Version 2: adds product favourite and photo timestamp, tags, and photos (small JPEGs as Base64).
 * Version 3: adds purchases (receipts and ticked shopping lists), their lines and remembered receipt aliases.
 * Version 4: adds receipt parsers and the parser a store uses. Later additions that only added defaulted fields did
 * not bump the version: `list_item.disabled` (a skipped list line) and `product.mergedInto` (the product a merged-away
 * duplicate went into); older files simply lack them.
 * Version 5: adds `product.pricedPerUnit` (a product priced per kg, L, ... measured at the till) and `list_item.amount`
 * (the estimated amount of such a product on a list); older files get the defaults (false, no amount).
 * `shopping_list.afterTrip` (what a finished trip does with bought items) was added later the same way, and then
 * `shopping_list.afterTripOverride` (the list's own mode, null to follow the setting), which replaced it.
 * Version 6: the file is a ZIP holding `backup.json` (these classes, with [BackupFile.photos] empty),
 * `photos/<productId>.jpg` and, unless the user leaves them out, `receipts/<purchaseId>.jpg` (kept receipt photos).
 * Files of versions 1 to 5 are plain JSON and still import. `productLinks` (links from a product to a followed feed's
 * product, sync flavour) was added later as a defaulted list, without a version bump.
 */
@Serializable
data class BackupFile(
    val version: Int = CURRENT_VERSION,
    val exportedAt: Long = 0,
    val currency: String = "EUR",
    val products: List<BProduct> = emptyList(),
    val stores: List<BStore> = emptyList(),
    val prices: List<BPrice> = emptyList(),
    val barcodes: List<BBarcode> = emptyList(),
    val tags: List<BTag> = emptyList(),
    val photos: List<BPhoto> = emptyList(),
    val lists: List<BList> = emptyList(),
    val items: List<BItem> = emptyList(),
    val purchases: List<BPurchase> = emptyList(),
    val purchaseLines: List<BPurchaseLine> = emptyList(),
    val aliases: List<BAlias> = emptyList(),
    val parsers: List<BParser> = emptyList(),
    val productLinks: List<BProductLink> = emptyList(),
) {
    companion object { const val CURRENT_VERSION = 6 }
}

@Serializable data class BProduct(
    val id: String, val name: String, val brand: String? = null, val packSize: Double? = null,
    val packUnit: String? = null, val category: String? = null, val notes: String? = null,
    val favourite: Boolean = false, val photoUpdatedAt: Long? = null,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null, val mergedInto: String? = null,
    val pricedPerUnit: Boolean = false,
)
@Serializable data class BStore(
    val id: String, val name: String, val notes: String? = null,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
    val category: String? = null, val parserId: String? = null,
)
@Serializable data class BPrice(
    val id: String, val productId: String, val storeId: String, val cents: Long, val currency: String,
    val recordedOn: Long, val isOffer: Boolean = false, val offerEnd: Long? = null, val packSize: Double? = null,
    val source: String = "manual", val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
    val recordedBy: String? = null, val deviceName: String? = null,
)
@Serializable data class BBarcode(
    val id: String, val productId: String, val code: String,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)
@Serializable data class BTag(
    val id: String, val productId: String, val tag: String,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)
/** A product photo: a scaled-down JPEG, Base64 encoded (JSON files; a ZIP has image entries instead). */
@Serializable data class BPhoto(val productId: String, val data: String)
@Serializable data class BList(
    val id: String, val name: String, val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
    /** Legacy, ignored on import: see [afterTripOverride]. */
    val afterTrip: String = "SKIP",
    val afterTripOverride: String? = null,
)
@Serializable data class BItem(
    val id: String, val listId: String, val productId: String, val quantity: Int = 1, val ticked: Boolean = false,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null, val disabled: Boolean = false,
    val amount: Double? = null,
)

@Serializable data class BPurchase(
    val id: String, val storeId: String, val dateEpochDay: Long, val totalCents: Long, val currency: String = "EUR",
    val source: String = "receipt", val sourceRef: String? = null,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)
@Serializable data class BPurchaseLine(
    val id: String, val purchaseId: String, val productId: String? = null, val label: String, val quantity: Double = 1.0,
    val unitCents: Long = 0, val lineCents: Long = 0, val priceRecordId: String? = null, val sourceRef: String? = null,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)
@Serializable data class BAlias(
    val id: String, val storeId: String, val aliasKey: String, val productId: String,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)

/** A receipt parser; [config] is the ParserConfigCodec JSON. */
@Serializable data class BParser(
    val id: String, val name: String, val config: String,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)

/** A link from a product to a followed feed's product (see ProductLinkEntity). */
@Serializable data class BProductLink(
    val id: String, val localProductId: String, val sourceUser: String, val remoteProductId: String, val included: Boolean = true,
    val createdAt: Long, val updatedAt: Long, val deletedAt: Long? = null,
)

class BackupException(val reason: Reason, message: String) : Exception(message) {
    /** Lets the UI show the failure in the app language. */
    enum class Reason { NotBackup, TooNew, UnsupportedVersion, TooLarge }
}

/**
 * An opened backup: the cleaned rows, and the ZIP they came from (null for a JSON file). The images are read from
 * [archive] while importing, so the caller must keep that file until then.
 */
class LoadedBackup(
    val data: BackupFile,
    val archive: File? = null,
    val productPhotos: Int = data.photos.size,
    /** Ids of the purchases whose receipt photo is in the file. */
    val receiptPhotoIds: Set<String> = emptySet(),
)

@Singleton
class BackupRepository @Inject constructor(
    private val db: AppDatabase,
    private val photos: PhotoStore,
    private val receiptImages: ReceiptImageStore,
    private val time: TimeSource,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    /** The data and product photos as one JSON text (the format before ZIP; tests use it). The app writes [exportZip]. */
    suspend fun export(currency: String): String =
        ByteArrayOutputStream().also { out ->
            val w = out.bufferedWriter(Charsets.UTF_8)
            writeJson(w, currency, inlinePhotos = true)
            w.flush()
        }.toString(Charsets.UTF_8.name())

    /**
     * Writes the backup ZIP to [out] one row and one image at a time, so a library with thousands of photos never
     * sits in memory.
     */
    suspend fun exportZip(out: OutputStream, currency: String, includeReceiptPhotos: Boolean) = withContext(Dispatchers.IO) {
        val zip = ZipOutputStream(out.buffered())
        zip.putNextEntry(ZipEntry(JSON_ENTRY))
        val w = zip.bufferedWriter(Charsets.UTF_8)
        writeJson(w, currency, inlinePhotos = false)
        w.flush()
        zip.closeEntry()
        zip.setLevel(Deflater.NO_COMPRESSION) // JPEGs do not shrink
        suspend fun image(name: String, bytes: ByteArray?) {
            if (bytes == null) return
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
        for (row in db.products().all()) {
            if (row.photoUpdatedAt != null && row.deletedAt == null) image(productEntry(row.id), photos.readBytes(row.id))
        }
        if (includeReceiptPhotos) {
            for (id in receiptPhotoIds()) image(receiptEntry(id), receiptImages.readBytes(id))
        }
        zip.finish()
        zip.flush()
    }

    /** Purchases that have a kept receipt photo on this phone. */
    suspend fun receiptPhotoIds(): List<String> = db.purchases().idsWithPhoto().filter { receiptImages.exists(it) }

    /** Writes the same JSON object as [BackupFile] describes, one row (and one inline photo) at a time. */
    private suspend fun writeJson(w: Writer, currency: String, inlinePhotos: Boolean) {
        val compact = Json { encodeDefaults = true }
        val productRows = db.products().all()
        w.write("{\"version\":${BackupFile.CURRENT_VERSION},\"exportedAt\":${time.nowMillis()},\"currency\":${compact.encodeToString(kotlinx.serialization.serializer<String>(), currency)}")
        fun <T> array(name: String, rows: List<T>, ser: kotlinx.serialization.KSerializer<T>) {
            w.write(",\"$name\":[")
            rows.forEachIndexed { i, r -> if (i > 0) w.write(","); w.write(compact.encodeToString(ser, r)) }
            w.write("]")
        }
        array("products", productRows.map { BProduct(it.id, it.name, it.brand, it.packSize, it.packUnit, it.category, it.notes, it.favourite, it.photoUpdatedAt, it.createdAt, it.updatedAt, it.deletedAt, it.mergedInto, it.pricedPerUnit) }, BProduct.serializer())
        array("stores", db.stores().all().map { BStore(it.id, it.name, it.notes, it.createdAt, it.updatedAt, it.deletedAt, it.category, it.parserId) }, BStore.serializer())
        array("prices", db.prices().all().map { BPrice(it.id, it.productId, it.storeId, it.cents, it.currency, it.recordedOn, it.isOffer, it.offerEnd, it.packSize, it.source, it.createdAt, it.updatedAt, it.deletedAt, it.recordedBy, it.deviceName) }, BPrice.serializer())
        array("barcodes", db.products().allBarcodes().map { BBarcode(it.id, it.productId, it.code, it.createdAt, it.updatedAt, it.deletedAt) }, BBarcode.serializer())
        array("tags", db.products().allTags().map { BTag(it.id, it.productId, it.tag, it.createdAt, it.updatedAt, it.deletedAt) }, BTag.serializer())
        // Photos are read and written one at a time.
        w.write(",\"photos\":[")
        var first = true
        for (row in if (inlinePhotos) productRows else emptyList()) {
            if (row.photoUpdatedAt == null || row.deletedAt != null) continue
            val data = photos.readBase64(row.id) ?: continue
            if (!first) w.write(",")
            first = false
            w.write(compact.encodeToString(BPhoto.serializer(), BPhoto(row.id, data)))
        }
        w.write("]")
        array("lists", db.lists().allLists().map { BList(it.id, it.name, it.createdAt, it.updatedAt, it.deletedAt, it.afterTrip, it.afterTripOverride) }, BList.serializer())
        array("items", db.lists().allItems().map { BItem(it.id, it.listId, it.productId, it.quantity, it.ticked, it.createdAt, it.updatedAt, it.deletedAt, it.disabled, it.amount) }, BItem.serializer())
        array("purchases", db.purchases().allPurchases().map { BPurchase(it.id, it.storeId, it.dateEpochDay, it.totalCents, it.currency, it.source, it.sourceRef, it.createdAt, it.updatedAt, it.deletedAt) }, BPurchase.serializer())
        array("purchaseLines", db.purchases().allLines().map { BPurchaseLine(it.id, it.purchaseId, it.productId, it.label, it.quantity, it.unitCents, it.lineCents, it.priceRecordId, it.sourceRef, it.createdAt, it.updatedAt, it.deletedAt) }, BPurchaseLine.serializer())
        array("aliases", db.aliases().all().map { BAlias(it.id, it.storeId, it.aliasKey, it.productId, it.createdAt, it.updatedAt, it.deletedAt) }, BAlias.serializer())
        array("parsers", db.parsers().all().map { BParser(it.id, it.name, it.config, it.createdAt, it.updatedAt, it.deletedAt) }, BParser.serializer())
        array("productLinks", db.productLinks().all().map { it.toB() }, BProductLink.serializer())
        w.write("}")
    }

    /**
     * Opens a backup of either format and cleans its rows. Nothing is changed. Throws [BackupException] when the file
     * cannot be used. Entry names of the ZIP are never used as paths: images are looked up by the ids of kept rows.
     */
    suspend fun open(file: File): LoadedBackup = withContext(Dispatchers.IO) {
        if (!isZip(file)) {
            if (file.length() > MAX_JSON_BYTES) throw tooLarge()
            return@withContext LoadedBackup(parse(file.readText(Charsets.UTF_8)))
        }
        try {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry(JSON_ENTRY) ?: throw notBackup()
                val bytes = zip.getInputStream(entry).use { readCapped(it, MAX_JSON_BYTES) } ?: throw tooLarge()
                val data = parse(bytes.toString(Charsets.UTF_8))
                LoadedBackup(
                    data = data.copy(photos = emptyList()),
                    archive = file,
                    productPhotos = data.products.count { it.deletedAt == null && zip.getEntry(productEntry(it.id)) != null },
                    receiptPhotoIds = data.purchases.filter { it.deletedAt == null && zip.getEntry(receiptEntry(it.id)) != null }.map { it.id }.toSet(),
                )
            }
        } catch (e: IOException) { // includes ZipException: truncated or damaged
            throw notBackup()
        }
    }

    private fun isZip(file: File): Boolean = file.inputStream().use { s -> ZIP_MAGIC.all { s.read() == it } }

    /** At most [max] bytes of [input], or null when it holds more. The size a ZIP entry declares is not trusted. */
    private fun readCapped(input: InputStream, max: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > max) return null
            out.write(buf, 0, n)
        }
    }

    /** The bytes of an image entry, or null when it is missing, too large or damaged (that image is skipped). */
    private fun ZipFile.image(name: String, max: Int): ByteArray? {
        val entry = getEntry(name) ?: return null
        return try { getInputStream(entry).use { readCapped(it, max) } } catch (e: IOException) { null }
    }

    private fun notBackup() = BackupException(BackupException.Reason.NotBackup, "Not a valid backup file")
    private fun tooLarge() = BackupException(BackupException.Reason.TooLarge, "File too large")

    /** Parses and cleans a file. Throws [BackupException] with a readable message when it cannot be used. */
    fun parse(text: String): BackupFile {
        val file = try { json.decodeFromString(BackupFile.serializer(), text) } catch (e: Exception) { throw notBackup() }
        if (file.version > BackupFile.CURRENT_VERSION) throw BackupException(BackupException.Reason.TooNew, "This backup is from a newer version of the app")
        if (file.version < 1) throw BackupException(BackupException.Reason.UnsupportedVersion, "Unsupported backup version")
        return clean(file)
    }

    /** Drops rows that would corrupt data: blank ids/names, non-positive prices, dangling references, bad quantities. */
    private fun clean(f: BackupFile): BackupFile {
        // A row must have a safe id (the server's rule) and plausible times, or it could never sync and a far-future
        // updatedAt would win every later merge.
        val maxTime = time.nowMillis() + RowLimits.TIME_TOLERANCE_MILLIS
        fun ok(id: String, created: Long, updated: Long, deleted: Long?) = RowLimits.row(id, created, updated, deleted, maxTime)
        fun cap(t: String?) = t?.take(MAX_TEXT_LENGTH)
        val products = f.products.take(RowLimits.MAX_ROWS).filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.name.isNotBlank() }.distinctBy { it.id }
            .map { it.copy(name = it.name.take(MAX_TEXT_LENGTH), brand = cap(it.brand), packUnit = cap(it.packUnit), category = cap(it.category), notes = cap(it.notes)) }
        val stores = f.stores.take(RowLimits.MAX_ROWS).filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.name.isNotBlank() }.distinctBy { it.id }
            .map { it.copy(name = it.name.take(MAX_TEXT_LENGTH), notes = cap(it.notes), category = cap(it.category)) }
            .map { it.copy(parserId = it.parserId?.takeIf { id -> PARSER_ID.matches(id) }) }
        val parsers = f.parsers.filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && PARSER_ID.matches(it.id) && it.name.isNotBlank() && it.name.length <= MAX_LABEL_LENGTH && it.config.length <= ParserConfigCodec.MAX_JSON_CHARS }
            .distinctBy { it.id }
        val productIds = products.map { it.id }.toSet()
        val storeIds = stores.map { it.id }.toSet()
        val lists = f.lists.take(RowLimits.MAX_ROWS).filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.name.isNotBlank() }.distinctBy { it.id }
            .map { it.copy(name = it.name.take(MAX_TEXT_LENGTH)) }
        val listIds = lists.map { it.id }.toSet()
        val purchases = f.purchases.filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.storeId in storeIds && RowLimits.purchase(it) && it.currency.length == 3 }.distinctBy { it.id }
        val purchaseIds = purchases.map { it.id }.toSet()
        val prices = f.prices.take(RowLimits.MAX_ROWS)
            .filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && RowLimits.price(it) && it.currency.length == 3 && it.productId in productIds && it.storeId in storeIds }
            .distinctBy { it.id }
            .map { it.copy(recordedBy = cap(it.recordedBy), deviceName = cap(it.deviceName)) }
        val priceIds = prices.map { it.id }.toSet()
        return f.copy(
            currency = f.currency.takeIf { it.length == 3 } ?: "EUR",
            products = products,
            stores = stores,
            parsers = parsers,
            productLinks = f.productLinks.filter {
                ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.localProductId in productIds && RowLimits.safeId(it.remoteProductId) && it.sourceUser.length <= MAX_TEXT_LENGTH
            }.distinctBy { it.id },
            prices = prices,
            barcodes = f.barcodes.filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.code.isNotBlank() && it.code.trim().length <= MAX_TEXT_LENGTH && it.productId in productIds }
                .map { it.copy(code = it.code.trim()) }.distinctBy { it.id },
            tags = f.tags.filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.tag.isNotBlank() && it.tag.length <= MAX_TAG_LENGTH && it.productId in productIds }
                .map { it.copy(tag = it.tag.trim().lowercase()) }.distinctBy { it.id },
            photos = f.photos.filter { it.productId in productIds && it.data.isNotBlank() }.distinctBy { it.productId },
            lists = lists,
            items = f.items.filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.listId in listIds && it.productId in productIds }
                .map { it.copy(quantity = it.quantity.coerceIn(1, 9999)) }.distinctBy { it.id },
            purchases = purchases,
            purchaseLines = f.purchaseLines
                .filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.purchaseId in purchaseIds && RowLimits.purchaseLine(it) && it.label.length <= MAX_LABEL_LENGTH }
                .map { it.copy(productId = it.productId?.takeIf { id -> id in productIds }, priceRecordId = it.priceRecordId?.takeIf { id -> id in priceIds }) }.distinctBy { it.id },
            aliases = f.aliases
                .filter { ok(it.id, it.createdAt, it.updatedAt, it.deletedAt) && it.storeId in storeIds && it.productId in productIds && it.aliasKey.isNotBlank() && it.aliasKey.length <= MAX_LABEL_LENGTH }
                .distinctBy { it.id },
        )
    }

    /** Replace: erases current data (and photos), then loads the file. */
    suspend fun importReplace(file: BackupFile) = importReplace(LoadedBackup(file))

    suspend fun importReplace(backup: LoadedBackup) = withContext(Dispatchers.IO) {
        val file = backup.data
        // Opened first: if the archive cannot be read, nothing is erased.
        val zip = backup.archive?.let { ZipFile(it) }
        zip.use {
            db.withTransaction {
                // clearAllTables also wipes the sync state row; put it back first so sync stays on and the triggers
                // queue the imported rows.
                val syncState = db.sync().state() ?: SyncStateEntity(enabled = 0, applying = 0, cursor = 0)
                db.clearAllTables()
                db.sync().upsertState(syncState.copy(applying = 0))
                insertAll(file)
            }
            photos.clearAll()
            receiptImages.clearAll() // the purchases they belonged to are gone
            restorePhotos(file, zip, onlyWhenFileWon = false)
            dropMissingPhotos(file)
            restoreReceiptPhotos(backup, zip, onlyWhenFileWon = false)
        }
    }

    /**
     * Merge: rows are matched by UUID and the one with the later updatedAt wins. A delete beats an older edit
     * (a deleted row has the later updatedAt). Price records are append-only, so unknown ids are simply added.
     * A photo is restored only when the file's product row won, so it always matches the row it belongs to.
     * A receipt photo is only added where this phone has none and its purchase row equals the file's.
     */
    suspend fun importMerge(file: BackupFile) = importMerge(LoadedBackup(file))

    suspend fun importMerge(backup: LoadedBackup) = withContext(Dispatchers.IO) {
        val zip = backup.archive?.let { ZipFile(it) }
        zip.use {
            mergeRows(backup.data)
            restorePhotos(backup.data, zip, onlyWhenFileWon = true)
            dropMissingPhotos(backup.data)
            restoreReceiptPhotos(backup, zip, onlyWhenFileWon = true)
        }
    }

    private suspend fun mergeRows(file: BackupFile) {
        db.withTransaction {
            val p = db.products().all().associateBy { it.id }
            db.products().upsertAll(file.products.map { it.toEntity() }.filter { mergeWins(it.updatedAt, it.deletedAt != null, p[it.id]?.updatedAt, p[it.id]?.deletedAt != null) })
            val s = db.stores().all().associateBy { it.id }
            db.stores().upsertAll(file.stores.map { b -> StoreEntity(b.id, b.name, b.notes, b.category, b.createdAt, b.updatedAt, b.deletedAt, b.parserId) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, s[it.id]?.updatedAt, s[it.id]?.deletedAt != null) })
            val r = db.prices().all().associateBy { it.id }
            db.prices().upsertAll(file.prices.map { it.toEntity() }.filter { mergeWins(it.updatedAt, it.deletedAt != null, r[it.id]?.updatedAt, r[it.id]?.deletedAt != null) })
            val bc = db.products().allBarcodes().associateBy { it.id }
            db.products().upsertBarcodes(file.barcodes.map { b -> BarcodeEntity(b.id, b.productId, b.code, b.createdAt, b.updatedAt, b.deletedAt) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, bc[it.id]?.updatedAt, bc[it.id]?.deletedAt != null) })
            val t = db.products().allTags().associateBy { it.id }
            db.products().upsertTags(file.tags.map { b -> TagEntity(b.id, b.productId, b.tag, b.createdAt, b.updatedAt, b.deletedAt) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, t[it.id]?.updatedAt, t[it.id]?.deletedAt != null) })
            val l = db.lists().allLists().associateBy { it.id }
            db.lists().upsertLists(file.lists.map { it.toEntity() }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, l[it.id]?.updatedAt, l[it.id]?.deletedAt != null) })
            val i = db.lists().allItems().associateBy { it.id }
            db.lists().upsertItems(file.items.map { b -> ListItemEntity(b.id, b.listId, b.productId, b.quantity, b.ticked, b.createdAt, b.updatedAt, b.deletedAt, b.disabled, b.amount?.takeIf { it.isFinite() && it > 0 }?.coerceAtMost(9999.0)) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, i[it.id]?.updatedAt, i[it.id]?.deletedAt != null) })
            val pu = db.purchases().allPurchases().associateBy { it.id }
            // A kept receipt photo is not in the file, so a winning file row keeps this phone's photo timestamp.
            db.purchases().upsertAll(file.purchases.map { it.toEntity(pu[it.id]?.photoUpdatedAt) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, pu[it.id]?.updatedAt, pu[it.id]?.deletedAt != null) })
            val pl = db.purchases().allLines().associateBy { it.id }
            db.purchases().upsertLines(file.purchaseLines.map { it.toEntity() }.filter { mergeWins(it.updatedAt, it.deletedAt != null, pl[it.id]?.updatedAt, pl[it.id]?.deletedAt != null) })
            val al = db.aliases().all().associateBy { it.id }
            db.aliases().upsertAll(file.aliases.map { b -> ReceiptAliasEntity(b.id, b.storeId, b.aliasKey, b.productId, b.createdAt, b.updatedAt, b.deletedAt) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, al[it.id]?.updatedAt, al[it.id]?.deletedAt != null) })
            val pa = db.parsers().all().associateBy { it.id }
            db.parsers().upsertAll(file.parsers.map { b -> ReceiptParserEntity(b.id, b.name, b.config, b.createdAt, b.updatedAt, b.deletedAt) }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, pa[it.id]?.updatedAt, pa[it.id]?.deletedAt != null) })
            val pk = db.productLinks().all().associateBy { it.id }
            db.productLinks().upsertAll(file.productLinks.map { it.toEntity() }
                .filter { mergeWins(it.updatedAt, it.deletedAt != null, pk[it.id]?.updatedAt, pk[it.id]?.deletedAt != null) })
        }
    }

    private suspend fun insertAll(file: BackupFile) {
        db.products().upsertAll(file.products.map { it.toEntity() })
        db.stores().upsertAll(file.stores.map { b -> StoreEntity(b.id, b.name, b.notes, b.category, b.createdAt, b.updatedAt, b.deletedAt, b.parserId) })
        db.prices().upsertAll(file.prices.map { it.toEntity() })
        db.products().upsertBarcodes(file.barcodes.map { b -> BarcodeEntity(b.id, b.productId, b.code, b.createdAt, b.updatedAt, b.deletedAt) })
        db.products().upsertTags(file.tags.map { b -> TagEntity(b.id, b.productId, b.tag, b.createdAt, b.updatedAt, b.deletedAt) })
        db.lists().upsertLists(file.lists.map { it.toEntity() })
        db.lists().upsertItems(file.items.map { b -> ListItemEntity(b.id, b.listId, b.productId, b.quantity, b.ticked, b.createdAt, b.updatedAt, b.deletedAt, b.disabled, b.amount?.takeIf { it.isFinite() && it > 0 }?.coerceAtMost(9999.0)) })
        db.purchases().upsertAll(file.purchases.map { it.toEntity(null) })
        db.purchases().upsertLines(file.purchaseLines.map { it.toEntity() })
        db.aliases().upsertAll(file.aliases.map { b -> ReceiptAliasEntity(b.id, b.storeId, b.aliasKey, b.productId, b.createdAt, b.updatedAt, b.deletedAt) })
        db.parsers().upsertAll(file.parsers.map { b -> ReceiptParserEntity(b.id, b.name, b.config, b.createdAt, b.updatedAt, b.deletedAt) })
        db.productLinks().upsertAll(file.productLinks.map { it.toEntity() })
    }

    /** Product photos come from the ZIP's image entries, or from the Base64 list of a JSON file. */
    private suspend fun restorePhotos(file: BackupFile, zip: ZipFile?, onlyWhenFileWon: Boolean) {
        val inline = file.photos.associate { it.productId to it.data }
        for (row in file.products) {
            if (zip == null && row.id !in inline) continue
            if (zip != null && zip.getEntry(productEntry(row.id)) == null) continue
            if (onlyWhenFileWon) {
                // The database row equals the file's row exactly when the file's row won the merge.
                val local = db.products().get(row.id) ?: continue
                if (local.updatedAt != row.updatedAt || local.photoUpdatedAt != row.photoUpdatedAt) continue
            }
            if (zip == null) photos.writeBase64(row.id, inline.getValue(row.id))
            else zip.image(productEntry(row.id), PhotoStore.MAX_BYTES)?.let { photos.writeBytes(row.id, it) }
        }
    }

    private suspend fun restoreReceiptPhotos(backup: LoadedBackup, zip: ZipFile?, onlyWhenFileWon: Boolean) {
        if (zip == null) return
        val local = db.purchases().allPurchases().associateBy { it.id }
        for (row in backup.data.purchases) {
            if (row.id !in backup.receiptPhotoIds || receiptImages.exists(row.id)) continue
            val current = local[row.id]?.takeIf { it.deletedAt == null } ?: continue
            // Removing a photo gives the row a later updatedAt, so a merge does not bring it back.
            if (onlyWhenFileWon && current.updatedAt != row.updatedAt) continue
            zip.image(receiptEntry(row.id), ReceiptImageStore.MAX_BYTES)?.let { receiptImages.restore(row.id, it) }
        }
    }

    /** A product row that claims a photo whose file did not arrive (or was invalid) is set back to "no photo". */
    private suspend fun dropMissingPhotos(file: BackupFile) {
        // Only products this file touched: a row pulled by sync may claim a photo that is still downloading. The
        // cleared row gets a new updatedAt so sync carries the correction to the other devices.
        val inFile = file.products.map { it.id }.toSet()
        val now = time.nowMillis()
        for (row in db.products().all()) {
            if (row.id in inFile && row.photoUpdatedAt != null && !photos.exists(row.id)) db.products().setPhoto(row.id, null, now)
        }
    }

    private fun BProduct.toEntity() = ProductEntity(
        id = id, name = name, brand = brand, packSize = packSize, packUnit = packUnit, category = category, notes = notes,
        favourite = favourite, photoUpdatedAt = photoUpdatedAt, createdAt = createdAt, updatedAt = updatedAt, deletedAt = deletedAt,
        mergedInto = mergedInto?.takeIf { RowLimits.safeId(it) }, pricedPerUnit = pricedPerUnit,
    )

    private fun BPurchase.toEntity(photoUpdatedAt: Long?) = PurchaseEntity(
        id, storeId, dateEpochDay, totalCents, currency, source, sourceRef, photoUpdatedAt, createdAt, updatedAt, deletedAt,
    )

    private fun BPurchaseLine.toEntity() = PurchaseLineEntity(
        id, purchaseId, productId, label, quantity, unitCents, lineCents, priceRecordId, sourceRef, createdAt, updatedAt, deletedAt,
    )

    private fun BPrice.toEntity() = PriceRecordEntity(
        id, productId, storeId, cents, currency, recordedOn, isOffer, offerEnd, packSize, source, createdAt, updatedAt, deletedAt,
        recordedBy, deviceName,
    )

    private companion object {
        /** Upper bound for the data JSON (a whole file in the old format, `backup.json` in a ZIP). */
        const val MAX_JSON_BYTES = 32 * 1024 * 1024
        const val JSON_ENTRY = "backup.json"
        val ZIP_MAGIC = listOf(0x50, 0x4B, 0x03, 0x04)
        fun productEntry(id: String) = "photos/$id.jpg"
        fun receiptEntry(id: String) = "receipts/$id.jpg"
        const val MAX_TAG_LENGTH = 64; const val MAX_LABEL_LENGTH = 200; const val MAX_TEXT_LENGTH = 200
        val PARSER_ID = Regex("[A-Za-z0-9_-]{1,64}")
    }
}

internal fun BList.toEntity() = ShoppingListEntity(id, name, createdAt, updatedAt, deletedAt)
    .withAfterTrip(AfterTrip.ofOrNull(afterTripOverride))

internal fun BProductLink.toEntity() = ProductLinkEntity(id, localProductId, sourceUser, remoteProductId, included, createdAt, updatedAt, deletedAt)
internal fun ProductLinkEntity.toB() = BProductLink(id, localProductId, sourceUser, remoteProductId, included, createdAt, updatedAt, deletedAt)
