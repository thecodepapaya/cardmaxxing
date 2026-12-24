package dev.thecodepapaya.cardmaxxing.ui.onboarding

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
 * plus the other intro steps and the setup page with its notification offer, and filmstrips of its own motion.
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
        captureVariants("onboarding_intro_privacy") { OnboardingScreen(OnboardingSamples.intro, startStep = STEP_ASK) }
        captureVariants("onboarding_without_sms") { OnboardingScreen(OnboardingSamples.intro, startStep = STEP_WITHOUT) }
        captureVariants("onboarding_running_alerts") { OnboardingScreen(OnboardingSamples.running, offerAlerts = true) }
    }

    /** The intro's hero: the SMS, its read parts marked in turn, the line, the transaction rising in, the caption. */
    @Test
    fun smsTransformFilmstrip() = captureFilmstrip(
        "onboarding_sms_transform",
        frames = listOf(0L, 250L, 600L, 850L, 1_100L, 1_400L, 1_650L, 1_950L, 2_500L),
    ) { OnboardingScreen(OnboardingSamples.intro) }

    /** "Get started": the example slides out to the left as the SMS access step slides in and its items rise. */
    @Test
    fun introStepFilmstrip() = captureFilmstrip(
        "onboarding_intro_step",
        frames = listOf(0L, 50L, 100L, 150L, 250L, 400L, 700L),
        action = { composeRule.onNodeWithText("Get started").performClick() },
    ) { OnboardingScreen(OnboardingSamples.intro) }

    /** The messages get counted: the moving bar becomes a filled one and the line appears; nothing below moves. */
    @Test
    fun countedFilmstrip() {
        var state by mutableStateOf(OnboardingSamples.counting)
        captureFilmstrip(
            "onboarding_counted",
            action = { state = OnboardingSamples.countedEarly },
        ) { OnboardingScreen(state) }
    }

    /** More spending turns up: the figure rolls to the new amount. */
    @Test
    fun progressFilmstrip() {
        var state by mutableStateOf(spent("₹31,480"))
        captureFilmstrip(
            "onboarding_progress",
            frames = listOf(0L, 100L, 200L, 300L, 450L, 700L, 900L),
            action = { state = spent("₹38,920") },
        ) { OnboardingScreen(state) }
    }

    /** Setup settles: the page fades through to "You're all set", the amount counts on from the one shown, the check pops in. */
    @Test
    fun doneFilmstrip() {
        var state by mutableStateOf(spent("₹41,060"))
        captureFilmstrip(
            "onboarding_done",
            frames = listOf(0L, 50L, 100L, 200L, 350L, 500L, 700L, 1_000L),
            action = { state = OnboardingSamples.done },
        ) { OnboardingScreen(state) }
    }

    private fun spent(amount: String) = OnboardingPresenter.build(
        PermissionStatus.GRANTED, SetupProgress(true, true, BackfillProgress.Running(900, null)),
        found = OnboardingSamples.foundSoFar.copy(spend = FoundSpend(amount, "Spent this month", thisMonth = true)),
    )
}
