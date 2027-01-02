package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.AbroadBalance
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.ForeignAmount
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardActivityUiState
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsUiState
import java.time.Instant

/** Cards and accounts of invented banks abroad beside [FakeData]'s (P104): previews, screenshots and tests. */
object AbroadSamples {
    /** An old account, silent for years. */
    val ACCOUNT = InstrumentId("abroad-account")

    /** A credit card in use. */
    val CREDIT = InstrumentId("abroad-credit")

    /** A debit card whose bank never stated a balance on it. */
    val DEBIT = InstrumentId("abroad-debit")

    private fun at(s: String) = Instant.parse(s)

    private fun of(id: InstrumentId, kind: InstrumentKind, sender: String, last4: String, abroad: Abroad) = Instrument(
        id = id, kind = kind, issuerId = "sender:$sender", last4 = last4, productId = null, nickname = null, discoveredAt = at("2026-10-02T04:30:00Z"),
        discoveredFrom = null, cardSince = null, statementDayOverride = null, archived = false, abroad = abroad,
    )

    val account = of(ACCOUNT, InstrumentKind.BANK_ACCOUNT, "CORALISAE", "204", Abroad("AED", "Coralis AE", AbroadBalance(BalanceKind.AVAILABLE_BALANCE, 124_050, at("2021-03-09T08:00:00Z"))))
    val credit = of(CREDIT, InstrumentKind.CREDIT_CARD, "DUNEBK", "7712", Abroad("AED", "DUNEBK", AbroadBalance(BalanceKind.AVAILABLE_CREDIT_LIMIT, 881_500, at("2026-12-22T08:00:00Z"))))
    val debit = of(DEBIT, InstrumentKind.DEBIT_CARD, "CORALISAE", "4410", Abroad("AED", "Coralis AE"))
    val all: List<Instrument> = listOf(account, credit, debit)
    val instruments: List<Instrument> = FakeData.instruments + all

    private val source = FakeData.events.first().source
    private fun spend(n: Int, on: InstrumentId, day: String, currency: String, hundredths: Long, rupees: Long, shop: String) = Spend(
        EventId("sms:x$n:0"), on, at(day), source, Paise(rupees), Rail.CARD, shop, shop.lowercase(), "groceries", null, null,
        foreign = ForeignAmount(hundredths, currency, RupeeSource.USER),
    )

    /** Rupees as the user typed them, so that what counting one in adds is exact. */
    val abroadEvents: List<Event> = listOf(
        spend(1, ACCOUNT, "2021-03-09T08:00:00Z", "AED", 20_000, 460_000, "CORNICHE GROCER"),
        spend(2, CREDIT, "2026-12-20T08:00:00Z", "AED", 11_850, 280_000, "DUNE MART"),
        spend(3, CREDIT, "2026-12-18T08:00:00Z", "USD", 1_000, 90_000, "PIXEL STREAM"),
        Refund(EventId("sms:x4:0"), CREDIT, at("2026-12-22T08:00:00Z"), source, Paise(47_000), Rail.CARD, "DUNE MART", "dune mart", "groceries", null, null, false, null, foreign = ForeignAmount(2_000, "AED", RupeeSource.USER)),
        spend(5, DEBIT, "2026-12-11T08:00:00Z", "AED", 4_500, 105_000, "PALM CAFE"),
    )
    val events: List<Event> = FakeData.events + abroadEvents

    fun cards(instruments: List<Instrument> = this.instruments): CardsUiState = CardsPresenter.build(
        FakeData.catalog, instruments, FakeData.balances, FakeData.NOW, FakeData.TODAY,
        events = events, cycles = FakeData.cycles, entitlements = FakeData.entitlements, bankSenders = { FakeUiSource.BANK_SENDERS },
    )

    fun detail(id: InstrumentId, instruments: List<Instrument> = this.instruments): CardDetailUiState = CardDetailPresenter.build(
        id, FakeData.catalog, instruments, events, FakeData.balances, FakeData.cycles, FakeData.entitlements, FakeData.NOW, FakeData.TODAY,
        bankSenders = { FakeUiSource.BANK_SENDERS },
    )

    fun activity(id: InstrumentId): CardActivityUiState = CardActivityPresenter.build(id, FakeData.catalog, instruments, events, FakeData.TODAY) { FakeUiSource.BANK_SENDERS }
}
