package dev.thecodepapaya.cardmaxxing.ui.home

import org.junit.Assert.assertNotEquals
import dev.thecodepapaya.cardmaxxing.core.model.catalog.PeriodType
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.ui.design.GlyphFace
import dev.thecodepapaya.cardmaxxing.ui.source.nowListedOffers
import dev.thecodepapaya.cardmaxxing.ui.source.NowListedOffer
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.benefits.BenefitsPresenter
import dev.thecodepapaya.cardmaxxing.ui.design.Tone
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The home dashboard's presentation: headline, attention list, partial states and text shaping. Synthetic data only. */
class HomePresenterTest {
    private val f = FakeData
    private val nbsp = '\u00A0'

    private fun full(notCounted: Int = 2) =
        HomePresenter.build(f.catalog, f.instruments, f.events, f.cycles, f.entitlements, 2, f.TODAY, notCounted = notCounted)

    @Test fun headlineIsTheBenefitWithMostAvailableAndSaysTheExpiryOnce() {
        val s = full()
        val h = s.headline!!
        assertEquals(BenefitType.DOMESTIC_AIRPORT_LOUNGE, h.type)
        assertEquals(4, h.available)
        assertEquals("domestic airport lounge${nbsp}visits", h.unit)
        assertEquals("use by 31 Dec", h.sharedUntil)
        assertEquals("On${nbsp}3${nbsp}cards · use${nbsp}by${nbsp}31${nbsp}Dec", h.summary)
        // Railway lounge has nothing available, so it is not listed under the headline.
        assertTrue(s.moreAvailable.isEmpty())
    }

    @Test fun contributionRowsCarryGlyphDigitsAndTheEngineReason() {
        val rows = full().headline!!.byCard
        assertEquals(listOf("4401", "5566", "7720"), rows.map { it.last4 })
        assertEquals(listOf("Aurora Credit", "Compass Debit", "Harbor Credit"), rows.map { it.shortName })
        assertEquals("Comes with your${nbsp}card.", rows[0].reason)
        assertEquals("1 of 2 used", rows[0].usage)
        assertNull(rows[1].usage)
        assertEquals("1 of 2 used", rows[0].caption)
        assertNull(rows[1].caption)
        assertEquals("Unlocked because you spent ₹61,000 last${nbsp}quarter.", rows[2].reason)
        // The verbatim engine text stays available.
        assertTrue(rows[2].why.startsWith("2 domestic airport lounge visits this quarter on Lakeshore Harbor Credit x7720"))
    }

    @Test fun attentionAsksWhichCardThisIsAndLeavesReviewToTheSettingsDot() {
        val s = full()
        val a = s.attention.single()
        assertEquals(AttentionKind.NEW_CARD, a.kind)
        assertEquals("Which card is this?", a.title)
        assertEquals("Northwind credit card ending${nbsp}9087", a.body)
        assertEquals(2, s.reviewCount)
    }

    @Test fun spentThisMonthLeadsAndMatchesSpend() {
        val spent = full().spent!!
        assertEquals("₹9,898", spent.amount)
        // No messages from before last month, so there is nothing fair to compare with: the dates it covers instead.
        assertEquals("1 – 23 Dec", spent.caption.replace(nbsp, ' '))
        assertEquals("2 messages not counted", spent.note)
        assertEquals("1 message not counted", full(notCounted = 1).spent!!.note)
        assertNull(full(notCounted = 0).spent!!.note)
    }

