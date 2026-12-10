package app.example.pricetracker.ui

import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.example.pricetracker.R
import app.example.pricetracker.Snapshot
import app.example.pricetracker.domain.CurrentPrice
import app.example.pricetracker.domain.Money
import app.example.pricetracker.domain.PriceRecord
import app.example.pricetracker.domain.PriceResolver
import app.example.pricetracker.domain.Product
import app.example.pricetracker.domain.ShareLabels
import app.example.pricetracker.domain.ShareText
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Opens the system share sheet with [text] (which also offers Copy). Only an intent to other apps: no permission and
 * no network, so the offline flavour has it too.
 */
fun Context.shareText(title: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
        .putExtra(Intent.EXTRA_SUBJECT, title)
        .putExtra(Intent.EXTRA_TITLE, title)
    startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** The top-bar share button used by every screen that shares as text. */
@Composable
fun ShareTextButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Filled.Share, stringResource(R.string.share_as_text)) }
}

/** Builds shared text from the app's types, with the screen's locale and the installation's currency. */
class ShareTexts(private val context: Context, val locale: Locale, currency: String) {
    val labels = ShareLabels(
        locale,
        priceAt = context.getString(R.string.share_price_at), offer = context.getString(R.string.offer),
        offerUntil = context.getString(R.string.share_offer_until), stale = context.getString(R.string.stale),
        noPrice = context.getString(R.string.share_no_price), lowest = context.getString(R.string.share_lowest),
        bestSplit = context.getString(R.string.share_best_split), allAt = context.getString(R.string.share_all_at),
        spendingTitle = context.getString(R.string.share_spending_title), total = context.getString(R.string.share_total),
        purchases = context.getString(R.string.share_purchases),
    )
    val money: (Long) -> String = { Money.format(it, currency, locale) }
    private val dateFormat = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    val date: (LocalDate) -> String = { dateFormat.format(it) }

    fun amount(value: Double): String = formatAmount(value, locale)

    /** "Milk · Brand · 1 L", or "Apples · price per kg" for a product priced per unit of measure. */
    fun productTitle(p: Product): String = listOfNotNull(
        p.name,
        p.brand?.takeIf { it.isNotBlank() },
        when {
            p.pricedPerUnit -> context.getString(R.string.share_priced_per, unitLabel(p.packUnit))
            p.packSize != null -> amount(p.packSize!!) + " " + unitLabel(p.packUnit)
            else -> null
        },
    ).joinToString(" · ")

    private fun unitPrice(cents: Long, packSize: Double?, p: Product): String? =
        if (p.pricedPerUnit) null
        else PriceResolver.unitPriceCents(cents, packSize ?: p.packSize, p.packUnit)
            ?.let { context.getString(R.string.unit_price, money(it.cents), it.perUnit) }

    fun row(snap: Snapshot, p: Product, c: CurrentPrice) =
        ShareText.PriceRow(snap.storeName(c.storeId), c.cents, c.recordedOn, c.isOffer, c.offerEnd, c.stale, unitPrice(c.cents, c.packSize, p))

    fun row(snap: Snapshot, p: Product, r: PriceRecord) =
        ShareText.PriceRow(snap.storeName(r.storeId), r.cents, r.recordedOn, r.isOffer, r.offerEnd, unitPrice = unitPrice(r.cents, r.packSize, p))

    /** A product's current prices at every store. */
    fun product(snap: Snapshot, p: Product): String =
        ShareText.productPrices(productTitle(p), snap.currentByProduct[p.id].orEmpty().map { row(snap, p, it) }, labels, money, date)

    /** The price just entered on Add price, as one line. */
    fun newPrice(
        snap: Snapshot, p: Product, storeId: String, cents: Long, day: LocalDate, isOffer: Boolean, offerEnd: LocalDate?, packSize: Double?,
    ): String = ShareText.priceLine(
        p.name,
        ShareText.PriceRow(snap.storeName(storeId), cents, day, isOffer, offerEnd.takeIf { isOffer }, unitPrice = unitPrice(cents, packSize, p)),
        labels, money, date,
    )

    /** One line per price record, newest first. */
    fun records(snap: Snapshot, p: Product, records: List<PriceRecord>): String =
        records.sortedByDescending { it.recordedOn }.take(ShareText.MAX_LINES)
            .joinToString("\n") { ShareText.priceLine(p.name, row(snap, p, it), labels, money, date) }
}

@Composable
fun rememberShareTexts(currency: String): ShareTexts {
    val context = LocalContext.current
    val locale = currentLocale()
    return remember(context, locale, currency) { ShareTexts(context, locale, currency) }
}
