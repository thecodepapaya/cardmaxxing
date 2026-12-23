package app.cccompare.android.ui.benefits

import android.app.Application
import app.cccompare.android.ui.design.PHONE_QUALIFIERS
import app.cccompare.android.ui.design.captureVariants
import app.cccompare.android.ui.preview.BenefitsPreviewData
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Benefits screen in every state, in light, dark and at font scale 1.3.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*BenefitsScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/benefits_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class BenefitsScreenshotTest {

    @Test fun populated() = captureVariants("benefits_populated", heightDp = 2600) { BenefitsScreen(BenefitsPreviewData.populated) }

    @Test fun populatedFirstScreen() = captureVariants("benefits_first_screen") { BenefitsScreen(BenefitsPreviewData.populated) }

    @Test fun basic() = captureVariants("benefits_basic", heightDp = 1800) { BenefitsScreen(BenefitsPreviewData.basic) }

    @Test fun usedUp() = captureVariants("benefits_used_up", heightDp = 1400) { BenefitsScreen(BenefitsPreviewData.usedUp) }

    @Test fun searchNoMatch() = captureVariants("benefits_search_no_match", heightDp = 1800) { BenefitsScreen(BenefitsPreviewData.noMatch) }

    @Test fun pending() = captureVariants("benefits_pending", heightDp = 1200) { BenefitsScreen(BenefitsPreviewData.pending) }

    @Test fun loading() = captureVariants("benefits_loading") { BenefitsScreen(BenefitsPreviewData.loading) }

    @Test fun noCatalog() = captureVariants("benefits_no_catalog") { BenefitsScreen(BenefitsPreviewData.noCatalog) }

    @Test fun noCards() = captureVariants("benefits_no_cards") { BenefitsScreen(BenefitsPreviewData.noCards) }

    @Test fun unmatched() = captureVariants("benefits_unmatched") { BenefitsScreen(BenefitsPreviewData.unmatched, onOpenCards = {}) }

    @Test fun error() = captureVariants("benefits_error") { BenefitsScreen(BenefitsPreviewData.error) }
}
