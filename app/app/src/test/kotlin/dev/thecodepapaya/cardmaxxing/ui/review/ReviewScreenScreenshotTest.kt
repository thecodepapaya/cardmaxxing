package dev.thecodepapaya.cardmaxxing.ui.review

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.runtime.Composable
import dev.thecodepapaya.cardmaxxing.ui.design.SheetPreview
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.preview.ReviewFakeData
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The review screen in every state, in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*ReviewScreenScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/review_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class ReviewScreenScreenshotTest : ScreenshotTest() {
    private val full = ReviewPresenter.build(ReviewFakeData.queue, FakeData.TODAY)
    private val short = ReviewPresenter.build(FakeData.review, FakeData.TODAY)

    /** The whole queue on one tall page, so every card can be checked. */
    @Config(qualifiers = "w360dp-h1700dp-xhdpi")
    @Test fun populated() = captureVariants("review_populated", heightDp = 1700) {
        ReviewScreen(ReviewUiState(loading = false, items = full))
    }

    @Test fun populatedFold() = captureVariants("review_fold") {
        ReviewScreen(ReviewUiState(loading = false, items = short, preparingId = RawSmsId("r1")), onBack = {})
    }

    @Test fun loading() = captureVariants("review_loading") { ReviewScreen(ReviewUiState(loading = true), onBack = {}) }

    @Test fun empty() = captureVariants("review_empty") { ReviewScreen(ReviewUiState(loading = false), onBack = {}) }

    @Test fun error() = captureVariants("review_error") { ReviewScreen(ReviewUiState(loading = false, loadFailed = true), onBack = {}) }

    @Config(qualifiers = "w360dp-h900dp-xhdpi")
    @Test fun sheet() = captureVariants("review_sheet", heightDp = 900) {
        SheetOver(ScrubPreview(short[0].id, short[0].body, ReviewFakeData.SCRUBBED, 5, unsafe = false), sending = false)
    }

    @Config(qualifiers = "w360dp-h900dp-xhdpi")
    @Test fun sheetUnsafe() = captureVariants("review_sheet_unsafe", heightDp = 900) {
        val row = full.first { it.id == RawSmsId("r3") }
        SheetOver(ScrubPreview(row.id, row.body, ReviewFakeData.SCRUBBED_UNSAFE, 4, unsafe = true), sending = false)
    }

    /** The scrub sheet open over the queue, drawn in place (a modal sheet's own window is not captured). */
    @Composable
    private fun SheetOver(p: ScrubPreview, sending: Boolean) {
        SheetPreview(behind = { ReviewScreen(ReviewUiState(loading = false, items = short), onBack = {}) }) {
            ScrubPreviewSheet(p, sending, onApprove = {}, onDecline = {})
        }
    }
}
