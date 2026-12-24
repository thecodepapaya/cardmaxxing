package dev.thecodepapaya.cardmaxxing.ui.review

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.ui.source.UploadResult
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The review screen in every state, in dark, light and at font scale 1.3 (both themes), plus filmstrips of its own
 * motion. Record with `./gradlew :app:recordRoborazziDebug --tests '*ReviewScreenScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/review_<state>_<variant>.png and motion_review_<name>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class ReviewScreenScreenshotTest : ScreenshotTest() {
    private val full = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY)
    private val short = ReviewPresenter.build(FakeData.review, FakeData.TODAY)
    private val short1 = FakeData.review.take(1)
    private val safe = ScrubPreview(short[0].id, short[0].body, ReviewFakeData.SCRUBBED, 5, unsafe = false, senderName = short[0].senderName)

    /** Every message on one tall page, so every card can be checked. */
    @Config(qualifiers = "w360dp-h1900dp-xhdpi")
    @Test fun populated() = captureVariants("review_populated", heightDp = 1900) {
        ReviewScreen(ReviewUiState(loading = false, items = full), onBack = {})
    }

    /** The first screenful, with a copy being prepared for the first card. */
    @Test fun populatedFold() = captureVariants("review_fold") {
        ReviewScreen(ReviewUiState(loading = false, items = full, preparingId = RawSmsId("r1")), onBack = {})
    }

    /** A message the phone has yet to try itself, beside one that can be sent. */
    @Config(qualifiers = "w360dp-h1300dp-xhdpi")
    @Test fun waitingForThePhone() = captureVariants("review_waiting", heightDp = 1300) {
        ReviewScreen(ReviewUiState(loading = false, items = ReviewPresenter.build(short1 + ReviewFakeData.waiting, FakeData.TODAY)), onBack = {})
    }

    @Test fun loading() = captureVariants("review_loading") { ReviewScreen(ReviewUiState(loading = true), onBack = {}) }

    @Test fun empty() = captureVariants("review_empty") { ReviewScreen(ReviewUiState(loading = false), onBack = {}) }

    @Test fun error() = captureVariants("review_error") { ReviewScreen(ReviewUiState(loading = false, loadFailed = true), onBack = {}) }

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun sheet() = captureVariants("review_sheet", heightDp = 1000) { SheetOver(safe) }

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun sheetSending() = captureVariants("review_sheet_sending", heightDp = 1000) { SheetOver(safe, sending = true) }

    /** "See the exact text" opening: the text that is sent, character for character. */
    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun exactTextFilmstrip() = captureFilmstrip(
        "review_exact_text",
        frames = listOf(0L, 100L, 250L, 400L, 700L),
        heightDp = 1000,
        action = { composeRule.onNodeWithText("See the exact text").performClick() },
    ) { SheetOver(safe) }

    @Test fun sheetSent() = captureVariants("review_sheet_sent") { SheetOver(safe, outcome = ReviewPresenter.outcome(UploadResult.PARSED)) }

    @Test fun sheetFailed() = captureVariants("review_sheet_failed") {
        SheetOver(safe, outcome = ReviewPresenter.outcome(UploadResult.BACKEND_UNAVAILABLE))
    }

    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun sheetUnsafe() = captureVariants("review_sheet_unsafe", heightDp = 1000) {
        val row = full.first { it.id == RawSmsId("r3") }
        SheetOver(ScrubPreview(row.id, row.body, ReviewFakeData.SCRUBBED_UNSAFE, 4, unsafe = true))
    }

    // ----- Filmstrips ---------------------------------------------------------------------------------------------

    /** Skipping the middle card: it fades out quickly and the cards below close up on a spring. */
    @Test fun dismissFilmstrip() {
        var items by mutableStateOf(full)
        captureFilmstrip(
            "review_dismiss",
            frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
            action = { items = items.filterNot { it.id == RawSmsId("r3") } },
        ) {
            ReviewScreen(ReviewUiState(loading = false, items = items), onBack = {})
        }
    }

    /** The last message leaves: the card fades, then "All caught up" rises in and its glyph pops. */
    @Test fun caughtUpFilmstrip() {
        var items by mutableStateOf(short.take(1))
        captureFilmstrip(
            "review_caught_up",
            frames = listOf(0L, 100L, 200L, 300L, 450L, 600L, 900L),
            action = { items = emptyList() },
        ) {
            ReviewScreen(ReviewUiState(loading = false, items = items), onBack = {})
        }
    }

    /** Send: the button shows its spinner, then the result swaps in and its glyph pops. */
    @Config(qualifiers = "w360dp-h1000dp-xhdpi")
    @Test fun sendFilmstrip() {
        var sending by mutableStateOf(false)
        var outcome by mutableStateOf<SendOutcome?>(null)
        captureFilmstrip(
            "review_send",
            frames = listOf(0L, 100L, 200L, 400L, 700L, 800L, 900L, 1050L, 1300L),
            heightDp = 1000,
            action = { sending = true },
            events = mapOf(700L to { sending = false; outcome = ReviewPresenter.outcome(UploadResult.PARSED) }),
        ) {
            SheetOver(safe, sending = sending, outcome = outcome)
        }
    }

    /** The send sheet open over the messages, drawn in place (a modal sheet's own window is not captured). */
    @Composable
    private fun SheetOver(p: ScrubPreview, sending: Boolean = false, outcome: SendOutcome? = null) {
        SheetPreview(behind = { ReviewScreen(ReviewUiState(loading = false, items = short), onBack = {}) }) {
            ScrubPreviewSheet(p, sending, onApprove = {}, onDecline = {}, outcome = outcome)
        }
    }
}
