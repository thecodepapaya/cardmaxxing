package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.format.Format
import dev.thecodepapaya.cardmaxxing.ui.home.HomePresenter
import dev.thecodepapaya.cardmaxxing.ui.home.HomeUiState
import dev.thecodepapaya.cardmaxxing.ui.onboarding.Found
import dev.thecodepapaya.cardmaxxing.ui.preview.AbroadSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsPresenter
import dev.thecodepapaya.cardmaxxing.ui.source.RepositoryUiSource
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendFilters
import dev.thecodepapaya.cardmaxxing.ui.spend.SpendPresenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cards and accounts of other countries (P104): apart on Cards, out of every rupee figure, and hideable. */
class AbroadTest {
    private val today = FakeData.TODAY
    private val without = FakeData.instruments

    private fun home(instruments: List<Instrument>, events: List<Event> = AbroadSamples.events): HomeUiState =
        HomePresenter.build(FakeData.catalog, instruments, events, FakeData.cycles, FakeData.entitlements, 0, today)

    private fun spend(instruments: List<Instrument>, events: List<Event> = AbroadSamples.events) =
        SpendPresenter.build(FakeData.catalog, instruments, events, SpendFilters(), today)

    @Test
    fun `no rupee figure changes with them`() {
        assertEquals(home(without, FakeData.events), home(AbroadSamples.instruments))
        // The colour of a card is settled over all the cards there are, so only that may differ.
        fun figures(s: Any) = s.toString().replace(Regex("seriesIndex=\\d+"), "")
        assertEquals(figures(spend(without, FakeData.events)), figures(spend(AbroadSamples.instruments)))
        assertEquals(Found.of(without, FakeData.events, FakeData.catalog, today).spend, Found.of(AbroadSamples.instruments, AbroadSamples.events, FakeData.catalog, today).spend)
    }

    @Test
    fun `no rupee figure comes from them, on their own pages either`() {
        fun net(instruments: List<Instrument>, events: List<Event>) = Ledger.totals(Ledger.counted(events, instruments), null, Ledger.month(today), today).net
        assertEquals(net(without, FakeData.events), net(AbroadSamples.instruments, AbroadSamples.events))
        assertFalse(spend(AbroadSamples.instruments).toString().contains("Coralis AE"))
        val cards = AbroadSamples.cards().abroad
        for (i in AbroadSamples.all) {
            val page = AbroadSamples.detail(i.id)
            val shown = listOfNotNull(page.monthSpend, page.monthForeignNote) + page.balances.map { it.amount } + page.recent.flatMap { listOf(it.amount, it.subtitle) } +
                AbroadSamples.activity(i.id).months.flatMap { m -> m.rows.flatMap { listOf(it.amount, it.subtitle) } } + cards.single { it.id == i.id }.let { listOfNotNull(it.detail, it.headline, it.balance?.amount) }
            assertEquals(emptyList<String>(), shown.filter { "₹" in it || "≈" in it || Format.NOT_IN_RUPEES in it })
        }
    }

    @Test
    fun `money moved from one to another is in its own currency too`() {
        val moved = OwnTransfer(EventId("sms:x9:0"), AbroadSamples.ACCOUNT, FakeData.NOW, AbroadSamples.abroadEvents.first().source, Paise.ZERO, Rail.BANK_TRANSFER, null, to = AbroadSamples.CREDIT, foreign = ForeignAmount(50_000, "AED"))
        val row = CardDetailPresenter.txnRow(moved, Names(FakeData.catalog, AbroadSamples.instruments), today)!!
        assertEquals("AED\u00A0500.00", row.amount)
        assertFalse(row.subtitle, "AED" in row.subtitle || "₹" in row.subtitle)
    }

    @Test
    fun `what is said of a transfer never speaks of the user's spending when its account is in no total`() {
        val moved = OwnTransfer(EventId("sms:x9:0"), AbroadSamples.ACCOUNT, FakeData.NOW, AbroadSamples.abroadEvents.first().source, Paise.ZERO, Rail.BANK_TRANSFER, null, to = AbroadSamples.CREDIT, foreign = ForeignAmount(50_000, "AED"))
        val said = (AbroadSamples.abroadEvents.first() as Spend).copy(saidNotTo = AbroadSamples.CREDIT)
        val abroad = Names(FakeData.catalog, AbroadSamples.instruments)
        assertEquals("Not counted as a spend, because your DUNEBK card received the same\u00A0amount.", OwnMove.of(moved, abroad)!!.why)
        assertEquals("Now counted as a spend", OwnMove.of(moved, abroad)!!.done)
        assertEquals("You said this was a\u00A0spend." to "No longer counted as a spend", OwnMove.of(said, abroad)!!.let { it.why to it.done })
        // Hidden is in no total either; shown, it is as it was.
        val here = moved.copy(instrumentId = FakeData.SAVINGS, to = FakeData.HARBOR)
        fun done(hidden: Boolean) = OwnMove.of(here, Names(FakeData.catalog, without.map { if (it.id == FakeData.SAVINGS) it.copy(archived = hidden) else it }))!!.done
        assertEquals("Now counted as a spend" to "Now counted in your spending", done(true) to done(false))
    }

