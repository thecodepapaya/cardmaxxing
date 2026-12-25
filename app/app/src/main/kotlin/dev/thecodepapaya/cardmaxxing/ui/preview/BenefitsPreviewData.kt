package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsPresenter
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsUiState
import dev.thecodepapaya.cardmaxxing.core.model.BenefitPeriod
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.EarnProgress
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.GateProgress
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.RuleShape
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Delivery
import dev.thecodepapaya.cardmaxxing.core.model.catalog.EarnUnit
import dev.thecodepapaya.cardmaxxing.core.model.catalog.GateMeasuredOver
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import java.time.LocalDate

/**
 * Benefits-screen cases on top of [FakeData], for previews and screenshots: non-lounge benefits, a longer lounge
 * directory, and the partial and empty states. All synthetic: invented banks, cards, lounges and amounts.
 */
object BenefitsPreviewData {
    private val quarter = BenefitPeriod(PeriodType.CALENDAR_QUARTER, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31))
    private val month = BenefitPeriod(PeriodType.CALENDAR_MONTH, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31))
    private val cardYear = BenefitPeriod(PeriodType.CARD_ANNIVERSARY_YEAR, LocalDate.of(2026, 8, 5), LocalDate.of(2027, 8, 4))

    private val baseRule = FakeData.catalog.benefitRules.first()

    /** Catalog with titles for the extra rules and a few more lounges. */
    val catalog = FakeData.catalog.copy(
        benefitRules = FakeData.catalog.benefitRules + listOf(
            baseRule.copy(id = "lsb-harbor-credit.fee-waiver.v1", series = "lsb-harbor-credit.fee-waiver", productId = "lsb-harbor-credit",
                benefitType = BenefitType.FEE_WAIVER, title = "Renewal fee waiver"),
            baseRule.copy(id = "nwb-aurora-credit.cashback.v1", series = "nwb-aurora-credit.cashback", productId = "nwb-aurora-credit",
                benefitType = BenefitType.CASHBACK, title = "5% cashback on dining"),
            baseRule.copy(id = "nwb-aurora-credit.milestone.v1", series = "nwb-aurora-credit.milestone", productId = "nwb-aurora-credit",
                benefitType = BenefitType.MILESTONE_REWARD, title = "Quarterly spend milestone", rewardDescription = "2,000 bonus points"),
        ),
    )

    val lounges = FakeData.lounges.copy(
        lounges = FakeData.lounges.lounges + listOf(
            FakeData.lounge("bom-t2-horizon", "Horizon Lounge", "BOM", "T2", LoungeZone.INTERNATIONAL, "mastercard-lounges"),
            FakeData.lounge("maa-t1-palm", "Palm Court Lounge", "MAA", "T1", LoungeZone.DOMESTIC, "mastercard-lounges", "visa-domestic-lounges"),
            FakeData.lounge("hyd-main-orchid", "Orchid Lounge", "HYD", null, LoungeZone.DOMESTIC, "visa-domestic-lounges"),
            FakeData.lounge("hwh-rail-riverside", "Riverside Executive Lounge", "HWH", null, null, "mastercard-lounges"),
        ),
        places = FakeData.lounges.places + listOf(
            FakeData.place("BOM", "Mumbai", "Chhatrapati Shivaji Maharaj International Airport"),
            FakeData.place("MAA", "Chennai", "Chennai International Airport"),
            FakeData.place("HYD", "Hyderabad", "Rajiv Gandhi International Airport"),
            FakeData.place("HWH", "Howrah", "Howrah Junction", LoungeKind.RAILWAY),
        ),
    )

    private val extra = listOf(
        Entitlement(FakeData.HARBOR, "lsb-harbor-credit", "lsb-harbor-credit.fee-waiver.v1", "lsb-harbor-credit.fee-waiver", BenefitType.FEE_WAIVER,
            RuleShape.THRESHOLD, EntitlementStatus.IN_PROGRESS, cardYear, null, null, null,
            GateProgress(Paise(30_000_000), GateMeasuredOver.CURRENT_PERIOD, DateWindow(LocalDate.of(2026, 8, 5), LocalDate.of(2027, 8, 4)),
                Paise(21_240_000), Paise(8_760_000), false),
            null, Delivery.SWIPE,
            "Renewal fee waived on Lakeshore Harbor Credit x7720 with ₹3,00,000 spend this card year: spend ₹87,600 more by 4 Aug 2027"),
        Entitlement(FakeData.AURORA, "nwb-aurora-credit", "nwb-aurora-credit.cashback.v1", "nwb-aurora-credit.cashback", BenefitType.CASHBACK,
            RuleShape.EARN, EntitlementStatus.EARNING, month, null, null, null, null,
            EarnProgress(EarnUnit.PAISE, Paise(640_000), 32_000, 32_000, 50_000), Delivery.SWIPE,
            "₹320 cashback earned this month on Northwind Aurora Credit x4401 (cap ₹500)"),
        Entitlement(FakeData.AURORA, "nwb-aurora-credit", "nwb-aurora-credit.milestone.v1", "nwb-aurora-credit.milestone", BenefitType.MILESTONE_REWARD,
            RuleShape.THRESHOLD, EntitlementStatus.ACHIEVED, quarter, null, null, null,
            GateProgress(Paise(10_000_000), GateMeasuredOver.CURRENT_PERIOD, DateWindow(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)),
                Paise(11_240_000), Paise.ZERO, true, estimatedPaise = Paise(1_430_000)),
            null, Delivery.SWIPE,
            "Milestone reached on Northwind Aurora Credit x4401: ₹1,00,000 spend this quarter earns 2,000 bonus points"),
    )

    val entitlements = FakeData.entitlements.copy(entitlements = FakeData.entitlements.entitlements + extra)

    /** Everything: tiles, four lounge benefits, three other benefits, seven lounges. */
    val populated: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, FakeData.instruments, entitlements, "", FakeData.TODAY)

    /** [populated] after one visit is logged on the first available card: its count and the hero drop by one. */
    val afterLog: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, FakeData.instruments,
        entitlements.copy(entitlements = entitlements.entitlements.map {
            if (it.instrumentId == populated.loungeEntitlements.first().instrumentId && it.status == EntitlementStatus.UNLOCKED && it.available != null)
                it.copy(used = (it.used ?: 0) + 1, available = it.available!! - 1)
            else it
        }), "", FakeData.TODAY)

    /** Only the shipped fake data (one unmatched card, no other benefits). */
    val basic: BenefitsUiState = BenefitsPresenter.build(FakeData.catalog, FakeData.lounges, FakeData.instruments, FakeData.entitlements, "", FakeData.TODAY)

    /** A search that matches nothing. */
    val noMatch: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, FakeData.instruments, entitlements, "Goa", FakeData.TODAY)

    /** A search that narrows to Delhi. */
    val searchDelhi: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, FakeData.instruments, entitlements, "delhi", FakeData.TODAY)

    /** Cards named, but their benefits have not been worked out yet. */
    val pending: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, FakeData.instruments, null, "", FakeData.TODAY)

    /** All visits used and the railway gate not met: nothing to log. */
    val usedUp: BenefitsUiState = BenefitsPresenter.build(
        catalog, lounges, FakeData.instruments.filter { it.id != FakeData.NEW_CARD },
        FakeData.entitlements.copy(entitlements = FakeData.entitlements.entitlements.map {
            if (it.status == EntitlementStatus.UNLOCKED) it.copy(status = EntitlementStatus.EXHAUSTED, used = it.quota, available = 0) else it
        }),
        "", FakeData.TODAY,
    )

    /** Catalog in, but no card has been seen in SMS yet. */
    val noCards: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, emptyList(), null, "", FakeData.TODAY)

    /** Cards seen, none matched to a catalog product. */
    val unmatched: BenefitsUiState = BenefitsPresenter.build(catalog, lounges, FakeData.instruments.map { it.copy(productId = null) }, null, "", FakeData.TODAY)

    val error = BenefitsUiState(loading = false, error = true)

    val loading = BenefitsUiState()
}
