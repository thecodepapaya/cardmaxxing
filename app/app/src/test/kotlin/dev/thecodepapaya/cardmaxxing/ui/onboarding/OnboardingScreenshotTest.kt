package dev.thecodepapaya.cardmaxxing.ui.onboarding

import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import android.app.Application
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the onboarding screen in every state (OnboardingSamples) in dark, light and at font scale 1.3 (both themes).
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*OnboardingScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/onboarding_<state>_<variant>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class OnboardingScreenshotTest : ScreenshotTest() {

    @Test
    fun allStates() {
        OnboardingSamples.all.forEach { (name, state) -> captureVariants("onboarding_$name") { OnboardingScreen(state) } }
    }
}
