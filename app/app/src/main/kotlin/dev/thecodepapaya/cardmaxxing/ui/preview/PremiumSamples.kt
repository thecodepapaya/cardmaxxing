package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CardProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LinkZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProgrammeOperator
import dev.thecodepapaya.cardmaxxing.core.model.catalog.QuotaLimit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SpendGate
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsPresenter
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsUiState
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import dev.thecodepapaya.cardmaxxing.ui.home.HomeUiState
import java.time.Instant
import java.time.LocalDate

/**
 * A premium card beside the plain ones of [FakeData]: every kind of lounge visit, golf, airport help, a spa and what is only
 * described, worked out by the real engine. Synthetic: invented banks, cards, lists and lounges.
 */
object PremiumSamples {
    private val f = FakeData
    val SUMMIT = InstrumentId("card-s")
    private const val PRODUCT = "nwb-summit-credit"
    private val base = f.catalog.benefitRules.first()

    private fun rule(slug: String, type: BenefitType, period: PeriodType? = PeriodType.CALENDAR_YEAR, title: String = slug, change: (BenefitRule) -> BenefitRule = { it }) =
        change(base.copy(id = "$PRODUCT.$slug.v1", series = "$PRODUCT.$slug", productId = PRODUCT, benefitType = type, title = title, period = period, quota = null, spendGate = null))

    private fun described(slug: String, type: BenefitType, title: String, gives: String, note: String? = null) =
        rule(slug, type, null, title) { it.copy(rewardDescription = gives, delivery = Delivery.ON_REQUEST, note = note) }

    private val rules = listOf(
        rule("dom-lounge", BenefitType.DOMESTIC_AIRPORT_LOUNGE, null) { it.copy(unlimited = true) },
        rule("intl-lounge", BenefitType.INTERNATIONAL_AIRPORT_LOUNGE) {
            it.copy(quota = 8, quotaLimit = QuotaLimit(2, PeriodType.CALENDAR_QUARTER), delivery = Delivery.MEMBERSHIP_CARD, note = "Only for the main cardholder.")
        },
        rule("guest", BenefitType.LOUNGE_GUEST_VISIT) { it.copy(quota = 4) },
        rule("golf", BenefitType.GOLF_ROUND, PeriodType.CALENDAR_QUARTER) {
            it.copy(quota = 3, delivery = Delivery.ON_REQUEST, note = "Weekdays only. Book two days ahead.", spendGate = SpendGate(Paise(5_000_000), GateMeasuredOver.PREVIOUS_PERIOD))
        },
        rule("golf-lesson", BenefitType.GOLF_LESSON, PeriodType.CALENDAR_MONTH) { it.copy(quota = 1, delivery = Delivery.ON_REQUEST) },
        rule("meet", BenefitType.MEET_AND_GREET) { it.copy(quota = 4, delivery = Delivery.ON_REQUEST) },
        rule("transfer", BenefitType.AIRPORT_TRANSFER, PeriodType.CALENDAR_QUARTER) {
            it.copy(quota = 2, delivery = Delivery.ON_REQUEST, spendGate = SpendGate(Paise(10_000_000), GateMeasuredOver.CURRENT_PERIOD))
        },
        rule("spa", BenefitType.SPA_VISIT, PeriodType.CALENDAR_QUARTER) {
            it.copy(quota = 1, spendGate = SpendGate(Paise(15_000_000), GateMeasuredOver.PREVIOUS_MONTHS, months = 3))
        },
        described("concierge", BenefitType.CONCIERGE, "Concierge", "Someone to book tables, tickets and trips for you, day and night"),
        described("air-cover", BenefitType.INSURANCE_COVER, "Air accident cover", "Cover of Rs 50,00,000 when you buy the ticket with this card", "The ticket must be bought on this card."),
        described("lost-card", BenefitType.INSURANCE_COVER, "Lost card cover", "Cover for purchases you didn't make, from the time you report the card lost"),
        described("club", BenefitType.MEMBERSHIP, "Hotel club membership", "One year of the Harbourline hotel club, renewed each year"),
        described("movies", BenefitType.MOVIE_OFFER, "Movie tickets", "Buy one ticket and get one free, up to Rs 500"),
    )

