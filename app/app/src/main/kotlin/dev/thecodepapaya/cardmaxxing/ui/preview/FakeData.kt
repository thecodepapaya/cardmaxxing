package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceBasis
import dev.thecodepapaya.cardmaxxing.core.model.BalanceEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BenefitPeriod
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementContribution
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementTotal
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.GateProgress
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.RuleShape
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.StatementGenerated
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CardProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Citation
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Issuer
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Lounge
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeAccessEntry
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDocument
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungePlace
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Product
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProductStatus
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProgrammeOperator
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendCategory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.ui.source.ReviewEntry
import java.time.Instant
import java.time.LocalDate

/**
 * Synthetic data for Compose previews and UI unit tests. Every bank, card, merchant and message is invented
 * (the fictional issuers of docs/specs/fixtures); no personal data.
 */
object FakeData {
    val NOW: Instant = Instant.parse("2026-12-23T06:30:00Z")
    val TODAY: LocalDate = LocalDate.of(2026, 12, 23)

    val AURORA = InstrumentId("card-a")
    val HARBOR = InstrumentId("card-h")
    val COMPASS = InstrumentId("card-d")
    val SAVINGS = InstrumentId("acct-s")
    val NEW_CARD = InstrumentId("card-new")

    private fun rule(id: String, product: String, type: BenefitType, title: String, period: PeriodType, quota: Int?, gate: SpendGate?) = BenefitRule(
        id = id, series = id.substringBeforeLast(".v"), productId = product, benefitType = type, title = title, period = period,
        quota = quota, spendGate = gate, earn = null, cap = null, eligibleCategories = emptyList(), eligibleMerchants = emptyList(),
        excludedCategories = emptyList(), upiSpendCounts = true, delivery = Delivery.SWIPE, rewardDescription = null,
        effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null,
        citations = listOf(
            Citation("$product-terms", tier = 1, url = "https://bank.example/terms/$product", documentSha256 = "0".repeat(64),
                quote = title, retrievedAt = Instant.parse("2026-12-12T21:00:00Z")),
        ),
    )

    private fun product(id: String, issuer: String, name: String, kind: ProductKind, network: Network, upi: Boolean = false) = Product(
        id = id, issuerId = issuer, name = "$name Card", shortName = name, kind = kind, network = network, digitalOnly = false,
        upiCapable = upi, coBrand = null, status = ProductStatus.ACTIVE, aliases = emptyList(), citations = emptyList(),
    )

