package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource

/**
 * Card detail for cards the list of cards does not have, built by the real presenter from [FakeUiSource]'s samples
 * (invented banks, senders and cards; no personal data). For previews, screenshots and presenter tests.
 */
object CardDetailAnyCardSamples {
    fun build(id: InstrumentId, source: FakeUiSource): CardDetailUiState = CardDetailPresenter.build(
        id,
        source.catalog.value,
        source.instruments.value,
        source.events.value,
        source.balances.value,
        source.billingCycles.value,
        source.entitlements.value,
        FakeData.NOW,
        FakeData.TODAY,
    )

    /** "Northwind Summit": a listed bank, a card that is not; bill and pay-by days and a credit limit typed. */
    val unlisted: CardDetailUiState get() = build(FakeUiSource.UNLISTED, FakeUiSource.withUnlistedCard())

    /** The same card with no pay-by day and a bank the list does not have: the expected bill has no pay-by date. */
    val unlistedNoPayBy: CardDetailUiState
        get() = build(
            FakeUiSource.UNLISTED,
            FakeUiSource(
                instruments = FakeData.instruments + FakeUiSource.unlistedCard.copy(
                    issuerId = FakeUiSource.typedBankCard.issuerId, bankName = "Tidewater", dueDayOverride = null,
                ),
            ),
        )

    /** Found in messages from a sender the list has no bank for: it still needs an answer. */
    val fromMessages: CardDetailUiState get() = build(FakeUiSource.FROM_MESSAGES, FakeUiSource.withUnknownBanks())

    /** "Tidewater Harbour Debit": the user typed the bank and the card. */
    val typedBank: CardDetailUiState get() = build(FakeUiSource.TYPED_BANK, FakeUiSource.withUnknownBanks())

    /** No list of cards on the phone yet: the card found in messages can still be answered. */
    val fromMessagesNoList: CardDetailUiState get() = build(FakeUiSource.FROM_MESSAGES, FakeUiSource.withoutCatalog())

    /** No list of cards on the phone yet, and a card the user described by hand. */
    val typedBankNoList: CardDetailUiState get() = build(FakeUiSource.TYPED_BANK, FakeUiSource.withoutCatalog())
}
