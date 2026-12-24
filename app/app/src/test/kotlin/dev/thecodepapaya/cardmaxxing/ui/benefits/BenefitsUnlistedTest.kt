package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Benefits for cards the list of cards does not have (P36): a card the user said is not listed is never asked about,
 * adds nothing and is not an error. Synthetic banks and cards only.
 */
class BenefitsUnlistedTest {
    private val f = FakeData
    private val catalog = BenefitsPreviewData.catalog
    private val settled = f.instruments.filterNot { it.id == f.NEW_CARD }
    private val unlisted = FakeUiSource.unlistedCard
    private val typed = FakeUiSource.typedBankCard
    private val fromMessages = FakeUiSource.cardFromMessages

    private fun build(cards: List<Instrument>, entitlements: EntitlementState? = null, catalog: CatalogSnapshot? = this.catalog) =
        BenefitsPresenter.build(catalog, cards, entitlements, "", f.TODAY)

    @Test fun allUnlistedIsNoBenefitsListedYetWithNothingToAnswer() {
        val s = BenefitsSamples.allUnlisted
        assertTrue(s.isEmpty)
        assertTrue(s.hasCards)
        assertEquals(0, s.unmappedCards)
        // Nothing is on its way for them, so the screen does not wait.
        assertFalse(s.entitlementsPending)
        // The same once the engine has run and found nothing.
        assertEquals(s, build(listOf(unlisted, typed), EntitlementState(FakeData.TODAY, emptyList(), emptyList())))
    }

    @Test fun unlistedCardsBesideListedOnesAddNothingAndNoNotice() {
        val with = BenefitsSamples.someUnlisted
        val without = build(settled, BenefitsPreviewData.entitlements)
        assertEquals(0, with.unmappedCards)
        assertFalse(with.isEmpty)
        assertEquals(without.summary, with.summary)
        assertEquals(without.ready, with.ready)
        assertEquals(without.close, with.close)
        assertEquals(without.earned, with.earned)
        assertEquals(without.rest, with.rest)
        assertEquals(without.loungeTotal, with.loungeTotal)
        // No row and no lounge names a card that is not listed.
        val ids = setOf(unlisted.id, typed.id)
        assertTrue((with.loungeEntitlements + with.otherBenefits).none { it.instrumentId in ids })
        assertTrue(with.lounges.none { l -> l.access.any { it.instrumentId in ids } })
    }

    @Test fun onlyACardThatStillNeedsAnAnswerIsCounted() {
        assertEquals(1, BenefitsSamples.oneToAnswer.unmappedCards)
        assertTrue(BenefitsSamples.oneToAnswer.isEmpty)
        assertEquals(1, build(settled + fromMessages + unlisted + typed, BenefitsPreviewData.entitlements).unmappedCards)
        // Hidden cards are never asked about.
        assertEquals(0, build(listOf(fromMessages.copy(archived = true), typed)).unmappedCards)
        // Answering either way ends it: not listed, or a card from the list.
        assertEquals(0, build(listOf(fromMessages.copy(unlisted = true))).unmappedCards)
        assertEquals(0, build(listOf(fromMessages.copy(productId = catalog.products.first().id))).unmappedCards)
    }

    @Test fun aProductTheListNoLongerHoldsCountsAsNone() {
        val gone = settled.first { it.isCard }.copy(productId = "nwb-withdrawn-credit")
        val s = build(listOf(gone))
        assertEquals(1, s.unmappedCards)
        assertFalse(s.entitlementsPending)
        // With no list on the phone a stored product stands.
        assertEquals(0, build(listOf(gone), catalog = null).unmappedCards)
        assertEquals(0, build(listOf(gone.copy(archived = true))).unmappedCards)
        assertEquals(0, build(f.instruments.filterNot { it.isCard }).unmappedCards)
    }

    @Test fun aCardListedByNameOnlyIsAnsweredAndTheScreenSaysNoBenefitsListed() {
        val nameOnly = catalog.copy(benefitRules = emptyList(), cardProgrammes = emptyList())
        val s = build(settled, null, nameOnly)
        assertEquals(0, s.unmappedCards)
        // No result is awaited for a card with no benefits on the list: the empty state shows at once.
        assertFalse(s.entitlementsPending)
        assertTrue(s.isEmpty)
        assertTrue(s.hasCards)
    }

    @Test fun withNoListOfCardsTheScreenWaitsForItAndNothingElse() {
        val s = BenefitsSamples.withoutCatalog
        assertFalse(s.catalogReady)
        assertFalse(s.isEmpty)
        assertFalse(s.entitlementsPending)
        assertTrue(s.hasCards)
    }
}
