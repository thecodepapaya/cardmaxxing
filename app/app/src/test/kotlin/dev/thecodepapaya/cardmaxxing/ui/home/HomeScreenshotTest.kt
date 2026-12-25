package dev.thecodepapaya.cardmaxxing.ui.home

import org.junit.Assert.assertEquals
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.ui.design.ReadingUi
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.preview.MessyCatalogSamples
import android.app.Application
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import dev.thecodepapaya.cardmaxxing.ui.common.LocalOnline
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders Home in each state, in dark, light and at font scale 1.3 (both themes), from synthetic preview data.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*HomeScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/home_<state>_<variant>.png. A plain `testDebugUnitTest` runs the same
 * compositions without writing files, so this also guards every state against crashes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class HomeScreenshotTest : ScreenshotTest() {

    @Test fun populatedFirstScreen() = captureVariants("home_populated") { HomeScreen(HomePreviewStates.populated()) }

    /** The middle of the populated screen: short, so the list can scroll until the benefits section is at the top. */
    @Test fun populatedScrolled() = captureVariants("home_populated_scrolled", heightDp = 520) {
        HomeScreen(HomePreviewStates.populated(), listState = rememberLazyListState(initialFirstVisibleItemIndex = BENEFITS_HEADER))
    }

    /** The benefit headline with its "Which cards" breakdown open. */
    @Test fun benefitsExpanded() = captureVariants("home_benefits_expanded") {
        HomeScreen(HomePreviewStates.populated(), listState = rememberLazyListState(initialFirstVisibleItemIndex = BENEFITS_HEADER), benefitsExpanded = true)
    }

    @Test fun populatedBottom() = captureVariants("home_populated_bottom") {
        HomeScreen(HomePreviewStates.populated(), listState = rememberLazyListState(initialFirstVisibleItemIndex = GATES_HEADER))
    }

    /** Repeated benefits in the list of cards: counts and "Spend to unlock" are not doubled. */
    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun messyCatalog() = captureVariants("home_messy_catalog", heightDp = 1600) { HomeScreen(MessyCatalogSamples.home()) }

    @Test fun settled() = captureVariants("home_settled") { HomeScreen(HomePreviewStates.settled()) }

    /** Bills sit right under the hero, so the overdue (red) and near (amber) bills show on the first screen. */
    @Test fun overdue() = captureVariants("home_overdue") { HomeScreen(HomePreviewStates.overdue()) }

    @Test fun loading() = captureVariants("home_loading") { HomeScreen(HomePreviewStates.loading()) }

    @Test fun empty() = captureVariants("home_empty") { HomeScreen(HomePreviewStates.empty()) }

    @Test fun reading() = captureVariants("home_reading") { HomeScreen(HomePreviewStates.reading()) }

    @Test fun readingCounted() = captureVariants("home_reading_counted") { HomeScreen(HomePreviewStates.readingCounted()) }

    /** Almost done, over a real total. */
    @Test fun readingLateWithSpends() = captureVariants("home_reading_late") {
        HomeScreen(
            HomePreviewStates.settled().let { s ->
                s.copy(
                    readingMessages = true,
                    reading = ReadingUi.of(3_720, 3_800),
                    spent = s.spent!!.copy(caption = "So far. We're still reading your bank\u00A0messages"),
                )
            },
        )
    }

    /** SMS access turned off: with nothing found yet, and with cards already known. */
    @Test fun smsOffEmpty() = captureVariants("home_sms_off_empty") { HomeScreen(HomePreviewStates.empty(), smsOff = true) }

    @Test fun smsOff() = captureVariants("home_sms_off") { HomeScreen(HomePreviewStates.populated(), smsOff = true) }

    /** A card added by hand with SMS access off: its benefits lead, no ₹0. */
    @Test fun handAdded() = captureVariants("home_hand_added") { HomeScreen(HomePreviewStates.handAdded(), smsOff = true) }

    /** A total still growing, with the moving bar under it. */
    @Test fun readingWithSpends() = captureVariants("home_reading_spends") {
        HomeScreen(HomePreviewStates.settled().let { s -> s.copy(readingMessages = true, spent = s.spent!!.copy(caption = "So far. We're still reading your bank\u00A0messages")) })
    }

    /** An expected bill under three weeks away, last in the bills card. */
    @Test fun expectedBill() = captureVariants("home_expected_bill") { HomeScreen(HomePreviewStates.expectedBill()) }

    @Test fun error() = captureVariants("home_error") { HomeScreen(HomePreviewStates.error()) }

    @Test fun catalogPending() = captureVariants("home_catalog_pending") { HomeScreen(HomePreviewStates.catalogPending()) }

    @Test fun noBenefits() = captureVariants("home_no_benefits") { HomeScreen(HomePreviewStates.noBenefits()) }

    /** Every card answered, none on the list of cards: spending, no benefits section, nothing asked. */
    @Test fun unlistedOnly() {
        captureVariants("home_unlisted_only") { HomeScreen(HomePreviewStates.unlistedOnly()) }
        composeRule.onNodeWithText("Spent this month").assertExists()
        for (gone in listOf("Ready to use", "Finish setting up", "Which card is this?", "See your cards' benefits")) {
            composeRule.onAllNodesWithText(gone, substring = true).assertCountEquals(0)
        }
    }

    /** "Now listed": one quiet row under "Finish setting up", with the card's own glyph. */
    @Test fun nowListed() {
        val state = HomePreviewStates.nowListed()
        val asked = mutableListOf<InstrumentId>()
        var cardsOpened = 0
        captureVariants("home_now_listed", heightDp = 520) {
            HomeScreen(
                state,
                onOpenCards = { cardsOpened++ },
                listState = rememberLazyListState(initialFirstVisibleItemIndex = ATTENTION_HEADER_SETTLED),
                onAskCard = { asked += it },
            )
        }
        composeRule.onNodeWithText("We now list Northwind cards. Is yours one of\u00A0them?").assertExists()
        // The row opens "Which card is this?" for that card, not the Cards tab.
        composeRule.onNodeWithText("We now list Northwind cards. Is yours one of\u00A0them?").performClick()
        assertEquals(listOf(state.attention.single().card!!.id), asked)
        assertEquals(0, cardsOpened)
    }

    /** Listed cards beside one found in messages from a bank nobody listed and one of a bank the user typed. */
    @Test fun unknownBanks() = captureVariants("home_unknown_banks", heightDp = 520) {
        HomeScreen(HomePreviewStates.unknownBanks(), listState = rememberLazyListState(initialFirstVisibleItemIndex = ATTENTION_HEADER_SETTLED))
    }

    /** No list of cards on the phone, only cards of banks nobody listed: spending shows, benefits wait, and that is said once. */
    @Test fun withoutCatalog() {
        captureVariants("home_without_catalog") { HomeScreen(HomePreviewStates.withoutCatalog()) }
        composeRule.onAllNodesWithText("Connect to the internet to see your cards' benefits.").assertCountEquals(1)
        // The question waits for the list: there is nothing to choose from yet.
        for (gone in listOf("Which card is this?", "Finish setting up", "once you're")) composeRule.onAllNodesWithText(gone, substring = true).assertCountEquals(0)
    }

    /** The same phone, connected: it is not told to connect. */
    @Test fun withoutCatalogOnline() {
        captureVariants("home_without_catalog_online") { CompositionLocalProvider(LocalOnline provides true) { HomeScreen(HomePreviewStates.withoutCatalog()) } }
        composeRule.onAllNodesWithText("We don't have benefits for your cards yet.").assertCountEquals(1)
        composeRule.onAllNodesWithText("Connect to the internet", substring = true).assertCountEquals(0)
    }

    @Test fun tightNowListed() = captureTight("home_now_listed") {
        HomeScreen(HomePreviewStates.nowListed(), listState = rememberLazyListState(initialFirstVisibleItemIndex = ATTENTION_HEADER_SETTLED))
    }

    @Test fun tightWithoutCatalog() = captureTight("home_without_catalog") { HomeScreen(HomePreviewStates.withoutCatalog()) }

    /** The same phone with SMS access off: no ₹0 hero, the banner leads. */
    @Test fun unlistedOnlySmsOff() = captureVariants("home_unlisted_only_sms_off") {
        HomeScreen(HomePreviewStates.unlistedOnly().copy(hasActivity = false), smsOff = true)
    }

    /** Nothing due: the bills section stays and says so. */
    @Test fun nothingDue() = captureVariants("home_nothing_due") { HomeScreen(HomePreviewStates.nothingDue()) }

    /** Tapping "Which cards": the chevron turns over on a spring, the faces fade, the rows spring open and fade in. */
    @Test fun breakdownExpandFilmstrip() = captureFilmstrip(
        "home_breakdown_expand",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNodeWithText("Which cards").performClick() },
    ) {
        HomeScreen(HomePreviewStates.populated(), listState = rememberLazyListState(initialFirstVisibleItemIndex = BENEFITS_HEADER))
    }

    /** Loading to content: the skeleton fades out underneath while the hero, bills and benefits rise in; the total counts up. */
    @Test fun loadingToContentFilmstrip() {
        var loading by mutableStateOf(true)
        captureFilmstrip(
            "home_loading_to_content",
            frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L, 1000L),
            action = { loading = false },
        ) {
            HomeScreen(if (loading) HomePreviewStates.loading() else HomePreviewStates.populated())
        }
    }

    private companion object {
        /** Lazy indices in the populated state: title, hero, bills header, one bill, then the benefits header. */
        const val BENEFITS_HEADER = 4
        /** Benefits header, headline, attention header, one attention row, then "Spend to unlock". */
        const val GATES_HEADER = 8
        /** With every listed card answered: title, hero, bills header, one bill, benefits header, headline, then "Finish setting up". */
        const val ATTENTION_HEADER_SETTLED = 6
    }

    /** Payments in other currencies beside the month's rupee total. */
    @Test fun otherCurrencies() = captureVariants("home_other_currencies") { HomeScreen(HomePreviewStates.abroad()) }
}
