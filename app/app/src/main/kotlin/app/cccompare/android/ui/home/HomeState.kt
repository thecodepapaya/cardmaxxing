package app.cccompare.android.ui.home

import app.cccompare.android.ui.common.BalanceRow
import app.cccompare.android.ui.common.DueRow
import app.cccompare.android.ui.common.GateRow
import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.common.balanceRow
import app.cccompare.android.ui.common.gateRow
import app.cccompare.android.ui.common.upcomingDues
import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.BalanceEstimate
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.BillingCycleEstimate
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.EntitlementStatus
import app.cccompare.core.model.Event
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.RuleShape
import app.cccompare.core.model.catalog.CatalogSnapshot
import java.time.Instant
import java.time.LocalDate

/** One benefit type summed across cards, with the per-card reasons. */
data class BenefitTotalRow(
    val type: BenefitType,
    val title: String,
    val available: Int,
    /** The engine's explanation, verbatim (catalog-schema.md 4.10). */
    val explanation: String,
    val byCard: List<ContributionRow>,
)

data class ContributionRow(val instrumentId: InstrumentId, val cardName: String, val available: Int, val until: String, val why: String)

/** A gated benefit still to be unlocked, so the user sees how far they are. */
data class GateWatchRow(val instrumentId: InstrumentId, val title: String, val cardName: String, val gate: GateRow, val explanation: String)

data class HomeUiState(
    val loading: Boolean = true,
    val benefitTotals: List<BenefitTotalRow> = emptyList(),
    val gatesInProgress: List<GateWatchRow> = emptyList(),
    val balances: List<BalanceRow> = emptyList(),
    val dues: List<DueRow> = emptyList(),
    val unmappedCards: Int = 0,
    val reviewCount: Int = 0,
    val needsSetupCount: Int = 0,
)

object HomePresenter {
    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        events: List<Event>,
        balances: List<BalanceEstimate>,
        cycles: List<BillingCycleEstimate>,
        entitlements: EntitlementState?,
        reviewCount: Int,
        now: Instant,
        today: LocalDate,
    ): HomeUiState {
        val names = Names(catalog, instruments)
        val ents = entitlements?.entitlements.orEmpty()
        val ruleTitles = catalog?.benefitRules?.associate { it.id to it.title }.orEmpty()

        val totals = entitlements?.totals.orEmpty().map { t ->
            BenefitTotalRow(
                type = t.benefitType,
                title = Format.benefitType(t.benefitType),
                available = t.available,
                explanation = t.explanation,
                byCard = t.contributions.map { c ->
                    val why = ents.firstOrNull { it.instrumentId == c.instrumentId && it.ruleId == c.ruleId }?.explanation.orEmpty()
                    ContributionRow(c.instrumentId, names.of(c.instrumentId), c.available, "until " + Format.date(c.periodEnd, today), why)
                },
            )
        }

        val gates = ents.filter {
            it.gate != null && !it.gate!!.met &&
                (it.status == EntitlementStatus.LOCKED || it.status == EntitlementStatus.IN_PROGRESS) &&
                it.gate!!.measuredOver == app.cccompare.core.model.catalog.GateMeasuredOver.CURRENT_PERIOD
        }.mapNotNull { e ->
            gateRow(e, today)?.let { GateWatchRow(e.instrumentId, ruleTitles[e.ruleId] ?: Format.benefitType(e.benefitType), names.of(e.instrumentId), it, e.explanation) }
        }

        val active = instruments.filterNot { it.archived }
        return HomeUiState(
            loading = false,
            benefitTotals = totals,
            gatesInProgress = gates,
            balances = balances.filter { b -> active.any { it.id == b.anchor.instrumentId } }
                .sortedWith(compareBy({ names.of(it.anchor.instrumentId) }, { it.anchor.kind }))
                .map { balanceRow(it, names, now) },
            dues = upcomingDues(active, events, cycles, names, today),
            unmappedCards = active.count { it.isCard && it.productId == null },
            reviewCount = reviewCount,
            needsSetupCount = ents.count { it.status == EntitlementStatus.NEEDS_SETUP && it.shape != RuleShape.INFO },
        )
    }
}
