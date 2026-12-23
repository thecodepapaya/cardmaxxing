package dev.thecodepapaya.cardmaxxing.it

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.thecodepapaya.cardmaxxing.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 1: the installed debug APK starts its process and its only activity, and the first screen renders real
 * content on a real Android runtime. The orchestrator gives this test its own fresh process (cold process start);
 * the Gradle task installs a fresh APK for the run. Host-side `am start -W` timing is in the README.
 */
@RunWith(AndroidJUnit4::class)
class T1LaunchTest {

    @Test
    fun launchesToFirstScreenWithoutCrashing() {
        val device = UiDevice.getInstance(It.instrumentation)
        val pkg = It.app.packageName
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // The first screen is on screen: a window of our package with at least one visible text.
            assertTrue("no window of $pkg", device.wait(Until.hasObject(By.pkg(pkg).depth(0)), 15_000))
            val text = device.wait(Until.findObject(By.pkg(pkg).textStartsWith("")), 15_000)
            assertNotNull("first screen shows no text", text)
            // Let composition, the database warm-up and any start-up work settle, then check nothing crashed.
            Thread.sleep(3_000)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            scenario.onActivity { assertFalse(it.isFinishing) }
            val texts = device.findObjects(By.pkg(pkg)).mapNotNull { it.text }.filter { it.isNotBlank() }
            assertTrue("no visible text on the first screen", texts.isNotEmpty())
            android.util.Log.i(It.TAG, "first screen texts: ${texts.take(8)}")
            // The app process is the one that hosts this test, and it is still alive and in the foreground.
            assertEquals(pkg, device.currentPackageName)
        }
    }
}