    @Test fun spentThisMonthComparesOnlyWithAFullLastMonth() {
        val any = f.events.filterIsInstance<Spend>().first()
        fun spend(id: String, at: String, paise: Long) = any.copy(id = EventId(id), occurredAt = Instant.parse(at), amount = Paise(paise))
        val november = spend("nov", "2026-11-10T06:00:00Z", 1_000_000)
        val lateNovember = spend("nov-late", "2026-11-28T06:00:00Z", 5_000_000)
        val october = spend("oct", "2026-10-10T06:00:00Z", 100_000)
        fun caption(events: List<Event>) = HomePresenter.spentThisMonth(events, f.TODAY, readingMessages = false).caption.replace(nbsp, ' ')
        // ₹9,898 against ₹10,000 by the 23rd; what came after the 23rd is left out.
        assertEquals("₹102 less than this time last month", caption(f.events + november + lateNovember + october))
        // Messages begin inside last month: its figure may be short, so no comparison.
        assertEquals("1 – 23 Dec", caption(f.events + november + lateNovember))
        assertEquals("No spends found yet this month", caption(emptyList()))
        val refund = f.events.filterIsInstance<Refund>().first()
        fun back(paise: Long) = refund.copy(id = EventId("back"), amount = Paise(paise))
        val lunch = spend("lunch", "2026-12-10T06:00:00Z", 50_000)
        // Refunds took it all off: there were spends, so the zero never claims there were none.
        assertEquals("After ₹500 in refunds", caption(listOf(lunch, back(50_000))))
        assertEquals("₹0", HomePresenter.spentThisMonth(listOf(lunch, back(50_000)), f.TODAY, readingMessages = false).amount)
        assertEquals("No spends found yet this month", caption(listOf(back(50_000))))
    }

    @Test fun hiddenCardsAreLeftOutOfTheTotalAndTheComparison() {
        val any = f.events.filterIsInstance<Spend>().first()
        fun spend(id: String, card: InstrumentId, at: String, paise: Long) =
            any.copy(id = EventId(id), instrumentId = card, occurredAt = Instant.parse(at), amount = Paise(paise))
        val events = f.events + listOf(
            spend("oct", f.AURORA, "2026-10-10T06:00:00Z", 100_000),
            spend("nov-a", f.AURORA, "2026-11-10T06:00:00Z", 1_000_000),
            spend("nov-h", f.HARBOR, "2026-11-11T06:00:00Z", 700_000),
        )
        fun spent(hideHarbor: Boolean) = HomePresenter.build(
            f.catalog, f.instruments.map { if (it.id == f.HARBOR) it.copy(archived = hideHarbor) else it },
            events, f.cycles, f.entitlements, 0, f.TODAY,
        ).spent!!
        assertEquals("₹9,898", spent(false).amount)
        assertEquals("₹7,102 less than this time last month", spent(false).caption.replace(nbsp, ' '))
        // Without Harbor: ₹4,500 less this month, ₹7,000 less in the month before.
        assertEquals("₹5,398", spent(true).amount)
        assertEquals("₹4,602 less than this time last month", spent(true).caption.replace(nbsp, ' '))
        // Everything on hidden cards is the same as nothing at all.
        val none = HomePresenter.build(f.catalog, f.instruments.map { it.copy(archived = true) }, events, f.cycles, null, 0, f.TODAY)
        assertFalse(none.hasActivity)
        assertEquals("₹0", none.spent!!.amount)
    }

    @Test fun onlyThisMonthsUnreadMessagesAreNotCounted() {
        val e = f.review.first()
        fun at(time: String, r: ReviewReason = e.item.reason) =
            e.copy(item = e.item.copy(reason = r), sms = e.sms.copy(receivedAt = Instant.parse(time)))
        val august = at("2026-08-10T06:00:00Z")
        val declined = at("2026-12-10T06:00:00Z", ReviewReason.UPLOAD_DECLINED)
        val resolved = e.copy(item = e.item.copy(resolvedAt = f.NOW))
        // 30 November, 23:00 UTC is already 1 December in India.
        val firstNight = at("2026-11-30T23:00:00Z")
        assertEquals(0, HomePresenter.notCountedThisMonth(listOf(august, resolved), f.TODAY))
        assertEquals(3, HomePresenter.notCountedThisMonth(listOf(august, declined, firstNight, e), f.TODAY))
        assertEquals(f.review.size, HomePresenter.notCountedThisMonth(f.review, f.TODAY))
    }

