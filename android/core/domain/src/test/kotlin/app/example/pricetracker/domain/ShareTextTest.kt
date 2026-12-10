package app.example.pricetracker.domain

import app.example.pricetracker.domain.textimport.TextImportParser
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTextTest {
    private val day = LocalDate.of(2026, 12, 5)
    private val labels = ShareLabels(
        Locale.UK, priceAt = "%1\$s at %2\$s", offer = "offer", offerUntil = "offer until %1\$s", stale = "old price",
        noPrice = "no price", lowest = "Lowest: %1\$s at %2\$s", bestSplit = "Best split: %1\$s", allAt = "All at %1\$s: %2\$s",
        spendingTitle = "Spending: %1\$s", total = "Total: %1\$s", purchases = "Purchases: %1\$d, average %2\$s",
    )
    private val money = { c: Long -> "%d.%02d €".format(c / 100, c % 100) }
    private val date = { d: LocalDate -> d.toString() }

    @Test fun priceLineWithOfferEndAndStale() {
        val row = ShareText.PriceRow("Mercadona", 105, day, isOffer = true, offerEnd = day.plusDays(5), stale = true)
        assertEquals(
            "Milk — 1.05 € at Mercadona, 2026-12-05 (offer until 2026-12-10, old price)",
            ShareText.priceLine("Milk", row, labels, money, date),
        )
        assertEquals("Milk — 1.05 € at Lidl, 2026-12-05", ShareText.priceLine("Milk", ShareText.PriceRow("Lidl", 105, day), labels, money, date))
    }

    @Test fun productPricesCheapestFirstWithUnitPrice() {
        val text = ShareText.productPrices(
            "Milk · 1 L",
            listOf(ShareText.PriceRow("Lidl", 110, day.minusDays(4)), ShareText.PriceRow("Mercadona", 105, day, isOffer = true, unitPrice = "1.05 €/L")),
            labels, money, date,
        )
        assertEquals(
            "Milk · 1 L\nLowest: 1.05 € at Mercadona\n- Mercadona: 1.05 € (1.05 €/L) · 2026-12-05 · offer\n- Lidl: 1.10 € · 2026-12-01",
            text,
        )
        assertEquals("Salt\nno price", ShareText.productPrices("Salt", emptyList(), labels, money, date))
    }

    private val rows = listOf(
        ShareText.ListRow("Milk", 2, cents = 210, store = "B"),
        ShareText.ListRow("Bread", 1, ticked = true, cents = 90, store = "A"),
        ShareText.ListRow("Apples", 1, amount = "1.5 kg", cents = 300, store = "A"),
        ShareText.ListRow("Salt", 1),
    )

    @Test fun listFormats() {
        val result = ListCalculator.calculate(
            listOf(ListItem("m", 2), ListItem("b", 1)),
            mapOf("m" to listOf(CurrentPrice("A", 110, day, false, false, "r1"), CurrentPrice("B", 105, day, false, false, "r2")),
                "b" to listOf(CurrentPrice("A", 90, day, false, false, "r3"), CurrentPrice("B", 95, day, false, false, "r4"))),
        )
        val storeNames = mapOf("A" to "Store A", "B" to "Store B"); val names = { id: String -> storeNames.getValue(id) }
        assertEquals(
            "— Weekly\n- [ ] 2 x Milk — 2.10 € · B\n- [x] Bread — 0.90 € · A\n- [ ] Apples — 1.5 kg — ≈ 3.00 € · A\n- [ ] Salt — no price\n\n" +
                "— Best split: 3.00 €\n— All at Store B: 3.05 €",
            ShareText.list("Weekly", rows, ListShareFormat.CHECKLIST_PRICES, result, labels, money, names),
        )
        assertEquals(
            "— Weekly\n- [ ] 2 x Milk\n- [x] Bread\n- [ ] Apples — 1.5 kg\n- [ ] Salt",
            ShareText.list("Weekly", rows, ListShareFormat.CHECKLIST, result, labels, money, names),
        )
        assertEquals(
            "— Weekly\n- 2 x Milk\n- Bread\n- Apples — 1.5 kg\n- Salt",
            ShareText.list("Weekly", rows, ListShareFormat.BULLETS, result, labels, money, names),
        )
    }

    @Test fun everyListFormatImportsBackAsTheSameItems() {
        for (format in ListShareFormat.entries) {
            val text = ShareText.list("Weekly", rows, format, null, labels, money) { it }
            val parsed = TextImportParser.parse(text)
            assertEquals(format.name, listOf("Milk" to 2, "Bread" to 1, "Apples" to 1, "Salt" to 1), parsed.map { it.name to it.quantity })
            if (format != ListShareFormat.BULLETS) assertEquals(listOf(false, true, false, false), parsed.map { it.checked })
        }
    }

    @Test fun storeSpendingAndPurchase() {
        assertEquals(
            "Mercadona\nsupermarket\n\n- Milk: 1.05 € · 2026-12-05 · old price",
            ShareText.store("Mercadona", listOf("supermarket", " "), listOf(ShareText.StoreRow("Milk", ShareText.PriceRow("x", 105, day, stale = true))), labels, money, date),
        )
        assertEquals(
            "Spending: December 2026\nTotal: 30.00 €\nPurchases: 3, average 10.00 €\n- A: 20.00 € (2)\n- B: 10.00 € (1)",
            ShareText.spendingMonth("December 2026", 3000, 3, listOf(ShareText.StoreSpendRow("B", 1000, 1), ShareText.StoreSpendRow("A", 2000, 2)), labels, money),
        )
        assertEquals("Spending: December 2026\nTotal: 0.00 €", ShareText.spendingMonth("December 2026", 0, 0, emptyList(), labels, money))
        assertEquals(
            "A · 5 Dec 2026\n- 2 x Milk: 2.10 €\n- 0.742 kg Apples: 1.48 €\n- Bag: 0.10 €\nTotal: 3.68 €",
            ShareText.purchase(
                "A", "5 Dec 2026",
                listOf(ShareText.PurchaseRow("Milk", "2", 210), ShareText.PurchaseRow("Apples", "0.742", 148, "kg"), ShareText.PurchaseRow("Bag", null, 10)),
                368, labels, money,
            ),
        )
    }

    @Test fun capsLongLists() {
        val many = (1..2000).map { ShareText.ListRow("item $it", 1) }
        val text = ShareText.list("Big", many, ListShareFormat.CHECKLIST, null, labels, money) { it }
        assertEquals(ShareText.MAX_LINES + 1, text.lines().size)
        assertTrue(text.length < 20_000)
    }
}
