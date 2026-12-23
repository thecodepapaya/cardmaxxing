package app.cccompare.android.ui.settings

import app.cccompare.android.ui.preview.FakeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Settings-only presenter rules: the billing-cycle date rule, the glyph rule and the review line. All synthetic data. */
class SettingsPresenterTest {
    private val f = FakeData
    private val today = LocalDate.of(2026, 12, 23)

    @Test fun upcomingDatesShareOneRuleAcrossTheYearBoundary() {
        assertEquals("23 Dec", SettingsPresenter.upcomingDate(LocalDate.of(2026, 12, 23), today))
        assertEquals("12 Jan", SettingsPresenter.upcomingDate(LocalDate.of(2027, 1, 12), today))
        assertEquals("1 Feb", SettingsPresenter.upcomingDate(LocalDate.of(2027, 2, 1), today))
        assertEquals("23 Jun", SettingsPresenter.upcomingDate(LocalDate.of(2027, 6, 23), today))
        assertEquals("24 Jun 2027", SettingsPresenter.upcomingDate(LocalDate.of(2027, 6, 24), today))
        assertEquals("22 Jun 2026", SettingsPresenter.upcomingDate(LocalDate.of(2026, 6, 22), today))
    }

    @Test fun cycleRowsUseTheUpcomingDateRule() {
        val rows = SettingsPresenter.cycleRows(f.catalog, f.instruments, f.cycles, f.TODAY)
        val aurora = rows.first { it.instrumentId == f.AURORA }
        assertEquals("5 Jan", aurora.nextStatement)
        assertEquals("23 Dec", aurora.nextDue)
        val harbor = rows.first { it.instrumentId == f.HARBOR }
        assertEquals("12 Jan", harbor.nextStatement)
        assertEquals("1 Feb", harbor.nextDue)
    }

    @Test fun cardWithoutProductIsUnmappedLikeOnCards() {
        val rows = SettingsPresenter.cycleRows(f.catalog, f.instruments, f.cycles, f.TODAY)
        assertFalse(rows.first { it.instrumentId == f.NEW_CARD }.mapped)
        assertTrue(rows.first { it.instrumentId == f.AURORA }.mapped)
        assertTrue(rows.first { it.instrumentId == f.HARBOR }.mapped)
    }

    @Test fun reviewCountIsInTheSupportingLine() {
        assertEquals("Nothing waiting", reviewSupporting(0))
        assertEquals("1 waiting · you decide what gets sent", reviewSupporting(1))
        assertEquals("2 waiting · you decide what gets sent", reviewSupporting(2))
    }
}
