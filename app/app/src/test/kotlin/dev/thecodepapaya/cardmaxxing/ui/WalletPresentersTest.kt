package dev.thecodepapaya.cardmaxxing.ui

import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.common.Ledger
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.onboarding.Found
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.WalletSamples
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wallets on the screens (ui-design.md "Wallets", P95). Invented providers. */
class WalletPresentersTest {
    private val w = WalletSamples
    private fun String.plain() = replace('\u00A0', ' ')
    private val names = Names(FakeData.catalog, w.instruments) { null }

    @Test fun aWalletHasASectionOfItsOwnAndABalanceWithItsDay() {
        val s = w.cards
        assertEquals(listOf("Brindle Money", "Harbour Pay"), s.wallets.map { it.name })
        val harbour = s.wallets.last()
        assertEquals("Harbour Pay", harbour.title)
        assertEquals("", harbour.last4)
        assertEquals("", harbour.detail)
        assertNull(harbour.glance)
        assertFalse(harbour.needsMapping)
        assertEquals("Balance as of 17 Dec", harbour.balance!!.label.plain())
        assertEquals("₹2,575", harbour.balance.amount)
        assertTrue(harbour.balance.estimated)
        assertNull(harbour.balance.provenance)
        assertEquals("Balance as of 28 Nov", s.wallets.first().balance!!.label.plain())
        assertEquals(harbour, s.find(w.HARBOUR.value))
        assertEquals("accounts keep their own figure", 1, s.bankAccounts.size)
        assertFalse(s.isEmpty)
    }

    @Test fun aWalletIsNeverAskedAbout() {
        val wallet = w.instruments.single { it.id == w.HARBOUR }
        assertNull(CardsPresenter.pickerRow(wallet, FakeData.catalog, w.instruments, FakeData.TODAY, bankSenders = { FakeUiSource.BANK_SENDERS }))
        assertFalse(names.needsAnswer(wallet))
        assertTrue(w.cards.newlyDetected.none { it.id == w.HARBOUR })
    }

    @Test fun aHiddenWalletIsAmongTheHiddenAndItsPaymentsAreInNoTotal() {
        val hidden = w.instruments.map { if (it.id == w.HARBOUR) it.copy(archived = true) else it }
        val s = CardsPresenter.build(FakeData.catalog, hidden, emptyList(), FakeData.NOW, FakeData.TODAY, bankSenders = { FakeUiSource.BANK_SENDERS })
        assertEquals(listOf("Brindle Money"), s.wallets.map { it.name })
        assertTrue(s.archived.any { it.id == w.HARBOUR })
        assertTrue(Ledger.counted(w.events, hidden).none { it.instrumentId == w.HARBOUR })
        // What it pays counts nowhere, so the card's load does not say that it does.
        val load = w.events.first { it is Spend && it.loadedTo == w.HARBOUR }
        fun why(instruments: List<Instrument>) = OwnMove.of(load, Names(FakeData.catalog, instruments))!!.why
        assertTrue(why(w.instruments), why(w.instruments).endsWith("counts\u00A0instead."))
        assertTrue(why(hidden), why(hidden).endsWith("wallet received the same\u00A0amount."))
    }

    @Test fun whatAWalletPaysCountsAndWhatACardPutInItDoesNot() {
        fun net(events: List<Event>) = Ledger.totals(Ledger.counted(events, w.instruments), null, Ledger.month(FakeData.TODAY), FakeData.TODAY).net
        assertEquals(Paise(18_000 - 6_000), net(w.events) - net(FakeData.events))
        // The card's own figure keeps the load, as its bill does.
        fun onCard(events: List<Event>) = Ledger.totals(events, FakeData.AURORA, Ledger.month(FakeData.TODAY), FakeData.TODAY).net
        assertEquals(Paise(200_000), onCard(w.events) - onCard(FakeData.events))
        assertEquals(1, w.events.count { it is Spend && it.loadedTo != null })
    }

    @Test fun walletDetailListsPaymentsCreditsAndRefunds() {
        val s = w.detail(w.HARBOUR)
        assertEquals("Harbour Pay", s.title)
        assertEquals("Wallet", s.kindLabel)
        assertNull(s.issuerLine)
        assertEquals("Harbour Pay", s.name)
        assertEquals(
            listOf("Corner Mart", "Added", "Cashback", "Corner Mart", "Added", "Cashback"), s.recent.map { it.title },
        )
        assertEquals("15 Dec · expires 3 Jan 2027", s.recent[2].subtitle.plain())
        assertEquals("2 Dec · expired 9 Dec", s.recent[5].subtitle.plain())
        assertTrue(s.recent[2].credit)
        val balance = s.balances.single()
        assertEquals("Balance as of 17 Dec", balance.label.plain())
        assertEquals("", balance.provenance)
        assertEquals("₹120", s.monthSpend)
        // Nothing a card has.
        assertFalse(s.showsBenefits)
        assertNull(s.cycle)
        assertNull(s.cycleMissingHint)
        assertNull(s.billDate)
        assertNull(s.picker)
        assertNull(s.details)
        assertNull(s.senders)
        assertFalse(s.needsMapping)
    }

    @Test fun thePayingSideSaysWhichWallet() {
        assertTrue(w.detail(FakeData.SAVINGS).recent.any { it.title == "To your Harbour Pay wallet" && it.payment })
        val onCard = w.detail(FakeData.AURORA).recent.single { it.title.startsWith("To your") }
        assertEquals("To your Harbour Pay wallet", onCard.title)
        assertEquals("₹2,000", onCard.amount)
    }

    @Test fun aNameThatEndsInWalletIsNotSaidTwice() {
        val named = w.instruments.map { if (it.id == w.HARBOUR) it.copy(providerName = "Harbour Wallet") else it }
        val row = dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter.txnRow(w.walletEvents.first(), Names(FakeData.catalog, named) { null }, FakeData.TODAY)
        assertEquals("To your Harbour wallet", row!!.title)
    }

    @Test fun firstLaunchCountsWalletsApart() {
        val found = Found.of(w.instruments, w.events, FakeData.catalog, FakeData.TODAY)
        assertEquals(1, found.accounts)
        assertEquals(2, found.wallets)
        assertTrue(found.cards.none { it.id == w.HARBOUR })
    }
}
