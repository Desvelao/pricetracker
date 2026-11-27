package app.example.pricetracker.domain

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Money is whole cents plus a currency code. Formatting and parsing follow the given locale (decimal comma included). */
object Money {

    fun format(cents: Long, currencyCode: String, locale: Locale): String {
        val format = NumberFormat.getCurrencyInstance(locale)
        val currency = runCatching { Currency.getInstance(currencyCode) }.getOrNull()
        if (currency != null) {
            format.currency = currency
            format.minimumFractionDigits = 2
            format.maximumFractionDigits = 2
        }
        return format.format(BigDecimal(cents).movePointLeft(2))
    }

    /**
     * Parses user input such as "1,15", "1.15" or "1 234,50" into cents. Returns null for empty, negative,
     * zero or unreadable text. A single separator is always the decimal mark.
     */
    fun parseCents(input: String): Long? {
        var s = input.trim().replace(Regex("[\\s\\u00A0\\u202F]"), "")
        // Digits and separators only (no sign, no exponent such as "1e999999999"), and a bounded length.
        if (s.isEmpty() || s.length > 18 || !s.all { it.isDigit() || it == '.' || it == ',' }) return null
        val lastComma = s.lastIndexOf(',')
        val lastDot = s.lastIndexOf('.')
        s = when {
            lastComma >= 0 && lastDot >= 0 ->
                if (lastComma > lastDot) s.replace(".", "").replace(',', '.') else s.replace(",", "")
            lastComma >= 0 -> if (s.count { it == ',' } == 1) s.replace(',', '.') else return null
            else -> s
        }
        val value = s.toBigDecimalOrNull() ?: return null
        if (value.signum() <= 0) return null
        val cents = value.setScale(2, RoundingMode.HALF_UP).movePointRight(2)
        // A sub-cent amount such as "0.004" rounds to zero, which is not a price.
        if (cents.signum() <= 0) return null
        return runCatching { cents.longValueExact() }.getOrNull()
    }
}
