package dev.thecodepapaya.cardmaxxing.ui.settings

import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.SyncStatus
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
        assertEquals("None waiting", reviewSupporting(0))
        assertEquals("1 waiting", reviewSupporting(1))
        assertEquals("2 waiting", reviewSupporting(2))
        // The one the user chose not to send (r4) is not waiting for them.
        assertEquals(ReviewFakeData.queue.size - 1, SettingsPresenter.reviewCount(ReviewFakeData.queue))
    }

    @Test fun cardsGroupLinesSayEstimatedOrSetByYou() {
        val rows = SettingsPresenter.cycleRows(
            f.catalog,
            f.instruments.map { if (it.id == f.HARBOR) it.copy(statementDayOverride = 14) else it },
            f.cycles,
            f.TODAY,
        )
        val harbor = rows.first { it.instrumentId == f.HARBOR }
        assertEquals("Bill on the 14th", harbor.summary)
        assertEquals("Set by you · Next " + harbor.nextStatement, harbor.datesLine)
        val aurora = rows.first { it.instrumentId == f.AURORA }
        assertEquals("Bill on the 5th", aurora.summary)
        assertEquals("Estimated · Next " + aurora.nextStatement, aurora.datesLine)
        assertTrue(aurora.evidenceLine.endsWith("From your bill messages"))
        assertFalse(aurora.glyphName.contains(aurora.last4))
        assertEquals("Tap to add your bill date", rows.first { it.instrumentId == f.NEW_CARD }.summary)
        assertEquals(null, rows.first { it.instrumentId == f.NEW_CARD }.datesLine)
    }

    /** The next date always belongs to the day the user chose, even beside an estimate made for another day. */
    @Test fun nextBillFollowsTheChosenDay() {
        fun next(day: Int, today: LocalDate): String? = SettingsPresenter.cycleRows(
            f.catalog,
            f.instruments.map { if (it.id == f.HARBOR) it.copy(statementDayOverride = day) else it },
            f.cycles, // still says the 12th
            today,
        ).first { it.instrumentId == f.HARBOR }.nextStatement
        assertEquals("14 Jan", next(14, today)) // the 14th has passed this month
        assertEquals("28 Dec", next(28, today))
        assertEquals("23 Dec", next(23, today)) // today still counts
        assertEquals("31 Dec", next(31, today))
        assertEquals("28 Feb", next(31, LocalDate.of(2027, 2, 10))) // shorter month: its last day
        assertEquals("29 Feb", next(30, LocalDate.of(2028, 2, 10)))
        assertEquals("30 Apr", next(31, LocalDate.of(2027, 4, 30)))
        assertEquals("31 May", next(31, LocalDate.of(2027, 5, 1)))
    }

    @Test fun updatesRowSaysWhenItWasCheckedOrWhatToDo() {
        val ok = SyncStatus(120, 36, 42, f.NOW.minusSeconds(4 * 3600), null, false)
        fun row(s: SyncStatus) = SettingsPresenter.syncRow(s, f.NOW, f.TODAY)
        assertEquals("Update card info", row(ok).headline)
        assertEquals("Checked 4 hours ago", row(ok).detail)
        // The cause is never shown, only what the user can do.
        val failed = row(ok.copy(lastError = "java.net.ConnectException"))
        assertEquals("Couldn't check. Tap to try again.", failed.detail)
        assertTrue(row(ok.copy(catalogVersion = null)).detail!!.startsWith("Not downloaded yet"))
    }

    @Test fun diagnosticsAreHiddenUnlessTheBuildAsksForThem() {
        assertFalse(SettingsUiState().showDiagnostics)
        assertFalse(SettingsPreviewStates.basic.showDiagnostics)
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

    // ----- Any bank, any card. Invented banks and senders only. -----

    private fun anyCardRows(catalog: CatalogSnapshot? = f.catalog) = SettingsPresenter.cycleRows(
        catalog,
        f.instruments + FakeUiSource.unlistedCard + FakeUiSource.cardFromMessages + FakeUiSource.typedBankCard,
        f.cycles,
        f.TODAY,
    )

    @Test fun billDatesNameEveryCreditCardByTheOneRule() {
        val rows = anyCardRows()
        val unlisted = rows.first { it.instrumentId == FakeUiSource.UNLISTED }
        assertEquals("Northwind Summit", unlisted.glyphName)
        assertEquals("Northwind Summit ending 7001", unlisted.cardName)
        assertEquals("Bill on the 12th", unlisted.summary)
        val found = rows.first { it.instrumentId == FakeUiSource.FROM_MESSAGES }
        assertEquals("Credit card", found.glyphName)
        assertEquals("Credit card ending 4321", found.cardName)
        assertEquals("Tap to add your bill date", found.summary)
        assertTrue("a debit card has no bill", rows.none { it.instrumentId == FakeUiSource.TYPED_BANK })
        for (row in rows + anyCardRows(catalog = null)) {
            for (text in listOf(row.glyphName, row.cardName, row.summary)) assertFalse(text, text.contains("unknown", ignoreCase = true))
        }
    }

    @Test fun payByIsAskedOnlyForABankThatIsNotOnTheList() {
        val rows = anyCardRows()
        assertFalse(rows.first { it.instrumentId == f.AURORA }.asksPayBy)
        assertFalse(rows.first { it.instrumentId == f.NEW_CARD }.asksPayBy)
        val found = rows.first { it.instrumentId == FakeUiSource.FROM_MESSAGES }
        assertTrue(found.asksPayBy)
        assertEquals(null, found.payByDay)
        // A day set before stays in reach, whatever the bank.
        val unlisted = rows.first { it.instrumentId == FakeUiSource.UNLISTED }
        assertTrue(unlisted.asksPayBy)
        assertEquals(2, unlisted.payByDay)
        // With no list on the phone a listed bank cannot be told from a missing one: only a sender or a typed bank counts.
        val offline = anyCardRows(catalog = null)
        assertFalse(offline.first { it.instrumentId == f.AURORA }.asksPayBy)
        assertTrue(offline.first { it.instrumentId == FakeUiSource.FROM_MESSAGES }.asksPayBy)
        // A bank the installed list has dropped is not on the list.
        val dropped = SettingsPresenter.cycleRows(f.catalog.copy(issuers = f.catalog.issuers.filterNot { it.id == "nwb" }), f.instruments, f.cycles, f.TODAY)
        assertTrue(dropped.first { it.instrumentId == f.AURORA }.asksPayBy)
    }

    @Test fun aCardWhoseProductTheListDroppedDrawsAsNotChosen() {
        val rows = SettingsPresenter.cycleRows(f.catalog.copy(products = f.catalog.products.filterNot { it.id == "nwb-aurora-credit" }), f.instruments, f.cycles, f.TODAY)
        val aurora = rows.first { it.instrumentId == f.AURORA }
        assertFalse(aurora.mapped)
        assertEquals("Northwind credit card", aurora.glyphName)
    }
}
