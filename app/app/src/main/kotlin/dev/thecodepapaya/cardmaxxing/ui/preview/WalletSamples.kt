package dev.thecodepapaya.cardmaxxing.ui.preview

import dev.thecodepapaya.cardmaxxing.core.domain.DefaultBalanceTracker
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceReading
import dev.thecodepapaya.cardmaxxing.core.model.BalanceUpdate
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.OwnTransfer
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailPresenter
import dev.thecodepapaya.cardmaxxing.ui.carddetail.CardDetailUiState
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsPresenter
import dev.thecodepapaya.cardmaxxing.ui.cards.CardsUiState
import java.time.Instant
import java.time.LocalDate

/** Two wallets of invented providers beside [FakeData]'s cards and account (P95): previews, screenshots and tests. */
object WalletSamples {
    val HARBOUR = InstrumentId("wallet:harbour-pay")
    val BRINDLE = InstrumentId("wallet:brindle")

    private fun wallet(id: InstrumentId, provider: String, name: String) = Instrument(
        id = id, kind = InstrumentKind.WALLET, issuerId = provider, last4 = "", productId = null, nickname = null,
        discoveredAt = Instant.parse("2026-11-02T04:30:00Z"), discoveredFrom = null, cardSince = null, statementDayOverride = null,
        archived = false, providerName = name,
    )

    val instruments: List<Instrument> = FakeData.instruments + wallet(HARBOUR, "harbour-pay", "Harbour Pay") + wallet(BRINDLE, "brindle", "Brindle Money")

    private val source = FakeData.events.first().source
    private fun at(s: String) = Instant.parse(s)
    private fun balance(rupees: Long) = BalanceReading(BalanceKind.AVAILABLE_BALANCE, Paise(rupees * 100))

    /** As they are counted: the ₹500 and the ₹2,000 put in the wallet are marked on the account and on the card. */
    val walletEvents: List<Event> = listOf(
        OwnTransfer(EventId("sms:w1:0"), FakeData.SAVINGS, at("2026-12-10T06:00:00Z"), source, Paise(50_000), Rail.UPI, null, to = HARBOUR),
        PaymentReceived(EventId("sms:w2:0"), HARBOUR, at("2026-12-10T06:01:00Z"), source, Paise(50_000), Rail.UPI, balance(620)),
        Spend(EventId("sms:w3:0"), HARBOUR, at("2026-12-14T08:20:00Z"), source, Paise(18_000), Rail.OTHER, "CORNER MART", "corner mart", "groceries", null, null),
        PaymentReceived(EventId("sms:w4:0"), HARBOUR, at("2026-12-15T05:00:00Z"), source, Paise(7_500), Rail.OTHER, null, expiresOn = LocalDate.of(2027, 1, 3), promotional = true),
        Spend(EventId("sms:w5:0"), FakeData.AURORA, at("2026-12-17T07:00:00Z"), source, Paise(200_000), Rail.CARD, "HARBOUR PAY", "harbour pay", "wallet_load", null, null, loadedTo = HARBOUR),
        PaymentReceived(EventId("sms:w6:0"), HARBOUR, at("2026-12-17T07:01:00Z"), source, Paise(200_000), Rail.OTHER, balance(2_515)),
        Refund(EventId("sms:w7:0"), HARBOUR, at("2026-12-19T09:00:00Z"), source, Paise(6_000), Rail.OTHER, "CORNER MART", "corner mart", "groceries", null, null, false, null),
        PaymentReceived(EventId("sms:w8:0"), HARBOUR, at("2026-12-02T05:00:00Z"), source, Paise(2_000), Rail.OTHER, null, expiresOn = LocalDate.of(2026, 12, 9), promotional = true),
        BalanceUpdate(EventId("sms:w9:0"), BRINDLE, at("2026-11-28T05:00:00Z"), source, balance(140)),
    )

    val events: List<Event> = FakeData.events + walletEvents

    val balances = FakeData.balances + DefaultBalanceTracker().estimateAll(instruments.filter { it.isWallet }, walletEvents, FakeData.TODAY)

    val cards: CardsUiState
        get() = CardsPresenter.build(
            FakeData.catalog, instruments, balances, FakeData.NOW, FakeData.TODAY,
            events = events, cycles = FakeData.cycles, entitlements = FakeData.entitlements, bankSenders = { FakeUiSource.BANK_SENDERS },
        )

    fun detail(id: InstrumentId): CardDetailUiState = CardDetailPresenter.build(
        id, FakeData.catalog, instruments, events, balances, FakeData.cycles, FakeData.entitlements, FakeData.NOW, FakeData.TODAY,
        bankSenders = { FakeUiSource.BANK_SENDERS },
    )
}