    val catalog: CatalogSnapshot = f.catalog.copy(
        products = f.catalog.products + f.catalog.products.first().copy(id = PRODUCT, name = "Northwind Summit Credit Card", shortName = "Northwind Summit Credit", forexMarkupBp = 200),
        benefitRules = f.catalog.benefitRules + rules,
        cardProgrammes = f.catalog.cardProgrammes + listOf(
            CardProgramme(PRODUCT, "visa-domestic-lounges", "$PRODUCT.dom-lounge", effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null, citations = emptyList()),
            CardProgramme(PRODUCT, "globe-pass", "$PRODUCT.intl-lounge", zones = listOf(LinkZone.INTERNATIONAL), effectiveFrom = LocalDate.of(2025, 1, 1), effectiveTo = null, citations = emptyList()),
        ),
    )

    val lounges = BenefitsPreviewData.lounges.copy(
        lounges = BenefitsPreviewData.lounges.lounges + listOf(
            f.lounge("blr-t2-terrace", "Garden Terrace Lounge", "BLR", "T2", LoungeZone.BOTH, "globe-pass", "visa-domestic-lounges"),
            f.lounge("del-t3-atlas", "Atlas Lounge", "DEL", "T3", LoungeZone.INTERNATIONAL, "globe-pass"),
            f.lounge("hwh-pf16-riverside", "Riverside Rest Lounge", "HWH", "PF16", null, "mastercard-lounges"),
        ),
        programmes = BenefitsPreviewData.lounges.programmes + LoungeProgramme("https://globepass.example/lounges", "globe-pass", "Globe Pass", ProgrammeOperator.AGGREGATOR),
    )

    val card: Instrument = f.instruments.first { it.id == f.AURORA }.copy(id = SUMMIT, last4 = "3308", productId = PRODUCT)
    val cards: List<Instrument> = listOf(card) + f.instruments.filterNot { it.id == f.NEW_CARD }

    private fun spend(id: String, day: String, paise: Long): Event =
        (f.events.first { it is Spend } as Spend).copy(id = EventId(id), instrumentId = SUMMIT, occurredAt = Instant.parse("${day}T09:00:00Z"), amount = Paise(paise))

    private fun used(id: String, day: String, slug: String, type: BenefitType) =
        BenefitUsageLogged(EventId(id), SUMMIT, Instant.parse("${day}T09:00:00Z"), EventSource.Manual, type, 1, "$PRODUCT.$slug")

    val events: List<Event> = f.events + listOf(
        spend("s1", "2026-08-14", 6_100_000), spend("s2", "2026-10-20", 5_200_000), spend("s3", "2026-12-08", 3_050_000),
        used("manual:1", "2026-03-02", "intl-lounge", BenefitType.INTERNATIONAL_AIRPORT_LOUNGE), used("manual:2", "2026-06-18", "intl-lounge", BenefitType.INTERNATIONAL_AIRPORT_LOUNGE),
        used("manual:3", "2026-12-12", "intl-lounge", BenefitType.INTERNATIONAL_AIRPORT_LOUNGE), used("manual:4", "2026-11-07", "golf", BenefitType.GOLF_ROUND),
        used("manual:5", "2026-12-05", "golf-lesson", BenefitType.GOLF_LESSON),
    )

    private fun state(catalog: CatalogSnapshot, cards: List<Instrument>) = DefaultBenefitsEngine().evaluate(catalog, cards, emptyMap(), events, f.TODAY)

    fun benefits(catalog: CatalogSnapshot = this.catalog, cards: List<Instrument> = this.cards): BenefitsUiState =
        BenefitsPresenter.build(catalog, lounges, cards, state(catalog, cards), f.TODAY, events)

    fun detail(catalog: CatalogSnapshot = this.catalog, directory: dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory = lounges, id: InstrumentId = SUMMIT): CardDetailUiState =
        CardDetailPresenter.build(id, catalog, cards, events, f.balances, f.cycles, state(catalog, cards), f.NOW, f.TODAY, directory = directory)

    fun home(): HomeUiState = HomePresenter.build(catalog, cards, events, f.cycles, state(catalog, cards), 0, f.TODAY)

    /** The premium card with no lounges in the pack, and international visits that only work abroad. */
    fun detailWithoutLists(): CardDetailUiState = detail(
        catalog.copy(cardProgrammes = catalog.cardProgrammes.map { if (it.programmeId == "globe-pass") it.copy(zones = listOf(LinkZone.ABROAD)) else it }),
        lounges.copy(lounges = emptyList(), places = emptyList(), documents = emptyList()),
    )

    /** Of the premium card, only the two airport kinds: two figures in the hero, one of them unlimited. */
    fun twoKinds(): BenefitsUiState = catalog.copy(benefitRules = rules.take(2)).let { benefits(it, listOf(card)) }
}
