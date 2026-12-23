package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import dev.thecodepapaya.cardmaxxing.ui.onboarding.OnboardingPresenter
import dev.thecodepapaya.cardmaxxing.ui.onboarding.PermissionStatus
import dev.thecodepapaya.cardmaxxing.ui.onboarding.StepState
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.review.ReviewPresenter
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsPresenter
import dev.thecodepapaya.cardmaxxing.ui.settings.parseOverride
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendFilters
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPeriod
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPresenter
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentersTest {
    private val f = FakeData

    @Test fun homeShowsTotalsWithReasonsGatesBalancesAndDues() {
        val s = HomePresenter.build(f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, 2, f.NOW, f.TODAY)
        val lounge = s.benefitTotals.first { it.type == BenefitType.DOMESTIC_AIRPORT_LOUNGE }
        assertEquals(4, lounge.available)
        assertEquals(listOf("Northwind Aurora Credit x4401", "Meridian Compass Debit x5566", "Lakeshore Harbor Credit x7720"), lounge.byCard.map { it.cardName })
        assertEquals("until 31 Dec", lounge.byCard.first().until)
        assertTrue(lounge.byCard[2].why.contains("unlocked by ₹61,000 spend last quarter"))

        // Only the current-period gate still to be met is listed.
        assertEquals(1, s.gatesInProgress.size)
        assertEquals("Railway lounge access", s.gatesInProgress.single().title)
        assertEquals("₹14,000", s.gatesInProgress.single().gate.remaining)

        assertEquals(2, s.balances.size)
        val savings = s.balances.first { it.instrumentId == f.SAVINGS }
        assertTrue(savings.estimated)
        assertEquals("₹42,110", savings.amount)
        assertTrue(savings.provenance.startsWith("Last observed"))
        assertEquals("Observed 2 days ago", s.balances.first { it.instrumentId == f.HARBOR }.provenance)

        assertEquals(listOf(f.AURORA, f.HARBOR), s.dues.map { it.instrumentId })
        assertEquals("₹8,450", s.dues[0].amount)
        assertFalse(s.dues[0].predicted)
        assertEquals("due today", s.dues[0].whenText)
        assertTrue(s.dues[1].predicted)
        assertEquals("₹4,500", s.dues[1].amount)

        assertEquals(1, s.unmappedCards)
        assertEquals(2, s.reviewCount)
    }

    @Test fun homeWithoutCatalogOrDataIsEmptyNotCrashing() {
        val s = HomePresenter.build(null, emptyList(), emptyList(), emptyList(), emptyList(), null, 0, f.NOW, f.TODAY)
        assertFalse(s.loading)
        assertTrue(s.benefitTotals.isEmpty() && s.balances.isEmpty() && s.dues.isEmpty())
    }

    @Test fun cardsSplitNewlyDetectedAndOfferSameIssuerProductsFirst() {
        val s = CardsPresenter.build(f.catalog, f.instruments, f.balances, f.NOW, f.TODAY)
        val newCard = s.newlyDetected.single()
        assertEquals(f.NEW_CARD, newCard.id)
        assertEquals("Northwind credit card x9087", newCard.name)
        assertTrue(newCard.needsMapping)
        // Only credit products, Northwind first.
        assertEquals(listOf("nwb-aurora-credit", "nwb-pulse-upi-credit", "lsb-harbor-credit"), newCard.mappingOptions.map { it.productId })
        assertEquals(listOf(f.HARBOR, f.AURORA), s.creditCards.map { it.id }) // sorted by display name
        assertEquals(listOf(f.COMPASS), s.debitCards.map { it.id })
        assertEquals(listOf(f.SAVINGS), s.bankAccounts.map { it.id })
        assertTrue(s.bankAccounts.single().mappingOptions.isEmpty())
        assertEquals("Available limit ₹1,85,500", s.creditCards.first { it.id == f.HARBOR }.headline)
    }

    @Test fun cardDetailCreditCardCycle() {
        val s = CardDetailPresenter.build(f.AURORA, f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, f.NOW, f.TODAY)
        val c = s.cycle!!
        assertEquals("6 Dec – 5 Jan 2027", c.window)
        assertEquals("₹4,809", c.spendThisCycle)
        assertEquals("₹4,249", c.unbilled)
        assertEquals("₹12,699", c.predictedStatement)
        assertNull(c.caveat)
        assertEquals("23 Dec", c.dueDate)
        assertEquals("₹8,450", c.dueAmount)
        assertEquals("₹923", c.minimumDue)
        val lounge = s.benefits.single()
        assertTrue(lounge.canLogUse)
        assertEquals("1 of 2 used", lounge.usage)
        assertEquals(listOf("Payment received", "Acme Store", "Acme Store", "Blue Kettle Cafe"), s.recent.map { it.title })
        assertTrue(s.recent.first().credit)
    }

    @Test fun cardDetailEstimatedCycleAndLockedGate() {
        val s = CardDetailPresenter.build(f.HARBOR, f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, f.NOW, f.TODAY)
        assertEquals("₹4,500", s.cycle!!.predictedStatement)
        assertNotNull(s.cycle!!.caveat)
        assertEquals("1 Feb 2027", s.cycle!!.dueDate)
        val rail = s.benefits.first { it.type == BenefitType.RAILWAY_LOUNGE }
        assertEquals(EntitlementStatus.LOCKED, rail.status)
        assertFalse(rail.canLogUse)
        assertEquals("₹14,000", rail.gate!!.remaining)
        assertEquals(61_000f / 75_000f, rail.gate!!.fraction, 1e-6f)
    }

    @Test fun cardDetailOverrideWinsAndUnknownDayGivesHint() {
        val withOverride = f.instruments.map { if (it.id == f.NEW_CARD) it.copy(statementDayOverride = 20) else it }
        val s = CardDetailPresenter.build(f.NEW_CARD, f.catalog, withOverride, f.events, f.balances, f.cycles, f.entitlements, f.NOW, f.TODAY)
        assertEquals("21 Dec – 20 Jan 2027", s.cycle!!.window)
        assertTrue(s.needsMapping)
        val noDay = CardDetailPresenter.build(f.NEW_CARD, f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, f.NOW, f.TODAY)
        assertNull(noDay.cycle)
        assertNotNull(noDay.cycleMissingHint)
    }

    @Test fun cardDetailDebitShowsMonthSpendAndMissingIdIsNotFound() {
        val s = CardDetailPresenter.build(f.COMPASS, f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, f.NOW, f.TODAY)
        assertEquals("₹899", s.monthSpend)
        assertNull(s.cycle)
        assertTrue(CardDetailPresenter.build(InstrumentId("nope"), f.catalog, f.instruments, f.events, f.balances, f.cycles, f.entitlements, f.NOW, f.TODAY).notFound)
    }

    @Test fun spendByCardRailAndPeriod() {
        val all = SpendPresenter.build(f.catalog, f.instruments, f.events, SpendFilters(), f.TODAY)
        assertEquals("₹9,898", all.total)
        assertEquals(5, all.count)
        assertEquals(mapOf("CARD" to "₹5,148", "UPI" to "₹4,750"), all.byRail.associate { it.key to it.amount })
        assertEquals("Card", all.byRail.first().label)
        assertEquals(1f, all.byRail.first().fraction)
        assertEquals("Uncategorised", all.byCategory.first { it.key == "" }.label)

        val upi = SpendPresenter.build(f.catalog, f.instruments, f.events, SpendFilters(rail = Rail.UPI), f.TODAY)
        assertEquals("₹4,750", upi.total)
        // UPI on the Harbor credit card counts as that card's spend (D35).
        assertEquals("₹4,500", upi.byCard.first { it.key == f.HARBOR.value }.amount)

        val aurora = SpendPresenter.build(f.catalog, f.instruments, f.events, SpendFilters(instrumentId = f.AURORA), f.TODAY)
        assertEquals("₹4,249", aurora.total)
        assertEquals("+₹560", aurora.transactions.first { it.refund }.amount)

        val last = SpendPresenter.build(f.catalog, f.instruments, f.events, SpendFilters(period = SpendPeriod.LAST_MONTH), f.TODAY)
        assertEquals("₹0", last.total)
        assertTrue(last.transactions.isEmpty())
    }

    @Test fun benefitsLoungeListLinksCardsThroughProgrammes() {
        val s = BenefitsPresenter.build(f.catalog, f.instruments, f.entitlements, "", f.TODAY)
        assertEquals(4, s.loungeEntitlements.size)
        val sky = s.lounges.first { it.id == "blr-t1-sky-lounge" }
        assertEquals(setOf(f.AURORA, f.HARBOR, f.COMPASS), sky.access.map { it.instrumentId }.toSet())
        assertEquals(1, sky.access.first { it.instrumentId == f.AURORA }.available)
        assertEquals(2, sky.access.first { it.instrumentId == f.HARBOR }.available)
        assertEquals(setOf("del-t3-meadow", "ndls-rail-rest"), BenefitsPresenter.build(f.catalog, f.instruments, f.entitlements, "delhi", f.TODAY).lounges.map { it.id }.toSet())
        assertEquals(listOf("ndls-rail-rest"), BenefitsPresenter.build(f.catalog, f.instruments, f.entitlements, "ndls", f.TODAY).lounges.map { it.id })
        // An unmapped card reaches no lounge.
        val unmapped = f.instruments.map { it.copy(productId = null) }
        assertTrue(BenefitsPresenter.build(f.catalog, unmapped, null, "", f.TODAY).lounges.isEmpty())
    }

    @Test fun reviewRowsAndUploadSafety() {
        val rows = ReviewPresenter.build(f.review, f.TODAY)
        assertEquals(listOf(RawSmsId("r1"), RawSmsId("r2")), rows.map { it.id })
        assertTrue(rows[0].canSend)
        assertFalse(rows[1].canSend) // instrument unknown: sending the text would not help
        assertTrue(ReviewPresenter.isUploadSafe("Txn of INR {AMT} on card XX{CARD4} on {DATE:dd-MMM-yy}"))
        assertFalse(ReviewPresenter.isUploadSafe("Txn of INR {AMT} ref 600112345678"))
        assertTrue(ReviewPresenter.isUploadSafe("OTP 123 valid"))
        val resolved = f.review.map { it.copy(item = it.item.copy(resolvedAt = f.NOW)) }
        assertTrue(ReviewPresenter.build(resolved, f.TODAY).isEmpty())
    }

    @Test fun settingsCyclesShowConfidenceOnlyHere() {
        val rows = SettingsPresenter.cycleRows(f.catalog, f.instruments, f.cycles, f.TODAY)
        val aurora = rows.first { it.instrumentId == f.AURORA }
        assertEquals("83%", aurora.confidence)
        assertEquals("5 of 6 observations agree", aurora.evidence)
        assertEquals("5th of the month", aurora.statementDay)
        assertEquals("From statement SMS", aurora.method)
        val unknown = rows.first { it.instrumentId == f.NEW_CARD }
        assertEquals("Unknown", unknown.statementDay)
        assertEquals("0%", unknown.confidence)
        val over = SettingsPresenter.cycleRows(f.catalog, f.instruments.map { if (it.id == f.AURORA) it.copy(statementDayOverride = 7) else it }, f.cycles, f.TODAY)
            .first { it.instrumentId == f.AURORA }
        assertEquals("Set by you", over.method)
        assertEquals("100%", over.confidence)
        assertEquals(7, over.overrideDay)
        // Debit cards and accounts have no cycle row.
        assertEquals(setOf(f.AURORA, f.HARBOR, f.NEW_CARD), rows.map { it.instrumentId }.toSet())
    }

    @Test fun overrideParsing() {
        assertEquals(null, parseOverride(" ").getOrThrow())
        assertEquals(31, parseOverride("31").getOrThrow())
        assertTrue(parseOverride("0").isFailure)
        assertTrue(parseOverride("32").isFailure)
        assertTrue(parseOverride("x").isFailure)
    }

    @Test fun onboardingFinishesOnlyWhenSetupSettles() {
        val running = OnboardingPresenter.build(PermissionStatus.GRANTED, SetupProgress(true, true, BackfillProgress.Running(10, 40)))
        assertFalse(running.canFinish)
        assertEquals(0.25f, running.steps[2].fraction!!, 1e-6f)
        assertTrue(OnboardingPresenter.build(PermissionStatus.GRANTED, SetupProgress(true, true, BackfillProgress.Done(40, 12, 2))).canFinish)
        val receiveOnly = OnboardingPresenter.build(PermissionStatus.RECEIVE_ONLY, SetupProgress(true, true, BackfillProgress.NotStarted))
        assertEquals(StepState.SKIPPED, receiveOnly.steps[2].state)
        assertTrue(receiveOnly.canFinish)
        assertFalse(OnboardingPresenter.build(PermissionStatus.GRANTED, SetupProgress(false, true, BackfillProgress.Done(1, 1, 0))).canFinish)
        assertEquals(StepState.TODO, OnboardingPresenter.build(PermissionStatus.UNKNOWN, null).steps[0].state)
    }
}
