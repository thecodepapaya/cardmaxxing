package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.cards.CardPerks
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.MessyCatalogSamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is not a benefit is listed on no screen, and a benefit stated twice counts once on every one (ui-design.md). */
class MessyCatalogTest {
    private val s = MessyCatalogSamples

    @Test fun everyScreenReadsAsWithACleanList() {
        // Only Card detail may differ, by the line that names rent.
        val rent = s.cardDetail().copy(notEarnedOn = null, perks = null, picker = null)
        assertEquals(s.cardDetail(s.clean).copy(notEarnedOn = null, perks = null, picker = null), rent)
        assertEquals(s.benefits(s.clean), s.benefits())
        assertEquals(s.home(s.clean), s.home())
        assertEquals(s.entitlements(s.clean), s.entitlements(s.messy))
    }

    @Test fun eachBenefitIsThereOnce() {
        assertEquals(
            listOf("Domestic airport lounge visits", "500 bonus points", "1% cashback on other spends"),
            s.cardDetail().benefits.map { it.title },
        )
        assertEquals(listOf("nwb-aurora-credit.milestone.v1"), s.home().gatesInProgress.map { it.ruleId })
        val perks = CardPerks(s.messy, FakeData.TODAY).of("nwb-aurora-credit")
        assertEquals(listOf("1% cashback on other spends", "500 bonus points"), perks.drop(1).map { it.text })
    }

    @Test fun cardDetailNamesWhatEarnsNothing() {
        assertEquals("Doesn't earn on: Fuel · Money added to wallets · Rent", s.cardDetail().notEarnedOn?.replace('\u00A0', ' '))
        assertEquals("Doesn't earn on: Fuel · Money added to wallets", s.cardDetail(s.clean).notEarnedOn?.replace('\u00A0', ' '))
        assertNull(s.cardDetail(FakeData.catalog).notEarnedOn)
    }

    @Test fun aCardWithNothingGivenHasNoBenefits() {
        val none = s.nothingGiven
        val detail = s.cardDetail(none)
        assertTrue(detail.benefits.isEmpty())
        assertNull(detail.notEarnedOn)
        assertFalse(s.home(none).showBenefits)
        assertTrue(s.benefits(none).otherBenefits.isEmpty())
        assertTrue(CardPerks(none, FakeData.TODAY).of("nwb-aurora-credit").isEmpty())
        assertTrue(CardPerks(none, FakeData.TODAY).byNameOnly("nwb-aurora-credit"))
    }
}
