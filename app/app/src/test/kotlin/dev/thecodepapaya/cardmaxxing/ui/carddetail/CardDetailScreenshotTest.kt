package dev.thecodepapaya.cardmaxxing.ui.carddetail

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.MessyCatalogSamples
import dev.thecodepapaya.cardmaxxing.ui.settings.StatementDaySheet
import dev.thecodepapaya.cardmaxxing.ui.preview.PremiumSamples
import dev.thecodepapaya.cardmaxxing.ui.preview.WalletSamples
import org.junit.Assert.assertEquals
import org.junit.Test
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.onNodeWithText
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.ui.common.OwnMove
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Card detail in every state, dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*CardDetailScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/carddetail_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// A tall phone so whole screens fit in one image; width stays 360dp.
@Config(qualifiers = "w360dp-h2000dp-xhdpi", application = Application::class)
class CardDetailScreenshotTest : ScreenshotTest() {

    private fun shot(name: String, height: Int, state: CardDetailUiState) =
        captureVariants("carddetail_$name", heightDp = height) { CardDetailScreen(state, onBack = {}) }

    @Test fun credit() = shot("credit", 2000, CardDetailSamples.credit)
    @Test fun estimated() = shot("estimated", 2000, CardDetailSamples.estimated)
    @Test fun overdue() = shot("overdue", 1000, CardDetailSamples.overdue)
    /** Exclusions, a description and repeats in the list: each benefit once, then the "Doesn't earn on" line. */
    @Test fun messyCatalog() = shot("messy_catalog", 2000, MessyCatalogSamples.cardDetail())

    @Config(qualifiers = "w360dp-h2600dp-xhdpi")
    @Test fun tightMessyCatalog() = captureTight("carddetail_messy_catalog", heightDp = 2600) { CardDetailScreen(MessyCatalogSamples.cardDetail(), onBack = {}) }

    /** "Doesn't earn on" with the codes the bank names, under the benefits and on a card with none. */
    @Test fun notEarned() = shot("not_earned", 2000, CardDetailSamples.notEarned)
    @Test fun notEarnedNoBenefits() = shot("not_earned_no_benefits", 1600, CardDetailSamples.notEarnedNoBenefits)

    @Test fun debit() = shot("debit", 1400, CardDetailSamples.debit)
    @Test fun wallet() = shot("wallet", 1100, WalletSamples.detail(WalletSamples.HARBOUR))
    @Test fun account() = shot("account", 900, CardDetailSamples.account)

    /** Money moved to an own card whose bank has a long name, in the narrow window with large text. */
    @Test fun tightAccount() = captureTight("carddetail_account", heightDp = 1400) {
        val account = CardDetailSamples.account
        val recent = account.recent.map { if (it.payment) it.copy(title = it.title.replace("Northwind", "Northwind Tidewater Small Finance Bank")) else it }
        CardDetailScreen(account.copy(recent = recent), onBack = {})
    }
    @Test fun unmapped() = shot("unmapped", 1000, CardDetailSamples.unmapped)
    @Test fun loading() = shot("loading", 800, CardDetailSamples.loading)
    @Test fun error() = shot("error", 800, CardDetailSamples.error)
    @Test fun notFound() = shot("not_found", 800, CardDetailSamples.notFound)

    // ----- Any bank, any card: a card the list does not have, and cards from banks it does not have. -----

    private val any = CardDetailAnyCardSamples

    /** Not listed: the typed name, an expected bill with the user's pay-by date, the typed limit, one line for benefits. */
    @Test fun unlisted() = shot("unlisted", 1500, any.unlisted)

    /** Nothing spent: no expected bill, no ₹0 and no date for one. */
    @Test fun unlistedNothingSpent() {
        shot("unlisted_nothing_spent", 1200, any.unlistedNothingSpent)
        composeRule.onAllNodesWithText("Expected bill", substring = true).assertCountEquals(0)
    }

    /** Not listed, bank not on the list, no pay-by day: the expected bill has no date. */
    @Test fun unlistedNoPayBy() = shot("unlisted_no_pay_by", 1400, any.unlistedNoPayBy)

    /** Found in messages from a sender with no bank on the list: "Found in your messages" and the prompt. */
    @Test fun unknownBank() = shot("unknown_bank", 1000, any.fromMessages)

    /** A card the user added, of a bank only the app knows. */
    @Test fun otherBank() = shot("other_bank", 1100, any.otherBank)

    /** Two more senders name the card: one row each, and the user can count one. */
    @Test fun otherSenders() {
        shot("other_senders", 1500, any.otherSenders)
        composeRule.onAllNodesWithText("Count").assertCountEquals(2)
    }

    @Test fun otherSenderCounted() = shot("other_sender_counted", 1400, any.otherSenderCounted)

    /** The bank's own sender is on the list: told, with nothing to choose. */
    @Test fun otherSendersListedBank() {
        shot("other_senders_listed_bank", 1400, any.otherSendersListedBank)
        composeRule.onAllNodesWithText("Count").assertCountEquals(0)
    }

    @Test fun tightOtherSenders() = captureTight("carddetail_other_senders", heightDp = 2000) { CardDetailScreen(any.otherSenders, onBack = {}) }

    /** "Card details" for a credit card of such a bank: every field. */
    @Test fun cardDetailsSheet() = captureVariants("carddetail_details_sheet", heightDp = 760) {
        SheetPreview { CardDetailsSheet(any.unlistedNoPayBy.details!!, onSave = {}) }
    }

