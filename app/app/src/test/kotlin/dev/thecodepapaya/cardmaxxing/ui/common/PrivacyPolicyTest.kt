package dev.thecodepapaya.cardmaxxing.ui.common

import android.app.Activity
import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import dev.thecodepapaya.cardmaxxing.theme.CardMaxxingTheme
import dev.thecodepapaya.cardmaxxing.ui.onboarding.OnboardingSamples
import dev.thecodepapaya.cardmaxxing.ui.onboarding.OnboardingScreen
import dev.thecodepapaya.cardmaxxing.ui.onboarding.STEP_ASK
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsPreviewStates
import dev.thecodepapaya.cardmaxxing.ui.settings.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The privacy policy is one tap away in Settings and beside the SMS request, and opens the published page. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w360dp-h800dp-xhdpi")
class PrivacyPolicyTest {
    @get:Rule val compose = createComposeRule()

    private var opened = 0

    private fun settings(opens: Boolean) = compose.setContent {
        CardMaxxingTheme(reduceMotion = true) {
            SettingsScreen(SettingsPreviewStates.basic, onOpenPrivacyPolicy = { opened++; opens })
        }
    }

    private fun smsRequest(opens: Boolean) = compose.setContent {
        CardMaxxingTheme(reduceMotion = true) {
            OnboardingScreen(OnboardingSamples.intro, startStep = STEP_ASK, onOpenPrivacyPolicy = { opened++; opens })
        }
    }

    private fun tapLink() {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(PRIVACY_POLICY_LABEL))
        compose.onNodeWithText(PRIVACY_POLICY_LABEL).assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(1, opened)
    }

    @Test fun settingsRowOpensThePolicy() {
        settings(opens = true)
        tapLink()
        compose.onNodeWithText(PRIVACY_POLICY_FAILED).assertDoesNotExist()
    }

    @Test fun settingsSaysWhenNothingCanOpenIt() {
        settings(opens = false)
        tapLink()
        compose.onNodeWithText(PRIVACY_POLICY_FAILED).assertIsDisplayed()
    }

    @Test fun smsRequestPageOpensThePolicy() {
        smsRequest(opens = true)
        tapLink()
        compose.onNodeWithText(PRIVACY_POLICY_FAILED).assertDoesNotExist()
    }

    @Test fun smsRequestPageSaysWhenNothingCanOpenIt() {
        smsRequest(opens = false)
        tapLink()
        compose.onNodeWithText(PRIVACY_POLICY_FAILED).assertIsDisplayed()
    }

    @Test fun opensThePublishedPageInTheBrowser() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertTrue(activity.openPrivacyPolicy())
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://cardmaxxing.thecodepapaya.dev/privacy-policy.html", intent.dataString)
    }

    @Test fun aPhoneWithNoBrowserDoesNotCrash() {
        shadowOf(RuntimeEnvironment.getApplication()).checkActivities(true)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertFalse(activity.openPrivacyPolicy())
    }
}
