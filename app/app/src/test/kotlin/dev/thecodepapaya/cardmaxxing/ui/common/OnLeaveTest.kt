package dev.thecodepapaya.cardmaxxing.ui.common

import android.app.Activity
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A decision is applied on leaving a screen, but not while the screen is only being rebuilt after a rotation. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OnLeaveTest {
    class FakeActivity : Activity() {
        var rotating = false
        override fun isChangingConfigurations() = rotating
    }

    @get:Rule val compose = createComposeRule()

    private fun leaves(rotating: Boolean): Int {
        val activity = Robolectric.buildActivity(FakeActivity::class.java).get()
        var shown by mutableStateOf(true)
        var left = 0
        compose.setContent {
            CompositionLocalProvider(LocalContext provides activity) { if (shown) OnLeave { left++ } }
        }
        compose.runOnIdle { activity.rotating = rotating; shown = false }
        compose.waitForIdle()
        return left
    }

    @Test fun leavingRunsIt() = assertEquals(1, leaves(rotating = false))

    @Test fun rotationDoesNot() = assertEquals(0, leaves(rotating = true))
}
