package dev.thecodepapaya.cardmaxxing.core.benefits

import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CardProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LinkZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Lounge
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeAccessEntry
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungePlace
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeProgramme
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone.BOTH
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone.DOMESTIC
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone.INTERNATIONAL
import dev.thecodepapaya.cardmaxxing.core.model.catalog.ProgrammeOperator
import java.time.LocalDate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The table of phone-data-model.md 8.4: which rooms a link opens, and with whose visits. All of it is invented. */
class CardLoungesTest {
    private val f = Fixtures.load("01-")
    private val today = f.asOf
    private val base = f.catalog.benefitRules.single()
    private val card = base.productId

    private fun rule(type: BenefitType, quota: Int? = 2) =
        base.copy(id = "${type.name}.v1", series = type.name, benefitType = type, quota = quota, unlimited = quota == null)

    private fun link(type: BenefitType, list: String = "a", zones: List<LinkZone>? = null, except: List<String> = emptyList()) =
        CardProgramme(card, list, type.name, zones, except, LocalDate.parse("2026-01-01"), null, emptyList())

    private fun room(id: String, zone: LoungeZone?, place: String = "AAA", vararg lists: String = arrayOf("a")) = Lounge(
        lists.map { LoungeAccessEntry("1", programme = it, quote = id) }, id, if (zone == null) LoungeKind.RAILWAY else LoungeKind.AIRPORT, id, place, null, zone,
    )

    private val rooms = listOf(
        room("dom", DOMESTIC), room("intl", INTERNATIONAL), room("both", BOTH), room("rail", null, "STN"), room("away", INTERNATIONAL, "ZZZ"),
        room("other-list", DOMESTIC, "AAA", "b"),
    )
    private val directory = LoungeDirectory(
        emptyList(), 1, rooms,
        listOf(
            LoungePlace("Alpha", "AAA", "IN", LoungeKind.AIRPORT, "Alpha Airport"), LoungePlace("Alpha", "STN", "IN", LoungeKind.RAILWAY, "Alpha Station"),
            LoungePlace("Zed", "ZZZ", "SG", LoungeKind.AIRPORT, "Zed Airport"),
        ),
        listOf(LoungeProgramme(null, "a", "List A", ProgrammeOperator.ISSUER), LoungeProgramme(null, "b", "List B", ProgrammeOperator.ISSUER)),
    )

    private fun lounges(types: List<BenefitType>, vararg links: CardProgramme) =
        CardLounges(f.catalog.copy(benefitRules = types.map { rule(it) }, cardProgrammes = links.toList()), directory, today)

    private fun opened(type: BenefitType, vararg links: CardProgramme) = lounges(listOf(type), *links).of(card).map { it.lounge.id }

    @Test
    fun `a link with no zones opens every room of its rule's kind on its list, whatever the terminal`() {
        val dom = BenefitType.DOMESTIC_AIRPORT_LOUNGE
        assertEquals(listOf("dom", "intl", "both", "away"), opened(dom, link(dom)))
        assertEquals(listOf("rail"), opened(BenefitType.RAILWAY_LOUNGE, link(BenefitType.RAILWAY_LOUNGE)))
        assertEquals(listOf("other-list"), opened(dom, link(dom, list = "b")))
        assertEquals(listOf("dom", "both", "away"), opened(dom, link(dom, except = listOf("intl", "closed-long-ago"))))
    }

    @Test
    fun `zones keep the rooms where the visits work`() {
        val intl = BenefitType.INTERNATIONAL_AIRPORT_LOUNGE
        assertEquals(listOf("intl", "both"), opened(intl, link(intl, zones = listOf(LinkZone.INTERNATIONAL))))
        assertEquals(listOf("dom", "both"), opened(intl, link(intl, zones = listOf(LinkZone.DOMESTIC))))
        assertEquals(listOf("away"), opened(intl, link(intl, zones = listOf(LinkZone.ABROAD))), "no room in India")
    }

    @Test
    fun `a guest's visits, a link out of force and a rule the card does not have open nothing`() {
        val guest = BenefitType.LOUNGE_GUEST_VISIT
        val dom = BenefitType.DOMESTIC_AIRPORT_LOUNGE
        assertEquals(emptyList<String>(), opened(guest, link(guest)))
        assertEquals(emptyList<String>(), opened(dom, link(dom).copy(effectiveTo = today.minusDays(1))))
        assertEquals(emptyList<String>(), opened(dom, link(dom).copy(effectiveFrom = today.plusDays(1))))
        assertEquals(emptyList<String>(), opened(dom, link(BenefitType.RAILWAY_LOUNGE)))
        assertEquals(emptyList<String>(), opened(dom, link(dom, list = "missing")), "a list the pack lacks reads like one with no lounges")
    }

    @Test
    fun `the visits at a room are those of its link's rule, the best of several`() {
        val dom = BenefitType.DOMESTIC_AIRPORT_LOUNGE
        val intl = BenefitType.INTERNATIONAL_AIRPORT_LOUNGE
        val links = listOf(link(dom), link(intl, zones = listOf(LinkZone.INTERNATIONAL)))
        fun at(room: String, domestic: Int?, international: Int?): String? {
            val catalog = f.catalog.copy(benefitRules = listOf(rule(dom, domestic), rule(intl, international)), cardProgrammes = links)
            val state = DefaultBenefitsEngine().evaluate(catalog, f.instruments, emptyMap(), emptyList(), today)
            return CardLounges.visitsAt(CardLounges(catalog, directory, today).of(card).single { it.lounge.id == room }, state.entitlements)?.ruleSeries
        }
        assertEquals(dom.name, at("dom", 1, 5))
        assertEquals(intl.name, at("intl", 1, 5))
        assertEquals(dom.name, at("intl", null, 5), "unlimited comes first")
        assertEquals(dom.name, at("intl", 5, 5), "then the lower series")
    }

    @Test
    fun `each lounge benefit says which lists it has`() {
        val dom = BenefitType.DOMESTIC_AIRPORT_LOUNGE
        val intl = BenefitType.INTERNATIONAL_AIRPORT_LOUNGE
        val (first, second) = lounges(listOf(dom, intl), link(intl, zones = listOf(LinkZone.ABROAD))).lists(card)
        assertEquals(dom, first.rule.benefitType)
        assertTrue(first.lists.isEmpty())
        assertFalse(first.abroadOnly)
        assertEquals(listOf("List A"), second.lists.map { it.name })
        assertTrue(second.abroadOnly)
    }
}
