package dev.thecodepapaya.cardmaxxing.ui.cards

import androidx.compose.runtime.Composable
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeUiSource
import dev.thecodepapaya.cardmaxxing.ui.preview.WalletSamples
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Cards screen in each state, in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*CardsScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/cards_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class CardsScreenshotTest : ScreenshotTest() {

    @Test fun populated() = captureVariants("cards_populated") { CardsScreen(CardsPreviewStates.populated) }

    @Test fun busy() = captureVariants("cards_busy") { CardsScreen(CardsPreviewStates.busy) }

    /** The bottom of [CardsPreviewStates.busy]: accounts and the hidden list, opened. */
    @Test fun hiddenOpen() = captureVariants("cards_hidden_open") {
        CardsScreen(CardsPreviewStates.busyBottom, initialHiddenExpanded = true)
    }

    @Test fun hiddenClosed() = captureVariants("cards_hidden_closed") { CardsScreen(CardsPreviewStates.busyBottom) }

    /** Two wallets under the bank account (P95); tall enough to show the whole list. */
    @Config(qualifiers = "w360dp-h1700dp-xhdpi")
    @Test fun wallets() = captureVariants("cards_wallets", heightDp = 1700) { CardsScreen(WalletSamples.cards) }

    @Test fun loading() = captureVariants("cards_loading") { CardsScreen(CardsPreviewStates.loading) }

    @Test fun empty() = captureVariants("cards_empty") { CardsScreen(CardsPreviewStates.empty) }

    @Test fun error() = captureVariants("cards_error") { CardsScreen(CardsPreviewStates.error) }

    @Test fun onlyNewCard() = captureVariants("cards_only_new") { CardsScreen(CardsPreviewStates.onlyNew) }

    @Test fun mappingSheet() = captureVariants("cards_sheet") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialAnswer = PULSE) }
    }

    @Test fun mappingSheetSearch() = captureVariants("cards_sheet_search") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialStage = MappingStage.Banks, initialQuery = "meridian") }
    }

    @Test fun mappingSheetDone() = captureVariants("cards_sheet_done") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialStage = MappingStage.Reveal, initialAnswer = PULSE) }
    }

    /** The end of both flows for a card with known benefits: the card, then what it gives. */
    @Test fun cardReveal() = captureVariants("cards_reveal") {
        SheetPreview {
            AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, initialBank = "nwb", initialProduct = "nwb-aurora-credit", initialDigits = "4401",
                outcome = AddOutcome.Added(FakeData.AURORA), perks = CardPerks(BenefitsPreviewData.catalog, FakeData.TODAY))
        }
    }

    @Test fun addCardCard() = captureVariants("cards_add_card") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, initialBank = "nwb") }
    }

    @Test fun addCardDigitsTyped() = captureVariants("cards_add_digits_typed") {
        SheetPreview {
            AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, initialBank = "nwb", initialProduct = "nwb-aurora-credit", initialDigits = "4401")
        }
    }

    /** Typed, saved, added: the digits step gives way to the card and its benefits, one after another. */
    @Test fun addedFilmstrip() {
        var outcome by mutableStateOf<AddOutcome?>(null)
        captureFilmstrip(
            "cards_added",
            frames = listOf(0L, 60L, 120L, 200L, 320L, 480L, 800L, 1300L),
            action = { composeRule.onNodeWithText("Add card").performClick() },
        ) {
            SheetPreview {
                AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = { outcome = AddOutcome.Added(FakeData.AURORA) }, initialBank = "nwb",
                    initialProduct = "nwb-aurora-credit", initialDigits = "4401", outcome = outcome, perks = CardPerks(BenefitsPreviewData.catalog, FakeData.TODAY))
            }
        }
    }

    @Test fun addCardBank() = captureVariants("cards_add_bank") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}) }
    }

    @Test fun addCardDigits() = captureVariants("cards_add_digits") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, initialBank = "nwb", initialProduct = "nwb-pulse-upi-credit") }
    }

    /** The screen's first frame: title, then the new-card hero (its face shines once), then each row, staggered. */
    @Test fun entranceFilmstrip() = captureFilmstrip("cards_entrance", frames = listOf(0L, 60L, 120L, 200L, 320L, 480L, 800L, 1300L)) {
        CardsScreen(CardsPreviewStates.populated)
    }

    /** A new card set up: the hero cross-fades into a row and travels down into Credit cards; the rest make room. */
    @Test fun setUpFilmstrip() {
        var state by mutableStateOf(CardsPreviewStates.populated)
        captureFilmstrip("cards_set_up", frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L), action = { state = CardsPreviewStates.populatedMapped }) {
            CardsScreen(state)
        }
    }

    /** "This is my card": the picker gives way to the confirmation, the card face pops in with its check. */
    @Test fun sheetDoneFilmstrip() = captureFilmstrip(
        "cards_sheet_done",
        frames = listOf(0L, 60L, 120L, 200L, 320L, 480L, 800L, 1300L),
        action = { composeRule.onNodeWithText("This is my card").performClick() },
    ) {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialAnswer = PULSE) }
    }

    /** Opening the hidden list: the chevron turns, the note fades, the hidden rows fade in under it. */
    @Test fun hiddenToggleFilmstrip() = captureFilmstrip(
        "cards_hidden_toggle",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNodeWithText("Hidden · ", substring = true).performClick() },
    ) {
        CardsScreen(CardsPreviewStates.busyBottom)
    }

    /** Typing in the picker: rows that stop matching fade out and the rest slide up. */
    @Test fun searchFilmstrip() = captureFilmstrip(
        "cards_sheet_search",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNode(hasSetTextAction()).performTextInput("meridian") },
    ) {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialStage = MappingStage.Banks) }
    }

    // ----- Any bank, any card (P36) ---------------------------------------------------------------------------------

    /** A card the list does not have sits under Credit cards with its bill and spending, like any other. */
    @Test fun unlistedCard() = captureVariants("cards_unlisted") { CardsScreen(CardsPreviewStates.unlisted) }

    /** The list has gained cards of that card's bank: one quiet row at the top. */
    @Test fun nowListed() = captureVariants("cards_now_listed") { CardsScreen(CardsPreviewStates.nowListed) }

    /** A card found in messages from a bank nobody listed, and one of a bank the list of cards lacks. */
    @Test fun unknownBank() = captureVariants("cards_unknown_bank") { CardsScreen(CardsPreviewStates.unknownBanks) }

    @Test fun addCardManyBanks() = captureVariants("cards_add_bank_many") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.generatedBanks(60), onAdd = {}) }
    }

    @Test fun addCardBankSearchEmpty() = captureVariants("cards_add_bank_search_empty") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.generatedBanks(60), onAdd = {}, initialQuery = "Tidewater") }
    }

    /** One search over the banks and their cards. */
    @Test fun addCardBankSearch() = captureVariants("cards_add_bank_search") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.busy.banks, onAdd = {}, initialQuery = "north") }
    }

    @Test fun addCardSearchEmpty() = captureVariants("cards_add_card_search_empty") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.generatedBanks(2, cardsEach = 12), onAdd = {}, initialBank = "gen001", initialQuery = "Summit Gold") }
    }

    @Test fun addCardDescribeEmpty() = captureVariants("cards_add_describe") {
        SheetPreview { AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Describe) }
    }

    @Test fun addCardDescribeFilled() = captureVariants("cards_add_describe_filled") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Describe, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialNetwork = Network.MASTERCARD)
        }
    }

    @Test fun addCardDigitsUnlisted() = captureVariants("cards_add_digits_unlisted") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Digits, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001")
        }
    }

    @Test fun addCardDetails() = captureVariants("cards_add_details") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Details, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001")
        }
    }

    @Test fun addCardBillDay() = captureVariants("cards_add_bill_day") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.BillDay, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001")
        }
    }

    /** A card the list does not have ends the same way: the card, and what still works. */
    @Test fun cardRevealUnlisted() = captureVariants("cards_reveal_unlisted") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Digits, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001", outcome = AddOutcome.Added(FakeUiSource.UNLISTED))
        }
    }

    @Test fun addCardAlreadyThere() = captureVariants("cards_add_already") {
        SheetPreview {
            AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, outcome = AddOutcome.Already(FakeData.AURORA, "Northwind Aurora Credit ending 4401", "4401"))
        }
    }

    /** "Which card is this?" for a card whose bank nobody has named. */
    @Test fun mappingSheetUnknownBank() = captureVariants("cards_sheet_unknown_bank") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.cardFromMessages, onAnswer = {}, onHide = {}) }
    }

    @Test fun mappingSheetSearchEmpty() = captureVariants("cards_sheet_search_empty") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialStage = MappingStage.Banks, initialQuery = "Summit Gold") }
    }

    /** "Show all banks": every bank, the suggested one first. */
    @Test fun mappingSheetAllBanks() = captureVariants("cards_sheet_all_banks") { AllBanks() }

    @Composable private fun AllBanks() = SheetPreview {
        val banks = CardsPreviewStates.newCard.banks + CardsPreviewStates.generatedBanks(30)
        MappingSheetContent(CardsPreviewStates.newCard.copy(banks = banks.sortedBy { it.name }), onAnswer = {}, onHide = {}, initialStage = MappingStage.Banks)
    }

    /** The bank is said: only its cards, and "It's a different Northwind credit card" last. */
    @Test fun mappingSheetThatBanksCards() = captureVariants("cards_sheet_that_banks_cards") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.cardFromMessages, onAnswer = {}, onHide = {}, initialStage = MappingStage.Cards, initialBank = "nwb") }
    }

    /** That last choice, picked. */
    @Test fun mappingSheetAnotherCard() = captureVariants("cards_sheet_another_card") { AnotherCard() }

    @Composable private fun AnotherCard() = SheetPreview {
        MappingSheetContent(CardsPreviewStates.suggestedSeveral, onAnswer = {}, onHide = {}, initialAnswer = CardAnswer("nwb", InstrumentKind.CREDIT_CARD, null))
    }

    /** Credit or debit was the phone's guess: the other kind, opened. */
    @Test fun mappingSheetBothKinds() = captureVariants("cards_sheet_both_kinds") {
        SheetPreview {
            MappingSheetContent(CardsPreviewStates.busy.newlyDetected.first { it.bankId == "lsb" }.copy(kindGuessed = true), onAnswer = {}, onHide = {}, initialBothKinds = true)
        }
    }

    /** "Make these one card?" */
    @Test fun mappingSheetMerge() = captureVariants("cards_sheet_merge") { Merge() }

    @Composable private fun Merge() = SheetPreview {
        MappingSheetContent(
            CardsPreviewStates.sameDigits, onAnswer = {}, onHide = {}, initialStage = MappingStage.Merge, initialBank = "lsb",
            initialAnswer = CardAnswer("lsb", InstrumentKind.CREDIT_CARD, "lsb-harbor-credit"),
        )
    }

    @Test fun mappingSheetNotListedDone() = captureVariants("cards_sheet_not_listed_done") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialStage = MappingStage.Reveal, initialAnswer = CardAnswer("nwb", InstrumentKind.CREDIT_CARD, null)) }
    }

    @Test fun mappingSheetNowListed() = captureVariants("cards_sheet_now_listed") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.nowListed.nowListed!!.picker, onAnswer = {}, onHide = {}) }
    }

    // ----- The new sheets at 320dp and font scale 2: nothing clips, the sheet scrolls (ui-design.md section 9) --------

    @Test fun tightAddCardBank() = captureTight("cards_add_bank") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}) }
    }

    @Test fun tightAddCardBankSearch() = captureTight("cards_add_bank_search") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.busy.banks, onAdd = {}, initialQuery = "north") }
    }

    @Test fun tightAddCardCard() = captureTight("cards_add_card") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, initialBank = "nwb") }
    }

    @Test fun tightAddCardDescribe() = captureTight("cards_add_describe_filled") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Describe, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialNetwork = Network.MASTERCARD)
        }
    }

    @Test fun tightAddCardDigits() = captureTight("cards_add_digits_unlisted") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Digits, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001")
        }
    }

    @Test fun tightAddCardDetails() = captureTight("cards_add_details") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Details, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001")
        }
    }

    @Test fun tightAddCardBillDay() = captureTight("cards_add_bill_day") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.BillDay, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001")
        }
    }

    @Test fun tightCardRevealUnlisted() = captureTight("cards_reveal_unlisted") {
        SheetPreview {
            AddCardSheetContent(TIDEWATER, onAdd = {}, initialBank = "tidewater-bank", initialStep = AddStep.Digits, initialCardName = "Summit",
                initialKind = InstrumentKind.CREDIT_CARD, initialDigits = "7001", outcome = AddOutcome.Added(FakeUiSource.UNLISTED))
        }
    }

    @Test fun tightAddCardAlreadyThere() = captureTight("cards_add_already") {
        SheetPreview {
            AddCardSheetContent(CardsPreviewStates.populated.banks, onAdd = {}, outcome = AddOutcome.Already(FakeData.AURORA, "Northwind Aurora Credit ending 4401", "4401"))
        }
    }

    @Test fun tightMappingSheetUnknownBank() = captureTight("cards_sheet_unknown_bank") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.cardFromMessages, onAnswer = {}, onHide = {}) }
    }

    @Test fun tightMappingSheetThatBanksCards() = captureTight("cards_sheet_that_banks_cards") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.cardFromMessages, onAnswer = {}, onHide = {}, initialStage = MappingStage.Cards, initialBank = "nwb") }
    }

    @Test fun tightMappingSheet() = captureTight("cards_sheet") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialAnswer = PULSE) }
    }

    @Test fun tightAddCardManyBanks() = captureTight("cards_add_bank_many") {
        SheetPreview { AddCardSheetContent(CardsPreviewStates.generatedBanks(60), onAdd = {}) }
    }

    @Test fun tightMappingSheetAllBanks() = captureTight("cards_sheet_all_banks") { AllBanks() }

    @Test fun tightMappingSheetAnotherCard() = captureTight("cards_sheet_another_card") { AnotherCard() }

    @Test fun tightMappingSheetSearch() = captureTight("cards_sheet_search") {
        SheetPreview { MappingSheetContent(CardsPreviewStates.newCard, onAnswer = {}, onHide = {}, initialStage = MappingStage.Banks, initialQuery = "meridian") }
    }

    @Test fun tightMappingSheetMerge() = captureTight("cards_sheet_merge") { Merge() }

    @Test fun tightNowListed() = captureTight("cards_now_listed") { CardsScreen(CardsPreviewStates.nowListed) }

    @Test fun tightUnknownBank() = captureTight("cards_unknown_bank") { CardsScreen(CardsPreviewStates.unknownBanks) }

    // ----- The suggested bank (P76); the unknown sender's sheet is mappingSheetUnknownBank ---------------------------

    @Test fun suggestedBankWithSeveralCards() = captureVariants("cards_sheet_suggested_several") { SuggestedSheet(CardsPreviewStates.suggestedSeveral) }

    @Test fun suggestedBankWithOneCard() = captureVariants("cards_sheet_suggested_one") { SuggestedSheet(CardsPreviewStates.suggestedOne) }

    @Test fun suggestedBankWithNoCards() = captureVariants("cards_sheet_suggested_no_cards") { SuggestedSheet(CardsPreviewStates.suggestedNoCards) }

    @Test fun tightSuggestedBankWithSeveralCards() = captureTight("cards_sheet_suggested_several") { SuggestedSheet(CardsPreviewStates.suggestedSeveral) }

    @Test fun tightSuggestedBankWithOneCard() = captureTight("cards_sheet_suggested_one") { SuggestedSheet(CardsPreviewStates.suggestedOne) }

    @Test fun tightSuggestedBankWithNoCards() = captureTight("cards_sheet_suggested_no_cards") { SuggestedSheet(CardsPreviewStates.suggestedNoCards) }

    @Composable private fun SuggestedSheet(row: InstrumentRow) =
        SheetPreview { MappingSheetContent(row, onAnswer = {}, onHide = {}) }

    private companion object {
        val PULSE = CardAnswer("nwb", InstrumentKind.CREDIT_CARD, "nwb-pulse-upi-credit")

        /** A bank the list of cards does not have. */
        val TIDEWATER = CardsPreviewStates.populated.banks.filter { it.issuerId == "tidewater-bank" }
    }
}
