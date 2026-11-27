package app.example.pricetracker.domain

import java.math.BigDecimal
import java.util.Locale

/**
 * Price history as CSV for a spreadsheet: one row per record, newest first as given. The format is machine
 * friendly, not locale friendly: ISO dates and `.` as the decimal mark, whatever the device locale is.
 * Quoting follows RFC 4180. Text cells that start with `=`, `+`, `-`, `@`, tab or CR get a leading `'`, so a
 * product named `=HYPERLINK(...)` cannot run as a formula when the file is opened.
 */
object CsvExporter {
    val HEADER = listOf(
        "date", "product", "brand", "category", "tags", "store", "price", "currency",
        "offer", "offer_end", "pack_size", "pack_unit", "unit_price", "per_unit", "source",
    )

    fun toCsv(
        records: List<PriceRecord>,
        products: Map<String, Product>,
        stores: Map<String, Store>,
    ): String {
        val out = StringBuilder()
        out.append(HEADER.joinToString(",")).append("\r\n")
        for (r in records) {
            val p = products[r.productId] ?: continue
            val s = stores[r.storeId] ?: continue
            val pack = r.packSize ?: p.packSize
            val unit = PriceResolver.unitPriceCents(r.cents, pack, p.packUnit)
            val row = listOf(
                r.recordedOn.toString(),
                text(p.name), text(p.brand), text(p.category), text(p.tags.joinToString(";")),
                text(s.name),
                money(r.cents), text(r.currency),
                if (r.isOffer) "yes" else "no",
                r.offerEnd?.toString() ?: "",
                pack?.takeIf { it.isFinite() }?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() } ?: "",
                text(p.packUnit),
                unit?.let { money(it.cents) } ?: "",
                unit?.perUnit?.let(::text) ?: "",
                text(r.source),
            )
            out.append(row.joinToString(",") { quote(it) }).append("\r\n")
        }
        return out.toString()
    }

    private fun money(cents: Long) = String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100)

    /** Neutralise spreadsheet formulas in free text. */
    private fun text(value: String?): String {
        val v = value ?: return ""
        return if (v.isNotEmpty() && v[0] in "=+-@\t\r") "'$v" else v
    }

    private fun quote(cell: String): String =
        if (cell.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + cell.replace("\"", "\"\"") + "\"" else cell
}