    @Test
    fun `benefits are the same with them`() {
        fun benefits(instruments: List<Instrument>, events: List<Event>) =
            DefaultBenefitsEngine().evaluate(FakeData.catalog, instruments, emptyMap(), events, today).entitlements
        val expected = benefits(without, FakeData.events)
        assertEquals(expected, benefits(AbroadSamples.instruments, AbroadSamples.events))
    }

    @Test
    fun `of two copies of a payment the one in the totals is kept`() {
        val here = FakeData.events.filterIsInstance<Spend>().first().copy(id = EventId("sms:here:0"), instrumentId = FakeData.SAVINGS, upiRef = "612345678901", foreign = null)
        val there = here.copy(id = EventId("sms:there:0"), instrumentId = AbroadSamples.CREDIT)
        fun kept(instruments: List<Instrument>) = DefaultUpiDeduplicator().dedupe(listOf(there, here), instruments).kept.single().id
        assertEquals(here.id, kept(AbroadSamples.instruments))
        assertEquals("a credit card's copy, as for any card", there.id, kept(AbroadSamples.instruments.map { it.copy(abroad = null) }))
    }

    @Test
    fun `they have a section of their own and no other, and never ask which card they are`() {
        val state = AbroadSamples.cards()
        assertEquals(AbroadSamples.all.map { it.id }.toSet(), state.abroad.map { it.id }.toSet())
        val rest = AbroadSamples.cards(without)
        assertEquals(rest.bankAccounts, state.bankAccounts)
        assertEquals(rest.creditCards, state.creditCards)
        assertEquals(rest.debitCards, state.debitCards)
        assertEquals(rest.newlyDetected, state.newlyDetected)

        val account = state.find(AbroadSamples.ACCOUNT.value)!!
        assertEquals("Coralis AE bank account ending 204", account.name)
        assertEquals("AED\u00A01,240.50", account.balance?.amount)
        assertEquals("No activity since March\u00A02021", account.balance?.provenance)
        assertEquals("DUNEBK credit card", state.find(AbroadSamples.CREDIT.value)!!.title)
        val debit = state.find(AbroadSamples.DEBIT.value)!!
        assertNull(debit.balance)
        assertEquals("AED\u00A045.00 spent this month", debit.detail)
    }

    @Test
    fun `its own page is in its own currency, with no bill and no benefits`() {
        val d = AbroadSamples.detail(AbroadSamples.CREDIT)
        assertEquals("AED\u00A098.50", d.monthSpend)
        assertEquals("+\u00A0USD\u00A010.00", d.monthForeignNote)
        assertEquals(listOf("AED\u00A08,815.00"), d.balances.map { it.amount })
        assertEquals(listOf("AED\u00A020.00", "AED\u00A0118.50", "USD\u00A010.00"), d.recent.map { it.amount })
        assertTrue(d.cycle == null && d.cycleMissingHint == null && d.billDate == null && !d.showsBenefits && !d.needsMapping)
        assertEquals("No activity since March\u00A02021", AbroadSamples.detail(AbroadSamples.ACCOUNT).monthForeignNote)
    }

    @Test
    fun `a hidden one is with the hidden, and its page offers it back`() {
        val hidden = AbroadSamples.instruments.map { if (it.id == AbroadSamples.ACCOUNT) it.copy(archived = true) else it }
        val state = AbroadSamples.cards(hidden)
        assertFalse(state.abroad.any { it.id == AbroadSamples.ACCOUNT })
        assertEquals("AED", state.archived.single { it.id == AbroadSamples.ACCOUNT }.currency)
        val d = AbroadSamples.detail(AbroadSamples.ACCOUNT, hidden)
        assertTrue(d.hidden)
    }

    @Test
    fun `no bill dates are asked for or worked out`() {
        assertFalse(SettingsPresenter.cycleRows(FakeData.catalog, AbroadSamples.instruments, FakeData.cycles, today).any { it.instrumentId == AbroadSamples.CREDIT })
        val estimated = RepositoryUiSource.estimateCycles(dev.thecodepapaya.cardmaxxing.core.domain.DefaultBillingCycleEstimator(), AbroadSamples.instruments, AbroadSamples.events, FakeData.catalog, today)
        assertFalse(estimated.any { e -> AbroadSamples.all.any { it.id == e.instrumentId } })
    }
}
