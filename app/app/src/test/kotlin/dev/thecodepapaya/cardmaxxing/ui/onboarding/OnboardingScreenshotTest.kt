package dev.thecodepapaya.cardmaxxing.ui.onboarding

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.thecodepapaya.cardmaxxing.core.ports.LlmAvailability
import dev.thecodepapaya.cardmaxxing.ui.design.PHONE_QUALIFIERS
import dev.thecodepapaya.cardmaxxing.ui.design.ScreenshotTest
import dev.thecodepapaya.cardmaxxing.ui.source.BackfillProgress
import dev.thecodepapaya.cardmaxxing.ui.source.SetupProgress
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the onboarding screen in every state (OnboardingSamples) in dark, light and at font scale 1.3 (both themes),
 * plus the privacy step of the intro, and filmstrips of its own motion.
 * Record with `./gradlew :app:recordRoborazziDebug --tests '*OnboardingScreenshotTest*'`;
 * PNGs: app/build/outputs/roborazzi/onboarding_<state>_<variant>.png and motion_onboarding_<name>.png.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
class OnboardingScreenshotTest : ScreenshotTest() {

    @Test
    fun allStates() {
        OnboardingSamples.all.forEach { (name, state) -> captureVariants("onboarding_$name") { OnboardingScreen(state) } }
        captureVariants("onboarding_intro_privacy") { OnboardingScreen(OnboardingSamples.intro, startOnPrivacy = true) }
    }

    /** The intro's hero: the SMS, its read parts marked in turn, the line, the transaction rising in, the caption. */
    @Test
    fun smsTransformFilmstrip() = captureFilmstrip(
        "onboarding_sms_transform",
        frames = listOf(0L, 250L, 600L, 850L, 1_100L, 1_400L, 1_650L, 1_950L, 2_500L),
    ) { OnboardingScreen(OnboardingSamples.intro) }

    /** "Get started": the example slides out to the left as the privacy step slides in and its items rise. */
    @Test
    fun introStepFilmstrip() = captureFilmstrip(
        "onboarding_intro_step",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNodeWithText("Get started").performClick() },
    ) { OnboardingScreen(OnboardingSamples.intro) }

    /** Reading moves on: the figure rolls to the new count and the bar extends, nothing else moves. */
    @Test
    fun progressFilmstrip() {
        var state by mutableStateOf(OnboardingSamples.running)
        captureFilmstrip(
            "onboarding_progress",
            frames = listOf(0L, 100L, 200L, 300L, 450L, 700L, 900L),
            action = { state = runningAt(2_900) },
        ) { OnboardingScreen(state) }
    }

    /** Setup settles: the page fades through to "You're all set", the count rises from zero, the bar fills green. */
    @Test
    fun doneFilmstrip() {
        var state by mutableStateOf(runningAt(3_890))
        captureFilmstrip(
            "onboarding_done",
            frames = listOf(0L, 50L, 100L, 200L, 350L, 500L, 700L, 1_000L),
            action = { state = OnboardingSamples.done },
        ) { OnboardingScreen(state) }
    }

    private fun runningAt(processed: Int) = OnboardingPresenter.build(
        PermissionStatus.GRANTED, SetupProgress(true, true, BackfillProgress.Running(processed, 3_960)), LlmAvailability.AVAILABLE,
    )
}