    @Test fun meterScaleMatchesBenefits() {
        val ents = f.entitlements.entitlements
        assertEquals(5, full().headline!!.quota)
        // Aurora's visits are used up: it gives nothing now, but its visits stay part of the scale. Locked ones never are.
        val used = f.entitlements.copy(
            entitlements = ents.map {
                when (it.instrumentId) {
                    f.AURORA -> it.copy(status = EntitlementStatus.EXHAUSTED, used = 2, available = 0)
                    f.COMPASS -> it.copy(status = EntitlementStatus.LOCKED, available = 0)
                    else -> it
                }
            },
            totals = f.entitlements.totals.map { t ->
                t.contributions.filter { it.instrumentId == f.HARBOR }.let { c -> t.copy(available = c.sumOf { it.available }, contributions = c) }
            },
        )
        val h = HomePresenter.build(f.catalog, f.instruments, f.events, f.cycles, used, 0, f.TODAY).headline!!
        assertEquals(2 to 4, h.available to h.quota)
        val benefits = BenefitsPresenter.build(f.catalog, f.instruments, used, "", f.TODAY)
        assertEquals(benefits.summary.first { it.key == "airport" }.quota, h.quota)
    }

    @Test fun aPaidMinimumIsSaidNotAskedForAgain() {
        val row = full().dues.single()
        assertTrue(row.minimumPaid)
        assertNull(row.minimumDue)
        // Nothing paid yet: the minimum is what the row asks for.
        val unpaid = HomePresenter.build(f.catalog, f.instruments, f.events.filterNot { it is PaymentReceived }, f.cycles, f.entitlements, 0, f.TODAY).dues.single()
        assertFalse(unpaid.minimumPaid)
        assertEquals("₹923", unpaid.minimumDue)
        assertEquals("₹18,450", unpaid.amount)
    }

    @Test fun anExpectedBillShowsOnlyWhenItIsClose() {
        assertTrue(full().laterBills.isEmpty())
        val s = HomePresenter.build(f.catalog, f.instruments, f.events, f.cycles, f.entitlements, 0, LocalDate.of(2027, 1, 12))
        val harbor = s.laterBills.single { it.instrumentId == f.HARBOR }
        assertTrue(harbor.predicted)
        assertEquals("around 1 Feb", harbor.whenText.replace(nbsp, ' '))
        assertEquals(Tone.Neutral, harbor.urgency)
        assertTrue(s.dues.none { it.predicted })
    }

    @Test fun noBillsIsOnlySaidWhenTheMessagesWereRead() {
        assertEquals("No bills right now. They show here when your bank texts you.", noBills(smsOff = false, reading = false).replace(nbsp, ' '))
        assertFalse(noBills(smsOff = true, reading = false).contains("No bills"))
        assertFalse(noBills(smsOff = false, reading = true).contains("No bills"))
    }

    @Test fun aCardAddedByHandWithoutSmsHasBenefitsButNoActivity() {
        val s = HomePreviewStates.handAdded()
        assertFalse(s.hasActivity)
        assertTrue(s.hasCards)
        assertEquals(1, s.headline!!.available)
        assertTrue(full().hasActivity)
    }

    @Test fun whileMessagesAreReadTheTotalSaysItMayGrow() {
        val s = HomePresenter.build(f.catalog, f.instruments, f.events, f.cycles, f.entitlements, 0, f.TODAY, readingMessages = true)
        assertTrue(s.readingMessages)
        assertEquals("So far. We're still reading your bank messages", s.spent!!.caption.replace(nbsp, ' '))
    }

