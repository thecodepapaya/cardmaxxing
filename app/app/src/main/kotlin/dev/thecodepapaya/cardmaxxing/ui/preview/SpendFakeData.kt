package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import java.time.Instant
import java.time.LocalDate

/**
 * A busier month for the Spend screen's previews and screenshots: [FakeData] plus about twenty more synthetic spends
 * across every card, both main rails and more categories, over the seed catalog's full list of spend categories (so
 * the category sheet shows its real length). Every merchant and payee is invented; UPI references are made-up digits.
 */
object SpendFakeData {
    /** The seed catalog's spend categories (db/seeds/catalog/catalog_seed.json), in its order. */
    private val seedCategories = listOf(
        "dining" to "Dining", "education" to "Education", "entertainment" to "Movies and entertainment",
        "fuel" to "Fuel", "government" to "Government payments", "groceries" to "Groceries",
        "insurance" to "Insurance", "jewellery" to "Gold and jewellery", "online_shopping" to "Online shopping",
        "pharmacy" to "Pharmacy", "rent" to "Rent", "travel" to "Travel", "utilities" to "Utilities",
        "wallet_load" to "Wallet load", "apparel" to "Clothing", "donations" to "Donations",
        "electronics" to "Electronics", "gaming" to "Online gaming", "gift_cards" to "Gift cards",
        "healthcare" to "Healthcare", "investments" to "Investments",
        "telecom" to "Recharge and telecom", "transport" to "Cabs and transit",
        "tax" to "Tax payments", "tolls" to "Tolls and FASTag",
    ).map { (id, name) -> SpendCategory(id, name) }

    val catalog: CatalogSnapshot = FakeData.catalog.copy(spendCategories = seedCategories)

    private val pv = ParserVersion(1, 120)
    private var n = 100
    private fun src() = EventSource.Sms(RawSmsId("%064x".format(n++)), pv)

    private fun spend(id: String, card: InstrumentId, at: String, rupees: Long, paise: Long, rail: Rail, merchant: String, category: String?, upiRef: String? = null) =
        Spend(EventId("sms:$id:0"), card, Instant.parse(at), src(), Paise(rupees * 100 + paise), rail, merchant, merchant.lowercase(), category, upiRef, null)

    val extra: List<Event> = listOf(
        spend("x01", FakeData.AURORA, "2026-12-01T04:10:00Z", 2_340, 0, Rail.CARD, "HIGHWAY FUELS", "fuel"),
        spend("x02", FakeData.HARBOR, "2026-12-02T12:45:00Z", 18_999, 0, Rail.CARD, "PIXEL BAZAAR ONLINE", "online_shopping"),
        spend("x03", FakeData.SAVINGS, "2026-12-03T03:30:00Z", 1_499, 0, Rail.UPI, "CITY POWER BOARD", "utilities", "600100000101"),
        spend("x04", FakeData.AURORA, "2026-12-05T14:20:00Z", 642, 50, Rail.CARD, "BLUE KETTLE CAFE", "dining"),
        spend("x05", FakeData.COMPASS, "2026-12-06T06:05:00Z", 3_215, 40, Rail.CARD, "GREENLEAF GROCERS", "groceries"),
        spend("x06", FakeData.HARBOR, "2026-12-07T16:00:00Z", 799, 0, Rail.UPI, "REELHOUSE CINEMAS", "entertainment", "600100000102"),
        spend("x07", FakeData.SAVINGS, "2026-12-09T08:15:00Z", 180, 0, Rail.UPI, "CHAI POINT STALL", "dining", "600100000103"),
        spend("x08", FakeData.AURORA, "2026-12-10T11:00:00Z", 12_450, 0, Rail.CARD, "SKYWAY AIRLINES", "travel"),
        spend("x09", FakeData.COMPASS, "2026-12-11T09:40:00Z", 2_100, 0, Rail.CARD, "HIGHWAY FUELS", "fuel"),
        spend("x10", FakeData.HARBOR, "2026-12-12T13:25:00Z", 4_860, 75, Rail.UPI, "GREENLEAF GROCERS", "groceries", "600100000104"),
        spend("x11", FakeData.SAVINGS, "2026-12-15T05:50:00Z", 649, 0, Rail.UPI, "SKYLINE MOBILE RECHARGE", "telecom", "600100000105"),
        spend("x12", FakeData.AURORA, "2026-12-17T15:35:00Z", 1_870, 0, Rail.CARD, "SPICE ROUTE KITCHEN", "dining"),
        spend("x13", FakeData.HARBOR, "2026-12-19T10:10:00Z", 6_400, 0, Rail.CARD, "THREADS AND CO", "apparel"),
        spend("x14", FakeData.SAVINGS, "2026-12-21T12:30:00Z", 320, 0, Rail.UPI, "FRESH FRUIT CART", null, "600100000106"),
        spend("x15", FakeData.COMPASS, "2026-12-22T14:00:00Z", 1_245, 0, Rail.CARD, "SPICE ROUTE KITCHEN", "dining"),
        spend("x16", FakeData.HARBOR, "2026-12-23T03:15:00Z", 230, 0, Rail.UPI, "METRO RAIL TOPUP", "transport", "600100000107"),
        Refund(EventId("sms:x17:0"), FakeData.HARBOR, Instant.parse("2026-12-22T09:00:00Z"), src(), Paise(1_200_00), Rail.CARD,
            "THREADS AND CO", "threads and co", "apparel", null, null, false, null),
    )

