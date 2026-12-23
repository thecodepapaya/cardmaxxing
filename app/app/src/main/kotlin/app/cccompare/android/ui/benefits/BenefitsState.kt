package app.cccompare.android.ui.benefits

import app.cccompare.android.ui.carddetail.BenefitRow
import app.cccompare.android.ui.carddetail.CardDetailPresenter
import app.cccompare.android.ui.common.Names
import app.cccompare.android.ui.format.Format
import app.cccompare.core.model.BenefitType
import app.cccompare.core.model.EntitlementState
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentId
import app.cccompare.core.model.catalog.CatalogSnapshot
import app.cccompare.core.model.catalog.LoungeKind
import app.cccompare.core.model.catalog.LoungeZone
import java.time.LocalDate

/** A lounge entitlement on one card, with the one-tap log action when a visit is available. */
data class LoungeEntitlementRow(
    val instrumentId: InstrumentId,
    val cardName: String,
    val type: BenefitType,
    val benefit: BenefitRow,
)

/** How one of the user's cards gets into a lounge, and whether a visit is available on it now. */
data class LoungeAccess(val instrumentId: InstrumentId, val cardName: String, val programme: String, val available: Int?)

data class LoungeRow(
    val id: String,
    val name: String,
    val place: String,
    val kind: LoungeKind,
    val zone: LoungeZone?,
    val access: List<LoungeAccess>,
)

data class BenefitsUiState(
    val loading: Boolean = true,
    val query: String = "",
    val loungeEntitlements: List<LoungeEntitlementRow> = emptyList(),
    val lounges: List<LoungeRow> = emptyList(),
    val otherBenefits: List<BenefitRow> = emptyList(),
    /** Last log action result, shown as a snackbar. */
    val message: String? = null,
)

object BenefitsPresenter {

    private fun benefitTypeFor(kind: LoungeKind, zone: LoungeZone?): BenefitType = when {
        kind == LoungeKind.RAILWAY -> BenefitType.RAILWAY_LOUNGE
        zone == LoungeZone.INTERNATIONAL -> BenefitType.INTERNATIONAL_AIRPORT_LOUNGE
        else -> BenefitType.DOMESTIC_AIRPORT_LOUNGE
    }

    fun build(
        catalog: CatalogSnapshot?,
        instruments: List<Instrument>,
        entitlements: EntitlementState?,
        query: String,
        today: LocalDate,
    ): BenefitsUiState {
        val names = Names(catalog, instruments)
        val titles = catalog?.benefitRules?.associate { it.id to it.title }.orEmpty()
        val ents = entitlements?.entitlements.orEmpty()

        val loungeEnts = ents.filter { Format.isLounge(it.benefitType) }.map { e ->
            LoungeEntitlementRow(e.instrumentId, names.of(e.instrumentId), e.benefitType,
                CardDetailPresenter.benefitRow(e, titles[e.ruleId] ?: Format.benefitType(e.benefitType), today))
        }
        val other = ents.filter { !Format.isLounge(it.benefitType) }
            .map { CardDetailPresenter.benefitRow(it, titles[it.ruleId] ?: Format.benefitType(it.benefitType), today) }

        // Lounges reachable through a programme one of the user's mapped cards is linked to on today's date.
        val cards = instruments.filter { it.isCard && !it.archived && it.productId != null }
        val programmes = catalog?.loungeProgrammes?.associateBy { it.id }.orEmpty()
        val links = catalog?.cardProgrammes.orEmpty().filter {
            !today.isBefore(it.effectiveFrom) && (it.effectiveTo == null || !today.isAfter(it.effectiveTo))
        }
        val q = query.trim().lowercase()
        val lounges = catalog?.lounges.orEmpty().mapNotNull { l ->
            val type = benefitTypeFor(l.kind, l.zone)
            val access = cards.flatMap { c ->
                links.filter { it.productId == c.productId && it.programmeId in l.programmeIds }.map { link ->
                    val available = ents.firstOrNull { it.instrumentId == c.id && it.ruleSeries == link.ruleSeries }?.available
                        ?: ents.filter { it.instrumentId == c.id && it.benefitType == type }.mapNotNull { it.available }.maxOrNull()
                    LoungeAccess(c.id, names.of(c), programmes[link.programmeId]?.name ?: link.programmeId, available)
                }
            }.distinctBy { it.instrumentId to it.programme }
            if (access.isEmpty()) return@mapNotNull null
            val place = listOfNotNull(l.city, l.locationCode, l.terminal).joinToString(" · ")
            if (q.isNotEmpty() && listOf(l.name, l.city, l.locationCode, l.terminal.orEmpty()).none { it.lowercase().contains(q) }) return@mapNotNull null
            LoungeRow(l.id, l.name, place, l.kind, l.zone, access)
        }.sortedWith(compareBy({ it.place }, { it.name }))

        return BenefitsUiState(
            loading = false,
            query = query,
            loungeEntitlements = loungeEnts,
            lounges = lounges,
            otherBenefits = other,
        )
    }
}