    val catalog = CatalogSnapshot(
        schemaVersion = 1,
        snapshotVersion = 42,
        generatedAt = Instant.parse("2026-12-22T21:05:00Z"),
        issuers = listOf(
            Issuer("nwb", "Northwind Bank Ltd", "Northwind", 18, citations = emptyList()),
            Issuer("lsb", "Lakeshore Bank Ltd", "Lakeshore", 20, citations = emptyList()),
            Issuer("mrb", "Meridian Bank Ltd", "Meridian", null, citations = emptyList()),
        ),
        products = listOf(
            product("nwb-aurora-credit", "nwb", "Northwind Aurora Credit", ProductKind.CREDIT, Network.VISA),
            product("nwb-pulse-upi-credit", "nwb", "Northwind Pulse UPI", ProductKind.CREDIT, Network.RUPAY, upi = true),
            product("lsb-harbor-credit", "lsb", "Lakeshore Harbor Credit", ProductKind.CREDIT, Network.MASTERCARD),
            product("mrb-compass-debit", "mrb", "Meridian Compass Debit", ProductKind.DEBIT, Network.VISA),
        ),
        spendCategories = listOf(SpendCategory("dining", "Dining"), SpendCategory("groceries", "Groceries"), SpendCategory("travel", "Travel")),
        benefitRules = listOf(
            rule("nwb-aurora-credit.dom-lounge.v1", "nwb-aurora-credit", BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Domestic airport lounge access", PeriodType.CALENDAR_MONTH, 2, null),
            rule("lsb-harbor-credit.dom-lounge.v1", "lsb-harbor-credit", BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Domestic airport lounge access", PeriodType.CALENDAR_QUARTER, 2,
                SpendGate(Paise(5_000_000), GateMeasuredOver.PREVIOUS_PERIOD)),
            rule("lsb-harbor-credit.rail-lounge.v1", "lsb-harbor-credit", BenefitType.RAILWAY_LOUNGE, "Railway lounge access", PeriodType.CALENDAR_QUARTER, 1,
                SpendGate(Paise(7_500_000), GateMeasuredOver.CURRENT_PERIOD)),
            rule("mrb-compass-debit.dom-lounge.v1", "mrb-compass-debit", BenefitType.DOMESTIC_AIRPORT_LOUNGE, "Domestic airport lounge access", PeriodType.CALENDAR_MONTH, 1,
                SpendGate(Paise(1_000_000), GateMeasuredOver.PREVIOUS_PERIOD)),
        ),
        cardProgrammes = listOf(
            CardProgramme("nwb-aurora-credit", "visa-domestic-lounges", "nwb-aurora-credit.dom-lounge", effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null, citations = emptyList()),
            CardProgramme("lsb-harbor-credit", "mastercard-lounges", "lsb-harbor-credit.dom-lounge", effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null, citations = emptyList()),
            CardProgramme("lsb-harbor-credit", "mastercard-lounges", "lsb-harbor-credit.rail-lounge", effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null, citations = emptyList()),
            CardProgramme("mrb-compass-debit", "visa-domestic-lounges", "mrb-compass-debit.dom-lounge", effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null, citations = emptyList()),
        ),
        senders = emptyList(),
        changelog = emptyList(),
    )

    internal fun lounge(id: String, name: String, place: String, terminal: String?, zone: LoungeZone?, vararg programmes: String) = Lounge(
        access = programmes.map { LoungeAccessEntry(document = "1", programme = it, quote = name) }, id = id,
        kind = if (zone == null) LoungeKind.RAILWAY else LoungeKind.AIRPORT, name = name, place = place, terminal = terminal, zone = zone,
    )

    internal fun place(code: String, city: String, name: String, kind: LoungeKind = LoungeKind.AIRPORT) = LoungePlace(city, code, "IN", kind, name)

    val lounges = LoungeDirectory(
        documents = listOf(LoungeDocument("1", "2026-12-12", "0".repeat(64), tier = 1, url = "https://bank.example/lounges")),
        format = 1,
        lounges = listOf(
            lounge("blr-t1-sky-lounge", "Sky Lounge (Domestic)", "BLR", "T1", LoungeZone.DOMESTIC, "mastercard-lounges", "visa-domestic-lounges"),
            lounge("del-t3-meadow", "Meadow Lounge", "DEL", "T3", LoungeZone.DOMESTIC, "visa-domestic-lounges"),
            lounge("ndls-rail-rest", "Platform Rest Lounge", "NDLS", null, null, "mastercard-lounges"),
        ),
        places = listOf(
            place("BLR", "Bengaluru", "Kempegowda International Airport"),
            place("DEL", "New Delhi", "Indira Gandhi International Airport"),
            place("NDLS", "New Delhi", "New Delhi", LoungeKind.RAILWAY),
        ),
        programmes = listOf(
            LoungeProgramme(null, "mastercard-lounges", "Mastercard lounge programme", ProgrammeOperator.MASTERCARD),
            LoungeProgramme(null, "visa-domestic-lounges", "Visa domestic lounge programme", ProgrammeOperator.VISA),
        ),
    )

    private fun inst(id: InstrumentId, kind: InstrumentKind, issuer: String, last4: String, product: String?, override: Int? = null) = Instrument(
        id = id, kind = kind, issuerId = issuer, last4 = last4, productId = product, nickname = null,
        discoveredAt = Instant.parse("2026-06-01T04:30:00Z"), discoveredFrom = null, cardSince = null,
        statementDayOverride = override, archived = false,
    )

    val instruments = listOf(
        inst(AURORA, InstrumentKind.CREDIT_CARD, "nwb", "4401", "nwb-aurora-credit"),
        inst(HARBOR, InstrumentKind.CREDIT_CARD, "lsb", "7720", "lsb-harbor-credit"),
        inst(COMPASS, InstrumentKind.DEBIT_CARD, "mrb", "5566", "mrb-compass-debit"),
        inst(SAVINGS, InstrumentKind.BANK_ACCOUNT, "mrb", "778", null),
        inst(NEW_CARD, InstrumentKind.CREDIT_CARD, "nwb", "9087", null)
            .copy(discoveredAt = Instant.parse("2026-12-21T10:00:00Z"), discoveredFrom = RawSmsId("r1")),
    )

    private val pv = ParserVersion(1, 120)
    private fun src(n: Int) = EventSource.Sms(RawSmsId("%064x".format(n)), pv)
    private fun at(s: String) = Instant.parse(s)

    val events: List<Event> = listOf(
        StatementGenerated(EventId("sms:s1:0"), AURORA, at("2026-12-05T05:00:00Z"), src(1), LocalDate.of(2026, 12, 5), Paise(1_845_000), Paise(92_300), LocalDate.of(2026, 12, 23)),
        Spend(EventId("sms:a1:0"), AURORA, at("2026-12-08T13:12:00Z"), src(2), Paise(124_900), Rail.CARD, "BLUE KETTLE CAFE", "blue kettle cafe", "dining", null, null),
        Spend(EventId("sms:a2:0"), AURORA, at("2026-12-14T09:40:00Z"), src(3), Paise(356_000), Rail.CARD, "ACME STORE", "acme store", "groceries", null, null),
        Refund(EventId("sms:a3:0"), AURORA, at("2026-12-16T09:40:00Z"), src(4), Paise(56_000), Rail.CARD, "ACME STORE", "acme store", "groceries", null, null, false, null),
        PaymentReceived(EventId("sms:a4:0"), AURORA, at("2026-12-18T04:00:00Z"), src(5), Paise(1_000_000), Rail.BANK_TRANSFER, null),
        Spend(EventId("sms:h1:0"), HARBOR, at("2026-12-20T15:30:00Z"), src(6), Paise(450_000), Rail.UPI, "SAMPLE TRAVELS", "sample travels", "travel", "600112345678",
            BalanceReading(BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(18_550_000))),
        Spend(EventId("sms:d1:0"), COMPASS, at("2026-12-21T07:05:00Z"), src(7), Paise(89_900), Rail.CARD, "CORNER MART", "corner mart", "groceries", null,
            BalanceReading(BalanceKind.AVAILABLE_BALANCE, Paise(4_211_000))),
        Spend(EventId("sms:u1:0"), SAVINGS, at("2026-12-22T11:20:00Z"), src(8), Paise(25_000), Rail.UPI, "TEST USER", "test user", null, "700298765431", null),
    )

    val balances = listOf(
        BalanceEstimate(BalanceAnchor(HARBOR, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(18_550_000), at("2026-12-20T15:30:00Z"), EventId("sms:h1:0")),
            Paise(18_550_000), BalanceBasis.OBSERVED, 0),
        BalanceEstimate(BalanceAnchor(SAVINGS, BalanceKind.AVAILABLE_BALANCE, Paise(4_236_000), at("2026-12-19T06:00:00Z"), EventId("sms:b1:0")),
            Paise(4_211_000), BalanceBasis.ESTIMATED, 1),
    )

    val cycles = listOf(
        BillingCycleEstimate(AURORA, 5, BillingCycleMethod.STATEMENT_HISTORY, 0.83, 5, 6, 18, LocalDate.of(2027, 1, 5), LocalDate.of(2026, 12, 23)),
        BillingCycleEstimate(HARBOR, 12, BillingCycleMethod.DUE_DATE_MINUS_GRACE, 0.33, 2, 2, 20, LocalDate.of(2027, 1, 12), LocalDate.of(2027, 2, 1)),
    )

    private val month = BenefitPeriod(PeriodType.CALENDAR_MONTH, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))
    private val quarter = BenefitPeriod(PeriodType.CALENDAR_QUARTER, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31))

    val entitlements = EntitlementState(
        asOf = TODAY,
        entitlements = listOf(
            Entitlement(AURORA, "nwb-aurora-credit", "nwb-aurora-credit.dom-lounge.v1", "nwb-aurora-credit.dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE,
                RuleShape.QUOTA, EntitlementStatus.UNLOCKED, month, 2, 1, 1, null, null, Delivery.SWIPE,
                "1 domestic airport lounge visit this month on Northwind Aurora Credit x4401: included with the card (1 of 2 used)"),
            Entitlement(COMPASS, "mrb-compass-debit", "mrb-compass-debit.dom-lounge.v1", "mrb-compass-debit.dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE,
                RuleShape.QUOTA, EntitlementStatus.UNLOCKED, month, 1, 0, 1,
                GateProgress(Paise(1_000_000), GateMeasuredOver.PREVIOUS_PERIOD, DateWindow(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)), Paise(1_250_000), Paise.ZERO, true),
                null, Delivery.VOUCHER,
                "1 domestic airport lounge visit this month on Meridian Compass Debit x5566: unlocked by ₹12,500 spend last month"),
            Entitlement(HARBOR, "lsb-harbor-credit", "lsb-harbor-credit.dom-lounge.v1", "lsb-harbor-credit.dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE,
                RuleShape.QUOTA, EntitlementStatus.UNLOCKED, quarter, 2, 0, 2,
                GateProgress(Paise(5_000_000), GateMeasuredOver.PREVIOUS_PERIOD, DateWindow(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 9, 30)), Paise(6_100_000), Paise.ZERO, true),
                null, Delivery.SWIPE,
                "2 domestic airport lounge visits this quarter on Lakeshore Harbor Credit x7720: unlocked by ₹61,000 spend last quarter"),
            Entitlement(HARBOR, "lsb-harbor-credit", "lsb-harbor-credit.rail-lounge.v1", "lsb-harbor-credit.rail-lounge", BenefitType.RAILWAY_LOUNGE,
                RuleShape.QUOTA, EntitlementStatus.LOCKED, quarter, 1, 0, 0,
                GateProgress(Paise(7_500_000), GateMeasuredOver.CURRENT_PERIOD, DateWindow(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)), Paise(6_100_000), Paise(1_400_000), false),
                null, Delivery.SWIPE,
                "0 railway lounge visits this quarter on Lakeshore Harbor Credit x7720: spend ₹14,000 more this quarter to unlock 1"),
        ),
        totals = listOf(
            EntitlementTotal(BenefitType.DOMESTIC_AIRPORT_LOUNGE, 4, listOf(
                EntitlementContribution(AURORA, "nwb-aurora-credit.dom-lounge.v1", 1, LocalDate.of(2026, 12, 31)),
                EntitlementContribution(COMPASS, "mrb-compass-debit.dom-lounge.v1", 1, LocalDate.of(2026, 12, 31)),
                EntitlementContribution(HARBOR, "lsb-harbor-credit.dom-lounge.v1", 2, LocalDate.of(2026, 12, 31)),
            ), "4 domestic airport lounge visits available: 1 on Northwind Aurora Credit x4401 this month, 1 on Meridian Compass Debit x5566 this month, 2 on Lakeshore Harbor Credit x7720 this quarter"),
            EntitlementTotal(BenefitType.RAILWAY_LOUNGE, 0, emptyList(), "0 railway lounge visits available"),
        ),
    )

    val review = listOf(
        ReviewEntry(
            ReviewItem(RawSmsId("r1"), ReviewReason.AWAITING_UPLOAD_CONSENT, EventType.SPEND, at("2026-12-22T08:00:00Z"), 0, null, null),
            RawSms(RawSmsId("r1"), "AD-NWBANK-S", "NWBANK", at("2026-12-22T08:00:00Z"),
                "Txn of INR 1,234.56 on NWB card XX9087 at BLUE KETTLE CAFE on 22-Dec-26. Avl lmt INR 98,765.43",
                ParseStatus.IN_REVIEW, null, null, null, null),
        ),
        ReviewEntry(
            ReviewItem(RawSmsId("r2"), ReviewReason.INSTRUMENT_UNKNOWN, EventType.BALANCE_UPDATE, at("2026-12-20T05:00:00Z"), 1, null, null),
            RawSms(RawSmsId("r2"), "VM-LSBANK", "LSBANK", at("2026-12-20T05:00:00Z"),
                "Your available balance is INR 7,00,000.00 as of 20-Dec-26.", ParseStatus.IN_REVIEW, null, null, null, null),
        ),
    )
}
