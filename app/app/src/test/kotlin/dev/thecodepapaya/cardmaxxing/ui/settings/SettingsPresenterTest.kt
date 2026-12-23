package dev.thecodepapaya.cardmaxxing.ui.settings

import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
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
        assertEquals("23 Dec", SettingsPresenter.upcomingDate(LocalDate.of(2026, 12, 23), today))
        assertEquals("12 Jan", SettingsPresenter.upcomingDate(LocalDate.of(2027, 1, 12), today))
        assertEquals("1 Feb", SettingsPresenter.upcomingDate(LocalDate.of(2027, 2, 1), today))
        assertEquals("23 Jun", SettingsPresenter.upcomingDate(LocalDate.of(2027, 6, 23), today))
        assertEquals("24 Jun 2027", SettingsPresenter.upcomingDate(LocalDate.of(2027, 6, 24), today))
        assertEquals("22 Jun 2026", SettingsPresenter.upcomingDate(LocalDate.of(2026, 6, 22), today))
    }

    @Test fun cycleRowsUseTheUpcomingDateRule() {
        val rows = SettingsPresenter.cycleRows(f.catalog, f.instruments, f.cycles, f.TODAY)
        val aurora = rows.first { it.instrumentId == f.AURORA }
        assertEquals("5 Jan", aurora.nextStatement)
        assertEquals("23 Dec", aurora.nextDue)
        val harbor = rows.first { it.instrumentId == f.HARBOR }
        assertEquals("12 Jan", harbor.nextStatement)
        assertEquals("1 Feb", harbor.nextDue)
    }

    @Test fun cardWithoutProductIsUnmappedLikeOnCards() {
        val rows = SettingsPresenter.cycleRows(f.catalog, f.instruments, f.cycles, f.TODAY)
        assertFalse(rows.first { it.instrumentId == f.NEW_CARD }.mapped)
        assertTrue(rows.first { it.instrumentId == f.AURORA }.mapped)
        assertTrue(rows.first { it.instrumentId == f.HARBOR }.mapped)
    }

    @Test fun reviewCountIsInTheSupportingLine() {
        assertEquals("Nothing waiting", reviewSupporting(0))
        assertEquals("1 waiting for you", reviewSupporting(1))
        assertEquals("2 waiting for you", reviewSupporting(2))
    }

    @Test fun cardsGroupLinesSayEstimatedOrSetByYou() {
        val rows = SettingsPresenter.cycleRows(
            f.catalog,
            f.instruments.map { if (it.id == f.HARBOR) it.copy(statementDayOverride = 14) else it },
            f.cycles,
            f.TODAY,
        )
        val harbor = rows.first { it.instrumentId == f.HARBOR }
        assertEquals("Statement on the 14th", harbor.summary)
        assertEquals("Set by you · Next " + harbor.nextStatement, harbor.datesLine)
        val aurora = rows.first { it.instrumentId == f.AURORA }
        assertEquals("Statement on the 5th", aurora.summary)
        assertEquals("Estimated · Next " + aurora.nextStatement, aurora.datesLine)
        assertTrue(aurora.evidenceLine.endsWith("From statement SMS"))
        assertFalse(aurora.glyphName.contains(aurora.last4))
        assertEquals("Statement day not known yet", rows.first { it.instrumentId == f.NEW_CARD }.summary)
        assertEquals(null, rows.first { it.instrumentId == f.NEW_CARD }.datesLine)
    }

    @Test fun aboutShowsAppNameAndVersion() {
        val about = SettingsPresenter.aboutRow("0.1.0")
        assertEquals("CardMaxxing", about.appName)
        assertEquals("Version 0.1.0", about.version)
    }

    @Test fun licencesPointAtBundledFontTexts() {
        val paths = SettingsPresenter.licences.map { it.assetPath }
        assertEquals(listOf("licenses/fonts/Inter-OFL.txt", "licenses/fonts/Manrope-OFL.txt"), paths)
        paths.forEach { assertTrue(it, java.io.File("src/main/assets/$it").exists()) }
    }
}