    /** "Card details" for a debit card of a listed bank: no bank, no limit. */
    @Test fun cardDetailsSheetListedBank() = captureVariants("carddetail_details_sheet_listed_bank", heightDp = 560) {
        SheetPreview { CardDetailsSheet(any.unlisted.details!!.copy(asksLimit = false, creditLimitRupees = ""), onSave = {}) }
    }

    /** The bill date sheet with "Pay by", for a card whose bank is not on the list. */
    @Test fun billDateSheetWithPayBy() = captureVariants("carddetail_bill_date_pay_by", heightDp = 680) {
        SheetPreview { StatementDaySheet(any.unlisted.billDate!!, onSave = {}, onUseEstimate = {}) }
    }

    // The new sheets and the unlisted card at 320dp and font scale 2 (ui-design.md section 9).

    @Test fun tightCardDetailsSheet() = captureTight("carddetail_details_sheet", heightDp = 800) {
        SheetPreview { CardDetailsSheet(any.unlistedNoPayBy.details!!, onSave = {}) }
    }

    @Test fun tightBillDateSheetWithPayBy() = captureTight("carddetail_bill_date_pay_by", heightDp = 800) {
        SheetPreview { StatementDaySheet(any.unlisted.billDate!!, onSave = {}, onUseEstimate = {}) }
    }

    @Config(qualifiers = "w360dp-h2600dp-xhdpi")
    @Test fun tightUnlisted() = captureTight("carddetail_unlisted", heightDp = 2600) { CardDetailScreen(any.unlisted, onBack = {}) }

    @Test fun tightUnknownBank() = captureTight("carddetail_unknown_bank", heightDp = 1600) { CardDetailScreen(any.fromMessages, onBack = {}) }

    /** The payment card with "Bill details" open. */
    @Test fun paymentDetails() =
        captureVariants("carddetail_payment_details", heightDp = 1200) { CardDetailScreen(CardDetailSamples.credit, onBack = {}, paymentDetailsOpen = true) }

    /** The screen opening: title, the plate dealt in from the right, hero count-up, cycle bar fill. */
    @Test fun entranceFilmstrip() = captureFilmstrip(
        "carddetail_entrance",
        frames = listOf(0L, 60L, 120L, 200L, 300L, 450L, 700L, 1000L),
        heightDp = 760,
    ) { CardDetailScreen(CardDetailSamples.credit, onBack = {}) }

    /** "Bill details" springing open inside the payment card, the chevron turning over. */
    @Test fun paymentDetailsFilmstrip() = captureFilmstrip(
        "carddetail_payment_details",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        heightDp = 1150,
        action = { composeRule.onNodeWithTag(PAYMENT_DETAILS_TAG).performClick() },
    ) { CardDetailScreen(CardDetailSamples.credit, onBack = {}) }

    /** Payments in other currencies: beside the figure, and in Recent activity. */
    @Test fun otherCurrencies() = shot("other_currencies", 2000, CardDetailSamples.abroad)

    /** A premium card: lounges first with the way to its lounges, then golf and the rest, then what is only described. */
    @Config(qualifiers = "w360dp-h4400dp-xhdpi")
    @Test fun premium() = shot("premium", 4400, PremiumSamples.detail())

    /** The pack has no lounges, and the international visits only work abroad. */
    @Config(qualifiers = "w360dp-h4400dp-xhdpi")
    @Test fun premiumWithoutLists() = shot("premium_no_lists", 4400, PremiumSamples.detailWithoutLists())

    @Config(qualifiers = "w360dp-h6400dp-xhdpi")
    @Test fun tightPremium() = captureTight("carddetail_premium", heightDp = 6400) { CardDetailScreen(PremiumSamples.detail(), onBack = {}) }

    // "This was a spend" (P98): the account after it, and the sheet with each answer.

    @Test fun accountSaidSpend() = shot("account_said_spend", 900, CardDetailSamples.accountSaidSpend)

    private fun moveSheet(name: String, state: CardDetailUiState) = captureVariants("carddetail_$name", heightDp = 420) { MoveSheet(state) }

    @Composable
    private fun MoveSheet(state: CardDetailUiState) {
        val row = state.recent.first { it.move != null }
        SheetPreview { OwnMoveSheet(row, row.move!!, onSay = {}) }
    }

    @Test fun ownMoveSheet() = moveSheet("own_move_sheet", CardDetailSamples.account)
    @Test fun ownMoveSheetSaidSpend() = moveSheet("own_move_sheet_said_spend", CardDetailSamples.accountSaidSpend)
    @Test fun ownMoveSheetWallet() = moveSheet("own_move_sheet_wallet", WalletSamples.detail(FakeData.AURORA))
    @Test fun tightOwnMoveSheetPayee() = captureTight("carddetail_own_move_sheet", heightDp = 640) { MoveSheet(CardDetailSamples.account) }
    @Test fun tightOwnMoveSheet() = captureTight("carddetail_own_move_sheet_wallet", heightDp = 640) { MoveSheet(WalletSamples.detail(FakeData.AURORA)) }

    /** From the row to the answer: a tap opens the sheet, its button hands on the payment. */
    @Test fun aTapOnTheRowOffersTheAnswer() {
        var said: OwnMove? = null
        composeRule.setContent { CardMaxxingTheme(reduceMotion = true) { CardDetailScreen(CardDetailSamples.account, onSayMove = { said = it }) } }
        composeRule.onNodeWithText("To your Northwind card").performClick()
        composeRule.onNodeWithText("Paid to Sample Painters").assertExists()
        composeRule.onNodeWithText("This was a spend").performClick()
        composeRule.waitForIdle()
        assertEquals(CardDetailSamples.billPaid.id, said?.id)
        composeRule.onAllNodesWithText("This was a spend").assertCountEquals(0)
    }
}
