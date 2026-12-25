package dev.thecodepapaya.cardmaxxing.ui.benefits

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import dev.thecodepapaya.cardmaxxing.ui.common.LocalOnline
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.preview.BenefitsPreviewData
import dev.thecodepapaya.cardmaxxing.ui.preview.MessyCatalogSamples
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Benefits screen in every state, in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*BenefitsScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/benefits_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class BenefitsScreenshotTest : ScreenshotTest() {
    // Tall cases render the whole scrolling list: the Robolectric window must be as tall as the capture.


    @Config(qualifiers = "w360dp-h2200dp-xhdpi")
    @Test fun populated() = captureVariants("benefits_populated", heightDp = 2200) { BenefitsScreen(BenefitsPreviewData.populated) }

    @Test fun populatedFirstScreen() = captureVariants("benefits_first_screen") { BenefitsScreen(BenefitsPreviewData.populated) }

    @Config(qualifiers = "w360dp-h1800dp-xhdpi")
    @Test fun basic() = captureVariants("benefits_basic", heightDp = 1800) { BenefitsScreen(BenefitsPreviewData.basic) }

    /** Exclusions, a description and repeats in the list: none of them is a row. */
    @Config(qualifiers = "w360dp-h1800dp-xhdpi")
    @Test fun messyCatalog() = captureVariants("benefits_messy_catalog", heightDp = 1800) { BenefitsScreen(MessyCatalogSamples.benefits()) }

    @Config(qualifiers = "w360dp-h1400dp-xhdpi")
    @Test fun usedUp() = captureVariants("benefits_used_up", heightDp = 1400) { BenefitsScreen(BenefitsPreviewData.usedUp) }

    /** The "Find a lounge" sheet: a search that finds nothing, then every lounge. */
    @Test fun searchNoMatch() = captureVariants("benefits_search_no_match") { SheetPreview { LoungeFinderContent(BenefitsPreviewData.noMatch, onQuery = {}) } }

    @Test fun loungeFinder() = captureVariants("benefits_lounges") { SheetPreview { LoungeFinderContent(BenefitsPreviewData.populated, onQuery = {}) } }

    @Config(qualifiers = "w360dp-h1200dp-xhdpi")
    @Test fun pending() = captureVariants("benefits_pending", heightDp = 1200) { BenefitsScreen(BenefitsPreviewData.pending) }

    @Test fun loading() = captureVariants("benefits_loading") { BenefitsScreen(BenefitsPreviewData.loading) }

    @Test fun noCatalog() = captureVariants("benefits_no_catalog") { BenefitsScreen(BenefitsPreviewData.noCatalog) }

    /** The same phone, connected: nothing to connect for, and nothing to choose from either. */
    @Test fun noCatalogOnline() {
        captureVariants("benefits_no_catalog_online") { CompositionLocalProvider(LocalOnline provides true) { BenefitsScreen(BenefitsSamples.withoutCatalog) } }
        composeRule.onNodeWithText("We don't have benefits for your cards yet.", substring = true).assertExists()
        composeRule.onNodeWithText("Connect to the internet", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Choose").assertDoesNotExist()
    }

    @Test fun noCards() = captureVariants("benefits_no_cards") { BenefitsScreen(BenefitsPreviewData.noCards) }

    @Test fun unmatched() = captureVariants("benefits_unmatched") { BenefitsScreen(BenefitsPreviewData.unmatched, onOpenCards = {}) }

    /** Every card answered, none on the list of cards: no prompt, no zero, one plain sentence. */
    @Test fun allUnlisted() {
        captureVariants("benefits_all_unlisted") { BenefitsScreen(BenefitsSamples.allUnlisted) }
        composeRule.onNodeWithText("No benefits to show yet").assertExists()
        composeRule.onNodeWithText("We don't have benefits for your cards yet. Their spending and bills are still\u00A0tracked.").assertExists()
        for (gone in listOf("Choose", "new card", "Which card")) composeRule.onAllNodesWithText(gone, substring = true).assertCountEquals(0)
    }

    /** Listed cards beside two that are not: nothing about the two, and no "new card found". */
    @Test fun someUnlisted() {
        captureVariants("benefits_some_unlisted") { BenefitsScreen(BenefitsSamples.someUnlisted) }
        composeRule.onAllNodesWithText("new card", substring = true).assertCountEquals(0)
    }

    /** One card not listed, one that still needs an answer: the prompt is about the one. */
    @Test fun oneToAnswer() {
        captureVariants("benefits_one_to_answer") { BenefitsScreen(BenefitsSamples.oneToAnswer) }
        composeRule.onNodeWithText("Which card do you have?").assertExists()
    }

    /** No list of cards on the phone, cards of banks nobody listed. */
    @Test fun withoutCatalogUnknownBanks() = captureVariants("benefits_without_catalog_unknown_banks") { BenefitsScreen(BenefitsSamples.withoutCatalog) }

    @Test fun tightAllUnlisted() = captureTight("benefits_all_unlisted") { BenefitsScreen(BenefitsSamples.allUnlisted) }

    @Test fun tightOneToAnswer() = captureTight("benefits_one_to_answer") { BenefitsScreen(BenefitsSamples.oneToAnswer) }

    @Test fun error() = captureVariants("benefits_error") { BenefitsScreen(BenefitsPreviewData.error) }

    /** A ready row and two benefits opened: why, how to use it and where the terms come from. */
    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun expanded() = captureVariants("benefits_expanded", heightDp = 1600) {
        val p = BenefitsPreviewData.populated
        BenefitsScreen(p, initiallyExpanded = listOf(p.loungeEntitlements.first().key, p.loungeEntitlements.last().key, p.otherBenefits.first().key))
    }

    /** Nothing left to use: the folded benefits opened. */
    @Config(qualifiers = "w360dp-h1600dp-xhdpi")
    @Test fun restOpen() = captureVariants("benefits_rest_open", heightDp = 1600) { BenefitsScreen(BenefitsPreviewData.usedUp, initiallyShowRest = true) }

    /** First appearance: hero counts roll up, cards rise in one after another, progress fills. */
    @Test fun entranceFilmstrip() = captureFilmstrip("benefits_entrance", frames = listOf(0L, 60L, 120L, 200L, 300L, 450L, 700L, 1000L)) {
        BenefitsScreen(BenefitsPreviewData.populated)
    }

    /** Tapping a card that is ready to use: its details spring open below the count. */
    @Test fun expandFilmstrip() = captureFilmstrip(
        "benefits_expand",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onAllNodesWithText("Lakeshore Harbor Credit")[0].performClick() },
    ) { BenefitsScreen(BenefitsPreviewData.populated) }

    /** "Mark a visit used": the button sinks and springs back, then the new count rolls 2 → 1 in card and hero. */
    @Test fun logVisitFilmstrip() {
        val before = BenefitsPreviewData.populated
        val after = BenefitsPreviewData.afterLog
        var state by mutableStateOf(before)
        captureFilmstrip(
            "benefits_log_visit",
            frames = listOf(0L, 60L, 120L, 150L, 180L, 220L, 280L, 400L, 700L),
            action = { composeRule.onAllNodesWithText("Mark a visit used")[0].performTouchInput { down(center) } },
            events = mapOf(100L to { composeRule.onAllNodesWithText("Mark a visit used")[0].performTouchInput { up() }; state = after }),
        ) { BenefitsScreen(state) }
    }
}
