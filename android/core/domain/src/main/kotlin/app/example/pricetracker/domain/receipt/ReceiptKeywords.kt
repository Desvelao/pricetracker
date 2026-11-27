package app.example.pricetracker.domain.receipt

import java.text.Normalizer

/**
 * Words that tell receipt lines apart. English and Spanish, plus a few German ones. All patterns are matched
 * against text that went through [fold] (lower case, accents removed), with word boundaries so that an item such
 * as "BASE PIZZA" is not mistaken for a tax table. To support another language, add its words here and a fixture
 * under `core/domain/src/test/resources/receipts/`.
 */
object ReceiptKeywords {
    /** Lower case and strip accents: "Descripción" -> "descripcion". */
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    /** A line that carries the amount to pay. */
    val total = Regex("""\b(total|importe total|amount due|balance due|to pay|a pagar|summe|gesamt|gesamtbetrag|betrag)\b""")

    /** Lines that contain "total" but are not the amount to pay (subtotals, tax and discount totals). */
    val notTotal = Regex(
        """\b(sub ?total|sub total|dto|descuentos?|discounts?|ahorro|savings?|puntos|points)\b|\b(iva|vat|tax|mwst|ust)\b(?!\s*incl)""",
    )

    /** Everything that is clearly not an item: tax tables, payment, contact and legal text, thank-yous. */
    val ignore = Regex(
        """\b(iva|igic|vat|tax|mwst|ust|impuestos?|base imponible|base imp|cuota|tarjeta|card|visa|mastercard|maestro|contactless|""" +
            """cambio|change|entregado|efectivo|cash|tendered|nif|cif|tel|telf|telefono|phone|fax|www|http|https|factura|invoice|""" +
            """ticket|albaran|gracias|thank|thanks|vuelva|iban|puntos|points|saldo|autoriz\w*|auth\w*|terminal|tpv|comercio|""" +
            """merchant|operacion|subtotal|sub total|rueckgeld|ruckgeld|karte)\b""",
    )

    /** "Description  Qty  Price  Amount" style header rows. */
    val columnHeader = Regex(
        """\b(descripcion|description|item|articulo|article|producto|product)\b.*\b(importe|amount|precio|price|qty|cant|total|uds?)\b""",
    )

    /** A discount line when it starts with one of these (a negative amount is always a discount). */
    val discountStart = Regex(
        """^\W*(dto|desc|descuento|oferta|promo|promocion|discount|offer|coupon|cupon|rebaja|voucher|ahorro|saving|savings|rabatt|aktion)\b""",
    )

    /** "€/kg" style marker that says the price on a weighed line is per unit of weight. */
    val perUnitMarker = Regex("""/\s?(kg|kgs|l|lt|g)\b""")

    /** Legal suffixes dropped from a store name ("MERCADONA, S.A." -> "MERCADONA"). */
    val legalSuffix = Regex(
        """[,\s]*\b(s\.?\s?a\.?|s\.?\s?l\.?u?\.?|ltd\.?|inc\.?|gmbh|llc|plc)\s*$""",
        RegexOption.IGNORE_CASE,
    )

    val months: Map<String, Int> = mapOf(
        "ene" to 1, "jan" to 1, "enero" to 1, "january" to 1, "feb" to 2, "febrero" to 2, "february" to 2,
        "mar" to 3, "marzo" to 3, "march" to 3, "abr" to 4, "apr" to 4, "abril" to 4, "april" to 4,
        "may" to 5, "mayo" to 5, "jun" to 6, "junio" to 6, "june" to 6, "jul" to 7, "julio" to 7, "july" to 7,
        "ago" to 8, "aug" to 8, "agosto" to 8, "august" to 8, "sep" to 9, "sept" to 9, "set" to 9,
        "septiembre" to 9, "september" to 9, "oct" to 10, "octubre" to 10, "october" to 10,
        "nov" to 11, "noviembre" to 11, "november" to 11, "dic" to 12, "dec" to 12, "diciembre" to 12, "december" to 12,
    )
}