    @Test fun onlyMessagesTheUserCanHelpWithAreRaised() {
        val e = f.review.first()
        fun with(r: ReviewReason) = e.copy(item = e.item.copy(reason = r))
        assertEquals(f.review.size, HomePresenter.needingTheUser(f.review))
        // One the user kept to themself is not raised; one that could not be sent needs their OK again, so it is.
        assertEquals(1, HomePresenter.needingTheUser(listOf(with(ReviewReason.BACKEND_UNAVAILABLE), with(ReviewReason.UPLOAD_DECLINED))))
    }

    @Test fun headlineLabelAgreesWithItsCount() {
        val h = full().headline!!
        assertEquals("Domestic airport lounge${nbsp}visits", h.label)
        assertEquals(h.byCard.map { it.instrumentId }, h.faces.map { it.id })
        assertEquals(h.byCard.map { it.last4 }, h.faces.map { it.last4 })
    }

    @Test fun gateSaysWhatItUnlocks() {
        val g = full().gatesInProgress.single()
        assertEquals(BenefitType.RAILWAY_LOUNGE, g.type)
        assertEquals("Unlocks 1 railway lounge${nbsp}visit", g.reward)
        assertEquals("Spend ₹14,000 more by 31 Dec", g.ask.replace(nbsp, ' '))
        assertEquals("Harbor Credit ending${nbsp}7720", g.cardName)
    }

    @Test fun billNamesAreShortButSpokenInFull() {
        val s = full()
        assertEquals(listOf("Aurora Credit ending${nbsp}4401"), s.dues.map { it.instrumentName })
        assertEquals(listOf("Aurora${nbsp}··4401"), s.dues.map { it.shortName })
        // Without a catalog there is no product name to shorten.
        val bare = HomePresenter.build(null, f.instruments, f.events, f.cycles, null, 0, f.TODAY)
        assertTrue(bare.dues.first().instrumentName.endsWith("ending${nbsp}4401"))
        assertEquals("Card${nbsp}··4401", bare.dues.first().shortName)
    }

    @Test fun contributionCountsCarryTheirUnit() {
        val rows = full().headline!!.byCard
        assertEquals(listOf("visit", "visit", "visits"), rows.map { it.availableUnit })
        assertEquals("uses", HomePresenter.shortNoun(BenefitType.FEE_WAIVER, 3))
    }

    @Test fun dueUrgencyIsWorkedOutInThePresenter() {
        val s = full()
        assertEquals(listOf(Tone.Warning), s.dues.map { it.urgency })
        assertEquals("23" to "Dec", s.dues[0].day to s.dues[0].month)
        assertEquals(Tone.Negative, HomePresenter.dueTone(-1))
        assertEquals(Tone.Warning, HomePresenter.dueTone(0))
        assertEquals(Tone.Warning, HomePresenter.dueTone(3))
        assertEquals(Tone.Neutral, HomePresenter.dueTone(4))
        val overdue = HomePreviewStates.overdue().dues
        assertEquals(listOf(Tone.Negative, Tone.Warning), overdue.map { it.urgency })
        assertEquals("was due 2 days ago", overdue[0].whenText)
        assertEquals("21 Dec", overdue[0].dueDateText)
    }

    @Test fun noBenefitsStateAsksForTheMappingOnce() {
        val s = HomePreviewStates.noBenefits()
        assertNull(s.headline)
        assertTrue(s.unmappedCards > 0)
        assertTrue(s.attention.none { it.kind == AttentionKind.NEW_CARD })
        // Before the list of cards arrives the benefits section says to connect, and that is the one message.
        assertTrue(HomePreviewStates.catalogPending().attention.none { it.kind == AttentionKind.NEW_CARD })
    }

    @Test fun dateLineAndInstrumentsFlag() {
        val s = full()
        assertEquals("Wednesday, 23 December", s.dateLine)
        assertTrue(s.hasInstruments)
        assertTrue(s.catalogReady)
        assertNull(s.error)
    }

