package app.cccompare.android.ui.review

import app.cccompare.android.ui.design.ScreenshotTest
import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcTheme
import app.cccompare.android.theme.Radii
import app.cccompare.android.theme.Spacing
import app.cccompare.android.ui.design.PHONE_QUALIFIERS
import app.cccompare.android.ui.preview.FakeData
import app.cccompare.android.ui.preview.ReviewFakeData
import app.cccompare.core.model.RawSmsId
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The review screen in every state, in light, dark and at font scale 1.3.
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

    /**
     * A modal sheet opens in its own window, which a JVM capture does not include, so the sheet is drawn here the way
     * CcBottomSheet shows it: scrim over the screen, card-coloured panel with 28dp top corners and a handle.
     */
    @Composable
    private fun SheetOver(p: ScrubPreview, sending: Boolean) {
        Box(Modifier.fillMaxSize()) {
            ReviewScreen(ReviewUiState(loading = false, items = short), onBack = {})
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = if (CcTheme.colors.isDark) 0.6f else 0.32f)))
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = Radii.xl, topEnd = Radii.xl)).background(CcTheme.colors.card),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.padding(top = Spacing.md, bottom = Spacing.xs).size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                )
                ScrubPreviewSheet(p, sending, onApprove = {}, onDecline = {})
            }
        }
    }
}
