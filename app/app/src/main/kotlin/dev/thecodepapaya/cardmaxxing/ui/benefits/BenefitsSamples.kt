package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource

/**
 * Benefits for cards the list of cards does not have (P36), for previews and screenshots. Synthetic: invented banks
 * and cards. A card the user said is not listed adds nothing and is never asked about again.
 */
object BenefitsSamples {
    private val f = FakeData
    private val settled = f.instruments.filterNot { it.id == f.NEW_CARD }

    /** Every card answered and none on the list: "No benefits to show yet", with nothing to do. */
    val allUnlisted: BenefitsUiState =
        BenefitsPresenter.build(BenefitsPreviewData.catalog, BenefitsPreviewData.lounges, listOf(FakeUiSource.unlistedCard, FakeUiSource.otherBankCard), null, "", f.TODAY)

    /** Listed cards beside two that are not: the same screen as without them, and no "new card" notice. */
    val someUnlisted: BenefitsUiState = BenefitsPresenter.build(
        BenefitsPreviewData.catalog, BenefitsPreviewData.lounges, settled + FakeUiSource.unlistedCard + FakeUiSource.otherBankCard, BenefitsPreviewData.entitlements, "", f.TODAY,
    )

    /** A card that is not listed and one found in messages that still needs an answer: only the second is asked about. */
    val oneToAnswer: BenefitsUiState =
        BenefitsPresenter.build(BenefitsPreviewData.catalog, BenefitsPreviewData.lounges, listOf(FakeUiSource.otherBankCard, FakeUiSource.cardFromMessages), null, "", f.TODAY)
}
