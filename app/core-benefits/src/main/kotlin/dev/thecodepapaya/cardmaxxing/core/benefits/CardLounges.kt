package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.Entitlement
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.catalog.BenefitRule
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CardProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LinkZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Lounge
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungePlace
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import java.time.LocalDate

/** A room a card opens, and the benefits of the card ([series], ascending) whose visits are spent there. */
data class OpenLounge(val lounge: Lounge, val place: LoungePlace, val series: List<String>)

/** One lounge benefit of a card with the lists its visits are spent at; none while no list is known for it. */
data class LoungeLists(val rule: BenefitRule, val links: List<CardProgramme>, val lists: List<LoungeProgramme>) {
    /** Every visit is spent outside India, where the app has no rooms to show. */
    val abroadOnly: Boolean get() = links.isNotEmpty() && links.all { it.zones == listOf(LinkZone.ABROAD) }
}

/**
 * Which lounges a card opens (phone-data-model.md 8.4): the card's links in force, their lists, and the rooms on
 * them. The only place that joins the three. The visits spent in a room are those of the link's own rule, never of the
 * room's zone: a bank's domestic visits may open a room in an international terminal.
 */
class CardLounges(private val catalog: CatalogSnapshot, private val directory: LoungeDirectory, private val today: LocalDate) {
    private val rules = catalog.benefitRules.groupBy { it.productId }
    private val links = catalog.cardProgrammes
        .filter { !today.isBefore(it.effectiveFrom) && (it.effectiveTo == null || !today.isAfter(it.effectiveTo)) }.groupBy { it.productId }
    private val lists = directory.programmes.associateBy { it.id }

    /** The lounge benefits of [productId] whose visits are the cardholder's own, in series order. */
    fun lists(productId: String): List<LoungeLists> = CardBenefits.of(rules[productId].orEmpty(), today)
        .filter { it.benefitType.loungeKind != null }
        .map { rule ->
            val own = links[productId].orEmpty().filter { it.ruleSeries == rule.series }
            LoungeLists(rule, own, own.mapNotNull { lists[it.programmeId] })
        }

    /** The name of the list each benefit of [productId] is linked to, by series; a guest's visits included. */
    fun listNames(productId: String): Map<String, String> =
        links[productId].orEmpty().mapNotNull { l -> lists[l.programmeId]?.let { l.ruleSeries to it.name } }.reversed().toMap()

    /** The rooms [productId] opens, in the directory's order. */
    fun of(productId: String): List<OpenLounge> {
        val benefits = lists(productId).filter { it.links.isNotEmpty() }
        if (benefits.isEmpty()) return emptyList()
        return directory.lounges.mapNotNull { l ->
            val place = directory.place(l)
            val named = l.access.mapTo(HashSet()) { it.programme }
            val series = benefits.filter { b -> b.rule.benefitType.loungeKind == l.kind && b.links.any { it.programmeId in named && opens(it, l, place) } }
                .map { it.rule.series }
            if (series.isEmpty()) null else OpenLounge(l, place, series)
        }
    }

    /** No exception of the link, and where its visits work. */
    private fun opens(link: CardProgramme, l: Lounge, place: LoungePlace): Boolean {
        val zones = link.zones
        return l.id !in link.except && (zones == null || when {
            place.country != "IN" -> LinkZone.ABROAD in zones
            l.zone == LoungeZone.BOTH -> LinkZone.DOMESTIC in zones || LinkZone.INTERNATIONAL in zones
            l.zone == LoungeZone.DOMESTIC -> LinkZone.DOMESTIC in zones
            l.zone == LoungeZone.INTERNATIONAL -> LinkZone.INTERNATIONAL in zones
            else -> false
        })
    }

    companion object {
        /** The rooms the visits of this type are spent in; null for a type that opens none by itself, a guest's visits included. */
        private val BenefitType.loungeKind: LoungeKind?
            get() = when (this) {
                BenefitType.DOMESTIC_AIRPORT_LOUNGE, BenefitType.INTERNATIONAL_AIRPORT_LOUNGE, BenefitType.AIRPORT_LOUNGE -> LoungeKind.AIRPORT
                BenefitType.RAILWAY_LOUNGE -> LoungeKind.RAILWAY
                else -> null
            }

        /** Of a card's [entitlements], the one that says what is left at [room]: unlimited first, then the most left, then the lower series. */
        fun visitsAt(room: OpenLounge, entitlements: List<Entitlement>): Entitlement? = entitlements.filter { it.ruleSeries in room.series }
            .minWithOrNull(compareBy({ !(it.unlimited && it.status == EntitlementStatus.UNLOCKED) }, { -(it.available ?: 0) }, { it.ruleSeries }))
    }
}