    val events: List<Event> = FakeData.events + extra

    /** Payments abroad: two not in rupees yet, one whose rupees the user typed, one whose rupees the bank stated. */
    val abroad: List<Event> = listOf(
        spend("f01", FakeData.HARBOR, "2026-12-22T17:20:00Z", 0, 0, Rail.CARD, "STREAMBOX.COM", "entertainment").copy(foreign = ForeignAmount(2_500, "USD"), international = true),
        spend("f02", FakeData.AURORA, "2026-12-20T10:05:00Z", 0, 0, Rail.CARD, "CAFE LUMEN", "dining").copy(foreign = ForeignAmount(1_450, "EUR"), international = true),
        spend("f03", FakeData.HARBOR, "2026-12-20T09:05:00Z", 2_104, 55, Rail.CARD, "PIXEL CLOUD", "online_shopping").copy(foreign = ForeignAmount(2_500, "USD", RupeeSource.USER), international = true),
        spend("f04", FakeData.AURORA, "2026-12-18T09:05:00Z", 1_065, 20, Rail.CARD, "BOOKNOOK", "online_shopping").copy(foreign = ForeignAmount(999, "GBP", RupeeSource.STATED), international = true),
    )

    /** Payments abroad with no word on rupees from the bank: estimated with the card's own fee, with the default one, a refund, and one with no rate. */
    val estimated: List<Event> = listOf(
        spend("f05", FakeData.HARBOR, "2026-12-22T17:20:00Z", 0, 0, Rail.CARD, "STREAMBOX.COM", "entertainment").copy(foreign = ForeignAmount(2_500, "USD"), international = true)
            .estimated(RupeeEstimate(92_894_343, LocalDate.of(2026, 12, 22), markupBp = 350)),
        spend("f06", FakeData.AURORA, "2026-12-20T10:05:00Z", 0, 0, Rail.CARD, "CAFE LUMEN", "dining").copy(foreign = ForeignAmount(1_450, "EUR"), international = true)
            .estimated(RupeeEstimate(99_350_500, LocalDate.of(2026, 12, 18), RupeeEstimate.DEFAULT_MARKUP_BP, markupAssumed = true)),
        Refund(EventId("sms:f07:0"), FakeData.AURORA, Instant.parse("2026-12-20T09:05:00Z"), src(), Paise.ZERO, Rail.CARD, "TOKYO TOYS", "tokyo toys", "online_shopping",
            null, null, false, null, ForeignAmount(300_000, "JPY"), international = true).estimated(RupeeEstimate(573_584, LocalDate.of(2026, 12, 18), markupBp = 0)),
        spend("f08", FakeData.HARBOR, "2026-12-18T09:05:00Z", 0, 0, Rail.CARD, "PEARL SOUK", "online_shopping").copy(foreign = ForeignAmount(1_200, "KWD"), international = true),
    )

    /** One spend in every seed category, largest first, so the full breakdown shows all of them (screenshots). */
    val everyCategory: List<Event> = seedCategories.mapIndexed { i, c ->
        spend("c%02d".format(i), FakeData.AURORA, "2026-12-10T11:00:00Z", 30_000L - i * 1_100L, 0, Rail.CARD, "MERCHANT ${c.id.uppercase()}", c.id)
    }
}