    @Test fun catalogNotDownloadedStillShowsSpendAndDues() {
        val s = HomePresenter.build(null, f.instruments, f.events, f.cycles, null, 0, f.TODAY)
        assertFalse(s.catalogReady)
        assertNull(s.headline)
        assertTrue(s.hasInstruments)
        assertEquals("₹9,898", s.spent!!.amount)
        assertTrue(s.dues.isNotEmpty())
    }

    @Test fun nothingKnownYetIsTheEmptyState() {
        val s = HomePresenter.build(f.catalog, emptyList(), emptyList(), emptyList(), null, 0, f.TODAY)
        assertFalse(s.loading)
        assertFalse(s.hasInstruments)
        assertTrue(s.attention.isEmpty())
    }

    @Test fun textShapingHelpers() {
        assertEquals("a b${nbsp}c", HomePresenter.noWidow("a b c"))
        assertEquals("single", HomePresenter.noWidow("single"))
        assertEquals("1 of 2 used", HomePresenter.usageOf("1 visit this month on A x1: included with the card (1 of 2 used)"))
        assertNull(HomePresenter.usageOf("1 visit this month on A x1: included with the card"))
        assertEquals("use", HomePresenter.noun(BenefitType.FEE_WAIVER, 1))
        assertEquals("railway lounge visits", HomePresenter.noun(BenefitType.RAILWAY_LOUNGE, 0))
    }

    @Test fun previewStatesBuild() {
        assertTrue(HomePreviewStates.loading().loading)
        assertEquals(HomeViewModel.LOAD_ERROR, HomePreviewStates.error().error)
        assertTrue(HomePreviewStates.settled().attention.isEmpty())
        assertTrue(HomePreviewStates.overdue().dues.first().whenText.startsWith("was due"))
        assertNull(HomePreviewStates.noBenefits().headline)
    }

    // ----- Any bank, any card (P36) -----------------------------------------------------------------------------

    private val settled = f.instruments.filterNot { it.id == f.NEW_CARD }
    private val unlisted = FakeUiSource.unlistedCard
    private val typed = FakeUiSource.typedBankCard
    private val fromMessages = FakeUiSource.cardFromMessages

    private fun home(catalog: CatalogSnapshot? = f.catalog, cards: List<Instrument>, entitlements: EntitlementState? = f.entitlements, offers: List<NowListedOffer> = emptyList()) =
        HomePresenter.build(catalog, cards, f.events, f.cycles, entitlements, 0, f.TODAY, offers = offers)

    private fun shown(s: HomeUiState): List<String> =
        s.attention.flatMap { listOf(it.title, it.body) } + s.dues.map { it.instrumentName } + listOfNotNull(s.spent?.caption)

    @Test fun aCardTheUserSaidIsNotListedIsNeverAskedAbout() {
        val s = home(cards = settled + unlisted + typed)
        assertEquals(0, s.unmappedCards)
        assertTrue(s.attention.none { it.kind == AttentionKind.NEW_CARD })
        // The listed cards beside it are untouched: same headline, still shown.
        assertEquals(HomePreviewStates.settled().headline, s.headline)
        assertTrue(s.showBenefits)
    }

    @Test fun whenEveryCardIsAnsweredAndNoneHasBenefitsTheSectionIsLeftOut() {
        val s = home(cards = listOf(unlisted, typed), entitlements = null)
        assertTrue(s.hasCards)
        assertEquals(0, s.unmappedCards)
        assertFalse(s.showBenefits)
        assertTrue(s.attention.isEmpty())
        // The engine having run and found nothing changes nothing.
        assertFalse(home(cards = listOf(unlisted, typed), entitlements = EntitlementState(FakeData.TODAY, emptyList(), emptyList())).showBenefits)
        // The preview state is this case, with spending on the card.
        val preview = HomePreviewStates.unlistedOnly()
        assertFalse(preview.showBenefits)
        assertTrue(preview.hasActivity)
        assertTrue(preview.attention.isEmpty())
    }

