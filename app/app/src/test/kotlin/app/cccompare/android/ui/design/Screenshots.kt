package app.cccompare.android.ui.design

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.cccompare.android.theme.CcCompareTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import javax.imageio.ImageIO

/**
 * Base class for the JVM screenshot tests (ui-design.md section 10). Renders content to PNGs the way a phone shows
 * it: 360dp wide at 2x density, in three variants:
 *
 * - `<name>_light.png`
 * - `<name>_dark.png`
 * - `<name>_light_font130.png` (font scale 1.3, the accessibility check)
 *
 * Files land in `app/build/outputs/roborazzi/`. Only written when recording: `./gradlew :app:recordRoborazziDebug`
 * (or `--tests` to narrow it). A plain `testDebugUnitTest` runs the same code without writing files, so the tests
 * also guard every state against crashes in composition.
 *
 * Why a compose test rule: rendering through Roborazzi's composable overload (a fresh activity per capture, with no
 * Compose idling) came out fully transparent for about a sixth of the images whenever several tests ran in one JVM.
 * The rule drives Compose's frame clock itself and waits for idle before every capture, and each variant gets a fresh
 * composition. Every image is then checked (the written PNG when recording, an in-memory capture otherwise): a blank
 * one (fully transparent, or one colour) is rendered again from scratch, up to [MAX_ATTEMPTS] times, and then fails
 * the test, so a broken render can never be reviewed by mistake.
 *
 * Usage: extend this class, call [captureVariants] once or more per test. The Robolectric window is
 * [PHONE_QUALIFIERS] (360x800dp); a taller capture needs a taller window, set on the test method with
 * `@Config(qualifiers = "w360dp-h<height>dp-xhdpi")`. Motion is reduced so skeletons and number rolls are static.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_QUALIFIERS, application = Application::class)
abstract class ScreenshotTest {

    @get:Rule val composeRule = createComposeRule()

    private var scene: Scene? by mutableStateOf(null)
    private var started = false
    private var serial = 0

    /** Captures [content] in the three variants. [heightDp] defaults to the window height and must not exceed it. */
    fun captureVariants(name: String, heightDp: Int? = null, content: @Composable () -> Unit) {
        if (!started) {
            started = true
            composeRule.setContent {
                val s = scene ?: return@setContent
                val windowHeight = LocalConfiguration.current.screenHeightDp
                val height = s.heightDp ?: windowHeight
                check(height <= windowHeight) {
                    "${s.name}: a ${height}dp capture needs @Config(qualifiers = \"w360dp-h${height}dp-xhdpi\") on the test (window is ${windowHeight}dp)"
                }
                key(s.serial) {
                    CcCompareTheme(darkTheme = s.variant.dark, reduceMotion = true) {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, s.variant.fontScale)) {
                            Box(Modifier.testTag(ROOT_TAG).requiredSize(360.dp, height.dp).background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.TopStart) {
                                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) { s.content() }
                            }
                        }
                    }
                }
            }
        }
        variants.forEach { v ->
            val label = "${name}_${v.suffix}"
            val file = File("$OUTPUT_DIR/$label.png")
            var attempt = 0
            while (true) {
                attempt++
                render(Scene(serial++, name, heightDp, v, content))
                val before = if (file.exists()) file.lastModified() else -1L
                composeRule.onNodeWithTag(ROOT_TAG).captureRoboImage(file.path)
                val recorded = file.exists() && file.lastModified() != before
                val pixels = if (recorded) file.argb() else composeRule.onNodeWithTag(ROOT_TAG).captureToImage().argb()
                val problem = blankProblem(pixels) ?: break
                // Robolectric's native renderer sometimes returns an empty frame for a fully laid-out composition
                // (seen only when many tests share a JVM). Recompose from scratch and capture again; give up loudly.
                check(attempt < MAX_ATTEMPTS) { "$label: $problem after $attempt attempts" }
                println("ScreenshotTest: $label came out blank ($problem); rendering again")
            }
        }
    }

    /** Shows [s] in a fresh composition and waits until Compose is idle and enter animations have finished. */
    private fun render(s: Scene) {
        scene = s
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(SETTLE_MS)
        composeRule.waitForIdle()
    }

    private class Scene(val serial: Int, val name: String, val heightDp: Int?, val variant: Variant, val content: @Composable () -> Unit)
}

/** Why an image counts as blank (every pixel fully transparent, or one colour: only the background drew), or null. */
fun blankProblem(argb: IntArray): String? {
    if (argb.isEmpty()) return "empty image"
    if (argb.none { (it ushr 24) != 0 }) return "blank screenshot (fully transparent)"
    val first = argb[0]
    if (argb.all { it == first }) return "blank screenshot (a single colour, nothing drew)"
    return null
}

private fun File.argb(): IntArray = ImageIO.read(this).let { img -> IntArray(img.width * img.height).also { img.getRGB(0, 0, img.width, img.height, it, 0, img.width) } }

private fun ImageBitmap.argb(): IntArray {
    val map = toPixelMap()
    return IntArray(width * height) { i -> map[i % width, i / width].toArgb() }
}

const val OUTPUT_DIR = "build/outputs/roborazzi"

private const val ROOT_TAG = "screenshot-root"

private const val SETTLE_MS = 2_000L

private const val MAX_ATTEMPTS = 3

/** Robolectric device for [ScreenshotTest]: a 360x800dp phone at xhdpi (2x). */
const val PHONE_QUALIFIERS = "w360dp-h800dp-xhdpi"

private class Variant(val suffix: String, val dark: Boolean, val fontScale: Float)

private val variants = listOf(
    Variant("light", dark = false, fontScale = 1f),
    Variant("dark", dark = true, fontScale = 1f),
    Variant("light_font130", dark = false, fontScale = 1.3f),
)

