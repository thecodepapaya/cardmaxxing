package app.cccompare.android.ui.onboarding

import android.app.Application
import app.cccompare.android.ui.design.PHONE_QUALIFIERS
import app.cccompare.android.ui.design.captureVariants
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the onboarding screen in every state (OnboardingSamples) in light, dark and at font scale 1.3.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*OnboardingScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/onboarding_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class OnboardingScreenshotTest {

    @Test
    fun allStates() {
        OnboardingSamples.all.forEach { (name, state) -> captureVariants("onboarding_$name") { OnboardingScreen(state) } }
    }
}