    @Test fun aCardListedByNameOnlyIsAnsweredAndAddsNoSection() {
        val nameOnly = f.catalog.copy(benefitRules = emptyList())
        val s = home(catalog = nameOnly, cards = settled, entitlements = EntitlementState(FakeData.TODAY, emptyList(), emptyList()))
        assertEquals(0, s.unmappedCards)
        assertFalse(s.showBenefits)
        assertTrue(s.attention.isEmpty())
    }

    @Test fun aCardThatStillNeedsAnAnswerIsAskedAboutOnce() {
        // Nothing to use: the benefits card asks, so the row below does not repeat it.
        val asking = home(cards = listOf(fromMessages, typed), entitlements = null)
        assertEquals(1, asking.unmappedCards)
        assertTrue(asking.showBenefits)
        assertTrue(asking.attention.isEmpty())
        // Benefits to show: the row asks, naming the card without guessing a bank from the sender.
        val row = home(cards = settled + fromMessages + typed).attention.single()
        assertEquals(AttentionKind.NEW_CARD, row.kind)
        assertEquals("Which card is this?", row.title)
        assertTrue(row.body, row.body.endsWith("ending${nbsp}4321"))
        assertFalse(row.body, row.body.contains("TDWTRB"))
    }

    @Test fun aProductTheListNoLongerHoldsCountsAsNone() {
        val gone = f.instruments.first { it.id == f.AURORA }.copy(productId = "nwb-withdrawn-credit")
        assertEquals(1, home(cards = listOf(gone), entitlements = null).unmappedCards)
        // With no list on the phone there is nothing to check it against: no prompt.
        assertEquals(0, home(catalog = null, cards = listOf(gone), entitlements = null).unmappedCards)
        // Hidden cards are never asked about.
        assertEquals(0, home(cards = listOf(gone.copy(archived = true)), entitlements = null).unmappedCards)
    }

    @Test fun finishSettingUpOffersOneThingInOrder() {
        // A benefit that waits for a bill date, on a rule that follows the bill.
        val rule = f.catalog.benefitRules.first { r -> f.entitlements.entitlements.any { it.ruleId == r.id } }
        val catalog = f.catalog.copy(benefitRules = f.catalog.benefitRules.map { if (it.id == rule.id) it.copy(period = PeriodType.STATEMENT_CYCLE) else it })
        val waiting = f.entitlements.entitlements.first { it.ruleId == rule.id }
        val ents = f.entitlements.copy(entitlements = f.entitlements.entitlements + waiting.copy(status = EntitlementStatus.NEEDS_SETUP))

        val all = settled + fromMessages + unlisted
        val s = home(catalog, all, ents, nowListedOffers(all, catalog))
        assertEquals(listOf(AttentionKind.NEW_CARD, AttentionKind.NOW_LISTED, AttentionKind.NEEDS_SETUP), s.attention.map { it.kind })

        val answered = settled + unlisted
        assertEquals(
            listOf(AttentionKind.NOW_LISTED, AttentionKind.NEEDS_SETUP),
            home(catalog, answered, ents, nowListedOffers(answered, catalog)).attention.map { it.kind },
        )
        assertEquals(listOf(AttentionKind.NEEDS_SETUP), home(catalog, settled, ents).attention.map { it.kind })
    }

    @Test fun nowListedNamesTheBankAndShowsTheCard() {
        val cards = settled + unlisted
        val offers = nowListedOffers(cards, f.catalog)
        assertEquals(unlisted.id, offers.single().card.id)
        val row = home(cards = cards, offers = offers).attention.single()
        assertEquals(AttentionKind.NOW_LISTED, row.kind)
        // The card as every screen names it, without the digits its glyph shows; then the question.
        assertEquals("Northwind Summit", row.title)
        assertEquals("We now list Northwind cards. Is yours one of them?", row.body.replace(nbsp, ' '))
        assertEquals(GlyphFace(unlisted.last4, unlisted.id), row.card)
        // Only one such row, whatever is offered.
        val two = cards + unlisted.copy(id = InstrumentId("card-unlisted-2"), last4 = "7002")
        assertEquals(1, home(cards = two, offers = nowListedOffers(two, f.catalog)).attention.count { it.kind == AttentionKind.NOW_LISTED })
    }

