package app.cccompare.android.ui.home

import app.cccompare.android.ui.preview.FakeData
import app.cccompare.core.model.BenefitType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The home dashboard's presentation: headline, attention list, partial states and text shaping. Synthetic data only. */
class HomePresenterTest {
    private val f = FakeData
    private val nbsp = '\u00A0'

    private fun full(reviewCount: Int = 2) =
        HomePresenter.build(f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, reviewCount, f.NOW, f.TODAY)

    @Test fun headlineIsTheBenefitWithMostAvailableAndSaysTheExpiryOnce() {
        val s = full()
        val h = s.headline!!
        assertEquals(BenefitType.DOMESTIC_AIRPORT_LOUNGE, h.type)
        assertEquals(4, h.available)
        assertEquals("domestic airport lounge${nbsp}visits", h.unit)
        assertEquals("until 31 Dec", h.sharedUntil)
        assertEquals("Across 3 cards · until 31 Dec", h.summary)
        // Railway lounge has nothing available, so it is not listed under the headline.
        assertTrue(s.moreAvailable.isEmpty())
    }

    @Test fun contributionRowsCarryGlyphDigitsAndTheEngineReason() {
        val rows = full().headline!!.byCard
        assertEquals(listOf("4401", "5566", "7720"), rows.map { it.last4 })
        assertEquals(listOf("Aurora Credit", "Compass Debit", "Harbor Credit"), rows.map { it.shortName })
        assertEquals("Included with the${nbsp}card", rows[0].reason)
        assertEquals("1 of 2 used", rows[0].usage)
        assertNull(rows[1].usage)
        assertEquals("1 of 2 used", rows[0].caption)
        assertNull(rows[1].caption)
        assertEquals("Unlocked by ₹61,000 spend last${nbsp}quarter", rows[2].reason)
        // The verbatim engine text stays available.
        assertTrue(rows[2].why.startsWith("2 domestic airport lounge visits this quarter on Lakeshore Harbor Credit x7720"))
    }

    @Test fun attentionListsNewCardThenReview() {
        val a = full().attention
        assertEquals(listOf(AttentionKind.NEW_CARD, AttentionKind.REVIEW), a.map { it.kind })
        assertEquals("Northwind credit card${nbsp}x9087", a[0].title)
        assertEquals("2 messages to review", a[1].title)
        assertEquals("1 message to review", full(reviewCount = 1).attention[1].title)
        assertTrue(full(reviewCount = 0).attention.none { it.kind == AttentionKind.REVIEW })
    }

    @Test fun gateSaysWhatItUnlocks() {
        val g = full().gatesInProgress.single()
        assertEquals(BenefitType.RAILWAY_LOUNGE, g.type)
        assertEquals("Unlocks 1 railway lounge visit this quarter", g.unlocks)
        assertEquals("Harbor Credit${nbsp}x7720", g.cardName)
    }

    @Test fun duesUseCompactNamesSoTheDigitsStayVisible() {
        val s = full()
        assertEquals(listOf("Aurora Credit${nbsp}x4401", "Harbor Credit${nbsp}x7720"), s.dues.map { it.instrumentName })
        // Without a catalog there is no product name to shorten.
        val bare = HomePresenter.build(null, f.instruments, f.events, f.balances, f.cycles, null, 0, f.NOW, f.TODAY)
        assertTrue(bare.dues.first().instrumentName.endsWith("x4401"))
    }

    @Test fun dateLineAndInstrumentsFlag() {
        val s = full()
        assertEquals("Wednesday, 23 December", s.dateLine)
        assertTrue(s.hasInstruments)
        assertTrue(s.catalogReady)
        assertNull(s.error)
    }

    @Test fun catalogNotDownloadedStillShowsDuesAndBalances() {
        val s = HomePresenter.build(null, f.instruments, f.events, f.balances, f.cycles, null, 0, f.NOW, f.TODAY)
        assertFalse(s.catalogReady)
        assertNull(s.headline)
        assertTrue(s.hasInstruments)
        assertEquals(2, s.balances.size)
        assertTrue(s.dues.isNotEmpty())
    }

    @Test fun nothingKnownYetIsTheEmptyState() {
        val s = HomePresenter.build(f.catalog, emptyList(), emptyList(), emptyList(), emptyList(), null, 0, f.NOW, f.TODAY)
        assertFalse(s.loading)
        assertFalse(s.hasInstruments)
        assertTrue(s.attention.isEmpty())
    }

    @Test fun textShapingHelpers() {
        assertEquals("a b${nbsp}c", HomePresenter.noWidow("a b c"))
        assertEquals("single", HomePresenter.noWidow("single"))
        assertEquals("Meridian bank account${nbsp}x778", HomePresenter.keepLast4("Meridian bank account x778"))
        assertEquals("Card xray", HomePresenter.keepLast4("Card xray"))
        assertEquals("Included with the card", HomePresenter.reasonOf("1 visit this month on A x1: included with the card"))
        assertEquals("No colon here", HomePresenter.reasonOf("no colon here"))
        assertEquals("1 of 2 used", HomePresenter.usageOf("1 visit this month on A x1: included with the card (1 of 2 used)"))
        assertNull(HomePresenter.usageOf("1 visit this month on A x1: included with the card"))
        assertEquals("use", HomePresenter.noun(BenefitType.FEE_WAIVER, 1))
        assertEquals("railway lounge visits", HomePresenter.noun(BenefitType.RAILWAY_LOUNGE, 0))
    }

    @Test fun previewStatesBuild() {
        assertTrue(HomePreviewStates.loading().loading)
        assertEquals(HomeViewModel.LOAD_ERROR, HomePreviewStates.error().error)
        assertTrue(HomePreviewStates.settled().attention.isEmpty())
        assertTrue(HomePreviewStates.overdue().dues.first().whenText.startsWith("overdue"))
        assertNull(HomePreviewStates.noBenefits().headline)
    }
}
