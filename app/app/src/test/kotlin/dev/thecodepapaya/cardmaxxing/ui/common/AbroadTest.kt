package dev.thecodepapaya.cardmaxxing.ui.common

import dev.thecodepapaya.cardmaxxing.core.benefits.DefaultBenefitsEngine
import dev.thecodepapaya.cardmaxxing.core.domain.DefaultUpiDeduplicator
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.Spend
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cards and accounts of other countries (P104): apart on Cards, out of every rupee figure until they are counted in, and hideable. */
class AbroadTest {
    private val today = FakeData.TODAY
    private val without = FakeData.instruments
    private val countedIn = without + AbroadSamples.all.map { it.copy(countsInSpend = true) }

    private fun home(instruments: List<Instrument>, events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = AbroadSamples.events): HomeUiState =
        HomePresenter.build(FakeData.catalog, instruments, events, FakeData.cycles, FakeData.entitlements, 0, today)

    private fun spend(instruments: List<Instrument>, events: List<dev.thecodepapaya.cardmaxxing.core.model.Event> = AbroadSamples.events) =
        SpendPresenter.build(FakeData.catalog, instruments, events, SpendFilters(), today)

    @Test
    fun `no rupee figure changes until the user counts them in`() {
        assertEquals(home(without, FakeData.events), home(AbroadSamples.instruments))
        // The colour of a card is settled over all the cards there are, so only that may differ.
        fun figures(s: Any) = s.toString().replace(Regex("seriesIndex=\\d+"), "")
        assertEquals(figures(spend(without, FakeData.events)), figures(spend(AbroadSamples.instruments)))
        assertEquals(Found.of(without, FakeData.events, FakeData.catalog, today).spend, Found.of(AbroadSamples.instruments, AbroadSamples.events, FakeData.catalog, today).spend)
    }

    @Test
    fun `counting one in adds its rupees, and hiding it takes them out again`() {
        fun net(instruments: List<Instrument>) = Ledger.totals(Ledger.counted(AbroadSamples.events, instruments), null, Ledger.month(today), today).net.value
        val base = net(AbroadSamples.instruments)
        assertEquals(base + 280_000 + 90_000 - 47_000 + 105_000, net(countedIn))
        assertEquals(base, net(countedIn.map { if (it.isAbroad) it.copy(archived = true) else it }))
        assertNotEquals(home(AbroadSamples.instruments).spent, home(countedIn).spent)
        assertTrue(spend(countedIn).toString().contains("Coralis AE"))
        assertFalse(spend(AbroadSamples.instruments).toString().contains("Coralis AE"))
    }

    @Test
    fun `benefits are the same with them, counted in or not`() {
        fun benefits(instruments: List<Instrument>, events: List<dev.thecodepapaya.cardmaxxing.core.model.Event>) =
            DefaultBenefitsEngine().evaluate(FakeData.catalog, instruments, emptyMap(), events, today).entitlements
        val expected = benefits(without, FakeData.events)
        assertEquals(expected, benefits(AbroadSamples.instruments, AbroadSamples.events))
        assertEquals(expected, benefits(countedIn, AbroadSamples.events))
    }

    @Test
    fun `of two copies of a payment the one in the totals is kept`() {
        val here = FakeData.events.filterIsInstance<Spend>().first().copy(id = EventId("sms:here:0"), instrumentId = FakeData.SAVINGS, upiRef = "612345678901", foreign = null)
        val there = here.copy(id = EventId("sms:there:0"), instrumentId = AbroadSamples.CREDIT)
        fun kept(instruments: List<Instrument>) = DefaultUpiDeduplicator().dedupe(listOf(there, here), instruments).kept.single().id
        assertEquals(here.id, kept(AbroadSamples.instruments))
        assertEquals("a credit card's copy, as for any card", there.id, kept(countedIn))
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
        for (instruments in listOf(AbroadSamples.instruments, countedIn)) {
            val d = AbroadSamples.detail(AbroadSamples.CREDIT, instruments)
            assertEquals("AED\u00A098.50", d.monthSpend)
            assertEquals("+\u00A0USD\u00A010.00", d.monthForeignNote)
            assertEquals(listOf("AED\u00A08,815.00"), d.balances.map { it.amount })
            assertEquals(listOf("AED\u00A020.00", "AED\u00A0118.50", "USD\u00A010.00"), d.recent.map { it.amount })
            assertTrue(d.cycle == null && d.cycleMissingHint == null && d.billDate == null && !d.showsBenefits && !d.needsMapping)
            assertEquals(instruments === countedIn, d.countsInSpend)
        }
        assertNull("nothing to choose on a card of this country", AbroadSamples.detail(FakeData.AURORA).countsInSpend)
        assertEquals("No activity since March\u00A02021", AbroadSamples.detail(AbroadSamples.ACCOUNT).monthForeignNote)
    }

    @Test
    fun `a hidden one is with the hidden, and its page offers it back`() {
        val hidden = AbroadSamples.instruments.map { if (it.id == AbroadSamples.ACCOUNT) it.copy(archived = true) else it }
        val state = AbroadSamples.cards(hidden)
        assertFalse(state.abroad.any { it.id == AbroadSamples.ACCOUNT })
        assertEquals("AED", state.archived.single { it.id == AbroadSamples.ACCOUNT }.currency)
        val d = AbroadSamples.detail(AbroadSamples.ACCOUNT, hidden)
        assertTrue(d.hidden && d.countsInSpend == null)
    }

    @Test
    fun `no bill dates are asked for or worked out`() {
        assertFalse(SettingsPresenter.cycleRows(FakeData.catalog, AbroadSamples.instruments, FakeData.cycles, today).any { it.instrumentId == AbroadSamples.CREDIT })
        val estimated = RepositoryUiSource.estimateCycles(dev.thecodepapaya.cardmaxxing.core.domain.DefaultBillingCycleEstimator(), AbroadSamples.instruments, AbroadSamples.events, FakeData.catalog, today)
        assertFalse(estimated.any { e -> AbroadSamples.all.any { it.id == e.instrumentId } })
    }
}