    @Test fun nowListedAcrossBanksNamesNoBank() {
        val offer = nowListedOffers(settled + unlisted, f.catalog).single()
        val row = home(cards = settled + unlisted, offers = listOf(offer.copy(bank = null))).attention.single()
        assertEquals("We now list cards like yours. Is yours one of them?", row.body.replace(nbsp, ' '))
    }

    @Test fun nowListedIsNotOfferedForACardThatIsHiddenOrDeclinedOrChosen() {
        val offers = nowListedOffers(settled + unlisted, f.catalog)
        // The offer outlived the card's state by a moment: the row follows the card.
        assertTrue(home(cards = settled + unlisted.copy(archived = true), offers = offers).attention.isEmpty())
        assertTrue(home(cards = settled, offers = offers).attention.isEmpty())
        // "None of these" is remembered for those cards.
        val declined = unlisted.copy(declinedProductIds = offers.single().products.map { it.id })
        assertTrue(nowListedOffers(settled + declined, f.catalog).isEmpty())
        assertTrue(HomePreviewStates.nowListed().attention.single().kind == AttentionKind.NOW_LISTED)
    }

    @Test fun withNoListOfCardsAndBanksNobodyListedHomeStillWorks() {
        val s = HomePreviewStates.withoutCatalog()
        assertFalse(s.catalogReady)
        assertTrue(s.hasInstruments)
        assertTrue(s.hasCards)
        assertTrue(s.hasActivity)
        assertNotEquals("₹0", s.spent!!.amount)
        // Benefits wait for the list, and the section says so: that is the one message. The card that needs an answer
        // is still counted, and is asked about once there is a list to choose from.
        assertTrue(s.showBenefits)
        assertEquals(1, s.unmappedCards)
        assertTrue(s.attention.isEmpty())
    }

    @Test fun noScreenTextSaysUnknown() {
        for (s in listOf(HomePreviewStates.unlistedOnly(), HomePreviewStates.nowListed(), HomePreviewStates.unknownBanks(), HomePreviewStates.withoutCatalog())) {
            for (t in shown(s)) assertFalse(t, Regex("unknown|unsupported|unmapped", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
    }

    @Test fun aPaymentNotInRupeesYetIsBesideTheTotalAndStopsTheComparison() {
        val usd = dev.thecodepapaya.cardmaxxing.ui.preview.SpendFakeData.abroad.first()
        val any = f.events.filterIsInstance<Spend>().first()
        fun spend(id: String, at: String) = any.copy(id = EventId(id), occurredAt = Instant.parse(at), amount = Paise(1_000_000))
        val events = f.events + spend("nov", "2026-11-10T06:00:00Z") + spend("oct", "2026-10-10T06:00:00Z")
        fun spent(e: List<Event>) = HomePresenter.spentThisMonth(e, f.TODAY, readingMessages = false)
        assertTrue("last month" in spent(events).caption.replace(nbsp, ' '))
        val with = spent(events + usd)
        assertEquals("₹9,898", with.amount)
        assertEquals("+ USD 25.00 not in rupees yet", with.foreignNote!!.replace(nbsp, ' '))
        assertEquals("1 – 23 Dec", with.caption.replace(nbsp, ' '))
        assertNull(spent(events).foreignNote)
        // Nothing else this month: a zero that never claims a refund or that nothing was spent.
        assertEquals("1 – 23 Dec", spent(listOf(usd)).caption.replace(nbsp, ' '))
    }
}
