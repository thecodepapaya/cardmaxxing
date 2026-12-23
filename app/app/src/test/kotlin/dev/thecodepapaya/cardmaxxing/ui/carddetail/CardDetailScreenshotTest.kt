package dev.thecodepapaya.cardmaxxing.ui.carddetail

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.preview.CardDetailSamples
import org.junit.Test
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
    @Test fun debit() = shot("debit", 1400, CardDetailSamples.debit)
    @Test fun account() = shot("account", 900, CardDetailSamples.account)
    @Test fun unmapped() = shot("unmapped", 1000, CardDetailSamples.unmapped)
    @Test fun catalogMissing() = shot("catalog_missing", 1400, CardDetailSamples.catalogMissing)
    @Test fun loading() = shot("loading", 800, CardDetailSamples.loading)
    @Test fun error() = shot("error", 800, CardDetailSamples.error)
    @Test fun notFound() = shot("not_found", 800, CardDetailSamples.notFound)

    /** The payment card with "Statement details" open. */
    @Test fun paymentDetails() =
        captureVariants("carddetail_payment_details", heightDp = 1200) { CardDetailScreen(CardDetailSamples.credit, onBack = {}, paymentDetailsOpen = true) }

    /** The screen opening: title, the plate dealt in from the right, hero count-up, cycle bar fill, tiles rising. */
    @Test fun entranceFilmstrip() = captureFilmstrip(
        "carddetail_entrance",
        frames = listOf(0L, 60L, 120L, 200L, 300L, 450L, 700L, 1000L),
        heightDp = 760,
    ) { CardDetailScreen(CardDetailSamples.credit, onBack = {}) }

    /** "Statement details" springing open inside the payment card, the chevron turning over. */
    @Test fun paymentDetailsFilmstrip() = captureFilmstrip(
        "carddetail_payment_details",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        heightDp = 1150,
        action = { composeRule.onNodeWithTag(PAYMENT_DETAILS_TAG).performClick() },
    ) { CardDetailScreen(CardDetailSamples.credit, onBack = {}) }
}
